package com.shop.returns;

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
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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

/**
 * Reembolso con el <b>simulador real</b> del proveedor de pagos (spec §7.1), como en el perfil
 * local: la aplicación se llama a sí misma por HTTP. Por eso el puerto se fija antes de arrancar
 * (uno libre) y {@code payments.base-url} apunta a él. Para saber cuántas veces "paga" el
 * simulador se leen sus logs ("Reembolso pagado" / "Reembolso repetido") con {@link CapturedOutput}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT, properties = {
        "payments.simulator.enabled=true",
        "payments.simulator.failure-mode=NONE",
        "payments.timeout=2s",
        "payments.retry.wait-duration=20ms",
        "payments.circuit-breaker.sliding-window-size=100",
        "payments.circuit-breaker.minimum-number-of-calls=100"})
@AutoConfigureWebTestClient(timeout = "20s")
@Testcontainers(disabledWithoutDocker = false)
@ExtendWith(OutputCaptureExtension.class)
class RefundWithSimulatorIT extends KafkaContainerSupport {

    private static final ProductId SHOES = new ProductId("sku-shoes-42");
    private static final int PORT = freePort();

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @DynamicPropertySource
    static void selfCallingSimulator(DynamicPropertyRegistry registry) {
        registry.add("server.port", () -> PORT);
        registry.add("payments.base-url", () -> "http://localhost:" + PORT);
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    WebTestClient client;
    @Autowired
    OrderRepositoryPort orderRepository;
    @Autowired
    ReturnRepositoryPort returnRepository;
    @Autowired
    ReactiveMongoTemplate mongoTemplate;

    @AfterEach
    void simulatorBackToNormal() {
        changeFailureMode("NONE");
    }

    // --- preparación ---

    private String givenApprovedCardReturn() {
        String orderId = "it-order-" + UUID.randomUUID();
        Order order = new Order(new OrderId(orderId), "customer-it",
                List.of(new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90"))),
                OrderStatus.DELIVERED, Instant.now().minus(Duration.ofDays(2)), PaymentMethod.CARD, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        ReturnRequest returnRequest = new ReturnRequest(ReturnId.newId(), new OrderId(orderId),
                List.of(new ReturnLine(SHOES, 1, ReturnReason.DAMAGED)), ReturnStatus.APPROVED,
                Money.euros("59.90"), null, null, Instant.now().minus(Duration.ofHours(1)), null);
        StepVerifier.create(returnRepository.save(returnRequest)).expectNextCount(1).verifyComplete();
        return returnRequest.id().toString();
    }

    private WebTestClient.ResponseSpec refund(String returnId) {
        return client.post().uri("/returns/{id}/refund", returnId).exchange();
    }

    private void changeFailureMode(String mode) {
        client.put().uri("/simulator/payments/failure-mode").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"mode\": \"" + mode + "\" }").exchange()
                .expectStatus().isOk();
    }

    private static int occurrences(CapturedOutput output, String text) {
        String all = output.getOut();
        int count = 0;
        for (int from = all.indexOf(text); from >= 0; from = all.indexOf(text, from + text.length())) {
            count++;
        }
        return count;
    }

    private static int payments(CapturedOutput output, String returnId) {
        return occurrences(output, "Reembolso pagado para la clave " + returnId);
    }

    private static int repeats(CapturedOutput output, String returnId) {
        return occurrences(output, "Reembolso repetido para la clave " + returnId);
    }

    // --- tests ---

    @Test
    void card_refund_through_the_simulator_is_200_and_pays_once(CapturedOutput output) {
        String returnId = givenApprovedCardReturn();

        refund(returnId)
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("REFUNDED")
                .jsonPath("$.refund.reference").value(reference -> assertThat((String) reference).startsWith("rf_"));

        assertThat(payments(output, returnId)).isEqualTo(1);
        assertThat(repeats(output, returnId)).isZero();
    }

    /**
     * §3 "si se paga pero falla al guardar": el proveedor ya pagó con esa clave (aquí se le llama
     * a mano) y la devolución sigue en APPROVED. Al reembolsar, el simulador reconoce la clave,
     * devuelve el mismo refundId sin pagar y la devolución queda REFUNDED con esa referencia.
     */
    @Test
    void paid_but_not_saved_then_retrying_does_not_pay_again_and_keeps_the_same_reference(CapturedOutput output) {
        String returnId = givenApprovedCardReturn();
        String firstRefundId = client.post().uri("/simulator/payments/refunds")
                .header("Idempotency-Key", returnId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"orderId\": \"x\", \"amount\": \"59.90\", \"currency\": \"EUR\" }")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        refund(returnId)
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("REFUNDED")
                .jsonPath("$.refund.reference").value(reference -> assertThat(firstRefundId).contains((String) reference));

        assertThat(payments(output, returnId)).isEqualTo(1);
        assertThat(repeats(output, returnId)).isEqualTo(1);
    }

    record Outcome(int status, String body) {
    }

    private static Mono<Outcome> sendRefund(WebClient webClient, String returnId) {
        return webClient.post().uri("/returns/{id}/refund", returnId)
                .exchangeToMono(response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .map(body -> new Outcome(response.statusCode().value(), body)));
    }

    /**
     * §3 "dos reembolsos a la vez": un 200 y un 409 (VERSION_CONFLICT si los dos llegaron a pagar,
     * INVALID_TRANSITION si el segundo leyó ya REFUNDED) y el simulador <b>paga una sola vez</b>.
     */
    @RepeatedTest(5)
    void two_refunds_at_the_same_time_the_simulator_pays_only_once(CapturedOutput output) {
        String returnId = givenApprovedCardReturn();
        WebClient webClient = WebClient.create("http://localhost:" + PORT);

        StepVerifier.create(Mono.zip(sendRefund(webClient, returnId), sendRefund(webClient, returnId)))
                .assertNext(outcomes -> {
                    assertThat(List.of(outcomes.getT1().status(), outcomes.getT2().status()))
                            .containsExactlyInAnyOrder(200, 409);
                    Outcome loser = outcomes.getT1().status() == 409 ? outcomes.getT1() : outcomes.getT2();
                    assertThat(loser.body()).containsAnyOf("\"conflict\":\"VERSION_CONFLICT\"",
                            "\"conflict\":\"INVALID_TRANSITION\"");
                })
                .expectComplete()
                .verify(Duration.ofSeconds(20));

        assertThat(payments(output, returnId)).isEqualTo(1);
        assertThat(repeats(output, returnId)).isLessThanOrEqualTo(1);
        StepVerifier.create(mongoTemplate.findById(returnId, Document.class, "returns"))
                .assertNext(document -> {
                    assertThat(document.getString("status")).isEqualTo("REFUNDED");
                    assertThat(document.getLong("version")).isEqualTo(1L);
                })
                .verifyComplete();
    }

    /** Modo ERROR del simulador → 503 y sigue APPROVED; con NONE otra vez → 200. */
    @Test
    void simulator_in_error_mode_is_503_and_after_going_back_to_none_the_refund_works(CapturedOutput output) {
        String returnId = givenApprovedCardReturn();
        changeFailureMode("ERROR");

        refund(returnId)
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody().jsonPath("$.title").isEqualTo("Proveedor de pagos no disponible");
        StepVerifier.create(mongoTemplate.findById(returnId, Document.class, "returns"))
                .assertNext(document -> assertThat(document.getString("status")).isEqualTo("APPROVED"))
                .verifyComplete();
        assertThat(payments(output, returnId)).isZero();

        changeFailureMode("NONE");
        refund(returnId).expectStatus().isOk();
        assertThat(payments(output, returnId)).isEqualTo(1);
    }
}
