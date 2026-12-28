package com.shop.returns;

import static com.shop.returns.FakePaymentProvider.ok;
import static com.shop.returns.FakePaymentProvider.okAfter;
import static com.shop.returns.FakePaymentProvider.raw;
import static com.shop.returns.FakePaymentProvider.status;
import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.OrderRepositoryPort;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /returns/{id}/refund} de punta a punta (spec §8, IT): HTTP con {@code WebTestClient},
 * MongoDB y Kafka reales (Testcontainers) y un proveedor de pagos falso dentro del test
 * ({@link FakePaymentProvider}) que cuenta las llamadas. Tiempos de resiliencia cortos, y el
 * circuito con un mínimo de llamadas alto para que no se abra entre tests (el circuito se prueba
 * en {@code PaymentProviderResilienceTest}). Cada test usa una devolución y un pedido únicos.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "payments.timeout=1s",
        "payments.retry.max-attempts=3",
        "payments.retry.wait-duration=20ms",
        "payments.circuit-breaker.sliding-window-size=100",
        "payments.circuit-breaker.minimum-number-of-calls=100"})
@AutoConfigureWebTestClient(timeout = "20s")
@Testcontainers(disabledWithoutDocker = false)
class RefundReturnIT extends KafkaContainerSupport {

    private static final ProductId SHOES = new ProductId("sku-shoes-42");
    private static final Money AMOUNT = Money.euros("59.90");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    static final FakePaymentProvider PROVIDER = new FakePaymentProvider();

    @DynamicPropertySource
    static void paymentProperties(DynamicPropertyRegistry registry) {
        registry.add("payments.base-url", PROVIDER::baseUrl);
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.close();
    }

    @Autowired
    WebTestClient client;
    @Autowired
    OrderRepositoryPort orderRepository;
    @Autowired
    ReturnRepositoryPort returnRepository;
    @Autowired
    ReactiveMongoTemplate mongoTemplate;
    @LocalServerPort
    int port;

    @BeforeEach
    void resetProvider() {
        PROVIDER.reset();
    }

    // --- preparación ---

    private String givenOrderPaidWith(PaymentMethod method) {
        String orderId = "it-order-" + UUID.randomUUID();
        Order order = new Order(new OrderId(orderId), "customer-it",
                List.of(new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90"))),
                OrderStatus.DELIVERED, Instant.now().minus(Duration.ofDays(2)), method, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        return orderId;
    }

    /** Una devolución guardada directamente por el port, en el estado que se pida (MongoDB le pone version 0). */
    private String givenReturn(String orderId, ReturnStatus status, Money amount) {
        ReturnRequest returnRequest = new ReturnRequest(ReturnId.newId(), new OrderId(orderId),
                List.of(new ReturnLine(SHOES, 1, ReturnReason.DAMAGED)), status, amount,
                status == ReturnStatus.REJECTED ? "Producto usado" : null, null,
                Instant.now().minus(Duration.ofHours(1)), null);
        StepVerifier.create(returnRepository.save(returnRequest)).expectNextCount(1).verifyComplete();
        return returnRequest.id().toString();
    }

    private String givenApprovedReturnPaidWith(PaymentMethod method) {
        return givenReturn(givenOrderPaidWith(method), ReturnStatus.APPROVED, AMOUNT);
    }

    private WebTestClient.ResponseSpec refund(String returnId) {
        return client.post().uri("/returns/{id}/refund", returnId).exchange();
    }

    private void assertStored(String returnId, Consumer<Document> assertions) {
        StepVerifier.create(mongoTemplate.findById(returnId, Document.class, "returns"))
                .assertNext(assertions)
                .verifyComplete();
    }

    private void assertStillApproved(String returnId) {
        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("APPROVED");
            assertThat(document.get("refund")).isNull();
            assertThat(document.getLong("version")).isZero();
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(String value) {
        return JSON.readValue(value, Map.class);
    }

    private static List<Map<String, Object>> refundedEvents(String returnId, int atLeast) {
        return returnEventsWithKey(returnId, atLeast, Duration.ofSeconds(15)).stream()
                .map(ConsumerRecord::value)
                .map(KafkaContainerSupport::fields)
                .filter(message -> "ReturnRefunded".equals(message.get("eventType")))
                .toList();
    }

    // --- tarjeta ---

    @Test
    void card_refund_is_200_refunded_with_the_reference_of_the_provider() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        PROVIDER.always(ok("rf_card_1"));

        refund(returnId)
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.id").isEqualTo(returnId)
                .jsonPath("$.status").isEqualTo("REFUNDED")
                .jsonPath("$.refundAmount.amount").isEqualTo("59.90")
                .jsonPath("$.refund.method").isEqualTo("CARD")
                .jsonPath("$.refund.reference").isEqualTo("rf_card_1")
                .jsonPath("$.refund.refundedAt").exists();
    }

    @Test
    void card_refund_is_stored_refunded_with_the_receipt_in_mongodb() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        PROVIDER.always(ok("rf_card_2"));

        refund(returnId).expectStatus().isOk();

        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("REFUNDED");
            assertThat(document.getLong("version")).isEqualTo(1L);
            Document receipt = document.get("refund", Document.class);
            assertThat(receipt.getString("method")).isEqualTo("CARD");
            assertThat(receipt.getString("reference")).isEqualTo("rf_card_2");
            assertThat(receipt.get("refundedAt")).isNotNull();
        });
    }

    /** F5: una llamada al proveedor, con Idempotency-Key = id de la devolución y el cuerpo del contrato. */
    @Test
    void card_refund_calls_the_provider_once_with_the_return_id_as_idempotency_key() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);

        refund(returnId).expectStatus().isOk();

        assertThat(PROVIDER.callsWithKey(returnId)).singleElement().satisfies(call -> {
            Map<String, Object> body = json(call.body());
            assertThat(body.get("amount")).isEqualTo("59.90");
            assertThat(body.get("currency")).isEqualTo("EUR");
            assertThat((String) body.get("orderId")).startsWith("it-order-");
        });
    }

    /** §5.2: el ReturnRefunded llega a returns.events con la clave = returnId y los campos de la spec (en Avro desde la etapa 5). */
    @Test
    void card_refund_publishes_return_refunded_to_kafka_with_the_return_id_as_key() {
        String orderId = givenOrderPaidWith(PaymentMethod.CARD);
        String returnId = givenReturn(orderId, ReturnStatus.APPROVED, AMOUNT);
        PROVIDER.always(ok("rf_card_3"));

        refund(returnId).expectStatus().isOk();

        List<ConsumerRecord<String, GenericRecord>> records = returnEventsWithKey(returnId, 1, Duration.ofSeconds(15));
        assertThat(records).singleElement().satisfies(kafkaRecord -> {
            assertThat(kafkaRecord.key()).isEqualTo(returnId);
            Map<String, Object> message = fields(kafkaRecord.value());
            assertThat(message).containsOnlyKeys("eventType", "returnId", "orderId", "refundAmount", "currency",
                    "paymentMethod", "refundReference", "occurredAt");
            assertThat(message)
                    .containsEntry("eventType", "ReturnRefunded")
                    .containsEntry("returnId", returnId)
                    .containsEntry("orderId", orderId)
                    .containsEntry("refundAmount", "59.90")
                    .containsEntry("currency", "EUR")
                    .containsEntry("paymentMethod", "CARD")
                    .containsEntry("refundReference", "rf_card_3");
            assertThat(Instant.parse((String) message.get("occurredAt"))).isNotNull();
        });
    }

    /** §9: un importe de 0,00 se reembolsa normal. */
    @Test
    void zero_amount_is_refunded_normally() {
        String returnId = givenReturn(givenOrderPaidWith(PaymentMethod.CARD), ReturnStatus.APPROVED, Money.euros("0.00"));

        refund(returnId)
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("REFUNDED");

        assertThat(json(PROVIDER.callsWithKey(returnId).getFirst().body())).containsEntry("amount", "0.00");
    }

    // --- tarjeta regalo y monedero ---

    @ParameterizedTest
    @EnumSource(value = PaymentMethod.class, names = {"GIFT_CARD", "WALLET"})
    void gift_card_and_wallet_are_refunded_without_calling_the_provider(PaymentMethod method) {
        String returnId = givenApprovedReturnPaidWith(method);

        refund(returnId)
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("REFUNDED")
                .jsonPath("$.refund.method").isEqualTo(method.name())
                .jsonPath("$.refund.reference").isEqualTo(method.name() + "-" + returnId);

        assertThat(PROVIDER.callsWithKey(returnId)).isEmpty();
        assertStored(returnId, document -> assertThat(document.get("refund", Document.class).getString("reference"))
                .isEqualTo(method.name() + "-" + returnId));
        assertThat(refundedEvents(returnId, 1)).singleElement()
                .satisfies(message -> assertThat(message).containsEntry("paymentMethod", method.name()));
    }

    // --- 409, 404 y 400 ---

    @Test
    void refunding_twice_is_409_invalid_transition_and_the_provider_is_called_once() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        refund(returnId).expectStatus().isOk();

        refund(returnId)
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo("REFUNDED");

        assertThat(PROVIDER.callsWithKey(returnId)).hasSize(1);
        assertStored(returnId, document -> assertThat(document.getLong("version")).isEqualTo(1L));
    }

    /** F2 y §9: REQUESTED o REJECTED → 409 sin llamar al proveedor; en MongoDB no cambia nada. */
    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "REJECTED"})
    void refunding_a_return_not_approved_is_409_and_the_provider_is_not_called(ReturnStatus status) {
        String returnId = givenReturn(givenOrderPaidWith(PaymentMethod.CARD), status, AMOUNT);

        refund(returnId)
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody()
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo(status.name());

        assertThat(PROVIDER.callsWithKey(returnId)).isEmpty();
        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo(status.name());
            assertThat(document.getLong("version")).isZero();
        });
    }

    @Test
    void refunding_a_missing_return_is_404() {
        String returnId = UUID.randomUUID().toString();

        refund(returnId)
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail").isEqualTo("No existe la devolución " + returnId);

        assertThat(PROVIDER.callsWithKey(returnId)).isEmpty();
    }

    @Test
    void refunding_with_an_id_that_is_not_a_uuid_is_400() {
        refund("no-es-un-uuid")
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
    }

    /** §3: el pedido de la devolución ha desaparecido → 500 genérico y no se paga. */
    @Test
    void return_whose_order_does_not_exist_is_500_without_paying() {
        String returnId = givenReturn("it-order-missing-" + UUID.randomUUID(), ReturnStatus.APPROVED, AMOUNT);

        refund(returnId)
                .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
                .expectBody().jsonPath("$.title").isEqualTo("Error interno");

        assertThat(PROVIDER.callsWithKey(returnId)).isEmpty();
        assertStillApproved(returnId);
    }

    // --- proveedor no disponible (F6) ---

    @Test
    void provider_down_is_503_the_return_stays_approved_and_when_it_is_back_the_refund_works() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        PROVIDER.always(status(500));

        refund(returnId)
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.title").isEqualTo("Proveedor de pagos no disponible")
                .consumeWith(result -> assertThat(new String(result.getResponseBodyContent()))
                        .doesNotContain("stacktrace interno")
                        .doesNotContain("500"));

        assertThat(PROVIDER.callsWithKey(returnId)).hasSize(3);
        assertStillApproved(returnId);

        PROVIDER.always(ok("rf_back"));
        refund(returnId)
                .expectStatus().isOk()
                .expectBody().jsonPath("$.refund.reference").isEqualTo("rf_back");

        assertThat(PROVIDER.callsWithKey(returnId)).hasSize(4)
                .allSatisfy(call -> assertThat(call.idempotencyKey()).isEqualTo(returnId));
        assertThat(refundedEvents(returnId, 1)).as("el 503 no publicó nada; solo el reembolso bueno")
                .singleElement()
                .satisfies(message -> assertThat(message).containsEntry("refundReference", "rf_back"));
    }

    @Test
    void provider_always_slow_is_503_after_3_attempts_and_the_return_stays_approved() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        PROVIDER.always(okAfter("rf_slow", Duration.ofSeconds(3)));

        refund(returnId).expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        assertThat(PROVIDER.callsWithKey(returnId)).hasSize(3);
        assertStillApproved(returnId);
    }

    @Test
    void provider_400_is_not_retried_and_is_503() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        PROVIDER.always(status(400));

        refund(returnId).expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

        assertThat(PROVIDER.callsWithKey(returnId)).hasSize(1);
        assertStillApproved(returnId);
    }

    /** §9: 200 con un refundId vacío, en blanco o de 5 000 caracteres, o un cuerpo que no es JSON → 503 y sigue APPROVED. */
    @ParameterizedTest
    @ValueSource(strings = {"EMPTY", "BLANK", "TOO_LONG", "NOT_JSON", "NO_REFUND_ID"})
    void invalid_provider_response_is_503_and_the_return_stays_approved(String kind) {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        PROVIDER.always(switch (kind) {
            case "EMPTY" -> ok("");
            case "BLANK" -> ok("   ");
            case "TOO_LONG" -> ok("r".repeat(5000));
            case "NOT_JSON" -> raw(200, "esto no es JSON");
            default -> raw(200, "{\"id\":\"rf_1\"}");
        });

        refund(returnId)
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody().jsonPath("$.title").isEqualTo("Proveedor de pagos no disponible");

        assertStillApproved(returnId);
    }

    // --- dos reembolsos a la vez ---

    record Outcome(int status, String body) {
    }

    private Mono<Outcome> sendRefund(WebClient webClient, String returnId) {
        return webClient.post().uri("/returns/{id}/refund", returnId)
                .exchangeToMono(response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(body -> new Outcome(response.statusCode().value(), body)));
    }

    /**
     * §3: dos reembolsos a la vez. El proveedor tarda 400 ms, así que los dos pasan F2 y le llaman
     * con la <b>misma</b> clave; al guardar gana uno (200) y el otro recibe 409 VERSION_CONFLICT.
     * En MongoDB queda REFUNDED una vez y en Kafka hay un solo ReturnRefunded.
     */
    @Test
    void two_refunds_at_the_same_time_one_wins_and_both_use_the_same_key() {
        String returnId = givenApprovedReturnPaidWith(PaymentMethod.CARD);
        PROVIDER.always(okAfter("rf_race", Duration.ofMillis(400)));
        WebClient webClient = WebClient.create("http://localhost:" + port);

        StepVerifier.create(Mono.zip(sendRefund(webClient, returnId), sendRefund(webClient, returnId)))
                .assertNext(outcomes -> {
                    assertThat(List.of(outcomes.getT1().status(), outcomes.getT2().status()))
                            .containsExactlyInAnyOrder(200, 409);
                    Outcome loser = outcomes.getT1().status() == 409 ? outcomes.getT1() : outcomes.getT2();
                    assertThat(loser.body()).contains("\"conflict\":\"VERSION_CONFLICT\"");
                })
                .expectComplete()
                .verify(Duration.ofSeconds(20));

        assertThat(PROVIDER.callsWithKey(returnId)).hasSize(2)
                .allSatisfy(call -> assertThat(call.idempotencyKey()).isEqualTo(returnId));
        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("REFUNDED");
            assertThat(document.getLong("version")).isEqualTo(1L);
        });
        assertThat(refundedEvents(returnId, 1)).hasSize(1);
    }
}
