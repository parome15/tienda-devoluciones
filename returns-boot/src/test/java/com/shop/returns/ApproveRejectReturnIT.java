package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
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
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.bson.Document;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Aprobar y rechazar de punta a punta: HTTP con {@code WebTestClient}, MongoDB real
 * (Testcontainers) y el bloqueo optimista con {@code @Version}. Cada test crea su propia
 * devolución con un id y un pedido únicos.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers(disabledWithoutDocker = false)
@Import(RequestReturnIT.FixedClockConfiguration.class)
class ApproveRejectReturnIT extends KafkaContainerSupport {

    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");
    private static final String REASON = "El producto se ha usado";

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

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

    // --- preparación ---

    private static String uniqueOrderId() {
        return "it-order-" + UUID.randomUUID();
    }

    /** Una devolución en REQUESTED guardada por el port: MongoDB le pone {@code version: 0}. */
    private String givenRequestedReturn() {
        ReturnRequest returnRequest = new ReturnRequest(ReturnId.newId(), new OrderId(uniqueOrderId()),
                List.of(new ReturnLine(TSHIRT, 1, ReturnReason.DAMAGED)), ReturnStatus.REQUESTED,
                Money.euros("9.99"), null, null, RequestReturnIT.NOW.minus(Duration.ofHours(1)), null);
        StepVerifier.create(returnRepository.save(returnRequest)).expectNextCount(1).verifyComplete();
        return returnRequest.id().toString();
    }

    private String givenDeliveredOrderWithThreeTshirts() {
        String orderId = uniqueOrderId();
        Order order = new Order(new OrderId(orderId), "customer-it",
                List.of(new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99"))),
                OrderStatus.DELIVERED, RequestReturnIT.NOW.minus(Duration.ofDays(2)), PaymentMethod.CARD, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        return orderId;
    }

    // --- peticiones ---

    private WebTestClient.ResponseSpec approve(String returnId) {
        return client.post().uri("/returns/{id}/approve", returnId).exchange();
    }

    private WebTestClient.ResponseSpec reject(String returnId, String json) {
        return client.post().uri("/returns/{id}/reject", returnId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(json)
                .exchange();
    }

    private static String reasonJson(String reasonAsJsonText) {
        return "{ \"reason\": \"" + reasonAsJsonText + "\" }";
    }

    // --- MongoDB ---

    /** Lee el documento tal cual está en MongoDB, sin pasar por los mappers. */
    private void assertStored(String returnId, Consumer<Document> assertions) {
        StepVerifier.create(mongoTemplate.findById(returnId, Document.class, "returns"))
                .assertNext(assertions)
                .verifyComplete();
    }

    private void assertStillRequested(String returnId) {
        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("REQUESTED");
            assertThat(document.get("rejectionReason")).isNull();
            assertThat(document.getLong("version")).isZero();
        });
    }

    // --- aprobar ---

    @Test
    void approve_is_200_approved_and_stored_with_version_1() {
        String returnId = givenRequestedReturn();

        approve(returnId)
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(returnId)
                .jsonPath("$.status").isEqualTo("APPROVED")
                .jsonPath("$.rejectionReason").doesNotExist();

        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("APPROVED");
            assertThat(document.getLong("version")).isEqualTo(1L);
            assertThat(document.get("rejectionReason")).isNull();
        });
    }

    @Test
    void approve_accepts_an_uppercase_uuid() {
        String returnId = givenRequestedReturn();

        approve(returnId.toUpperCase())
                .expectStatus().isOk()
                .expectBody().jsonPath("$.id").isEqualTo(returnId);
    }

    @Test
    void approving_twice_is_409_invalid_transition() {
        String returnId = givenRequestedReturn();
        approve(returnId).expectStatus().isOk();

        approve(returnId)
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(409)
                .jsonPath("$.title").isEqualTo("Transición de estado no permitida")
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo("APPROVED");

        assertStored(returnId, document -> assertThat(document.getLong("version")).isEqualTo(1L));
    }

    @Test
    void approving_a_rejected_return_is_409_invalid_transition() {
        String returnId = givenRequestedReturn();
        reject(returnId, reasonJson(REASON)).expectStatus().isOk();

        approve(returnId)
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody()
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo("REJECTED");
    }

    @Test
    void approving_a_missing_return_is_404() {
        String returnId = UUID.randomUUID().toString();

        approve(returnId)
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Devolución no encontrada")
                .jsonPath("$.detail").isEqualTo("No existe la devolución " + returnId);
    }

    @Test
    void approving_with_an_id_that_is_not_a_uuid_is_400() {
        approve("no-es-un-uuid")
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(400);
    }

    // --- rechazar ---

    @Test
    void reject_is_200_rejected_and_stores_the_reason() {
        String returnId = givenRequestedReturn();

        reject(returnId, reasonJson("  " + REASON + "  "))
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("REJECTED")
                .jsonPath("$.rejectionReason").isEqualTo(REASON);

        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("REJECTED");
            assertThat(document.getString("rejectionReason")).isEqualTo(REASON);
            assertThat(document.getLong("version")).isEqualTo(1L);
        });
    }

    @Test
    void rejecting_an_approved_return_is_409_with_current_status_approved() {
        String returnId = givenRequestedReturn();
        approve(returnId).expectStatus().isOk();

        reject(returnId, reasonJson(REASON))
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody()
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo("APPROVED");

        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("APPROVED");
            assertThat(document.get("rejectionReason")).isNull();
        });
    }

    @Test
    void rejecting_a_missing_return_is_404() {
        reject(UUID.randomUUID().toString(), reasonJson(REASON))
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.title").isEqualTo("Devolución no encontrada");
    }

    @Test
    void reject_with_a_reason_of_500_characters_is_200() {
        String returnId = givenRequestedReturn();
        String reason = "a".repeat(500);

        reject(returnId, reasonJson(reason)).expectStatus().isOk();

        assertStored(returnId, document -> assertThat(document.getString("rejectionReason")).isEqualTo(reason));
    }

    @Test
    void reject_with_line_breaks_in_the_reason_is_200_and_keeps_them() {
        String returnId = givenRequestedReturn();

        reject(returnId, reasonJson("Primera línea\\nSegunda línea")).expectStatus().isOk();

        assertStored(returnId, document ->
                assertThat(document.getString("rejectionReason")).isEqualTo("Primera línea\nSegunda línea"));
    }

    /**
     * Motivos que no valen → 400 y la devolución sigue en REQUESTED. Los {@code \\uXXXX} los
     * interpreta Jackson: U+2003 y U+001C pasan el {@code \S} del contrato y los para el mapper.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "{ }",
            "{ \"reason\": null }",
            "{ \"reason\": \"\" }",
            "{ \"reason\": \"   \" }",
            "{ \"reason\": \"\\u2003\" }",
            "{ \"reason\": \"\\u2003\\u2003\" }",
            "{ \"reason\": \"\\u001C\" }"})
    void invalid_reason_is_400_and_the_return_stays_requested(String json) {
        String returnId = givenRequestedReturn();

        reject(returnId, json)
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(400);

        assertStillRequested(returnId);
    }

    @Test
    void reason_of_only_unicode_spaces_is_400_from_the_mapper_not_500() {
        String returnId = givenRequestedReturn();

        reject(returnId, reasonJson("\\u2003\\u001C\\u2003"))
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.title").isEqualTo("Solicitud no válida")
                .jsonPath("$.detail").isEqualTo("El motivo del rechazo no puede estar en blanco");

        assertStillRequested(returnId);
    }

    /** Aclaración §2.1: U+00A0 (espacio no separable) también es "en blanco". */
    @Test
    void reason_of_only_non_breaking_spaces_is_400_and_the_return_stays_requested() {
        String returnId = givenRequestedReturn();

        reject(returnId, reasonJson("\\u00A0\\u00A0"))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.title").isEqualTo("Solicitud no válida")
                .jsonPath("$.detail").isEqualTo("El motivo del rechazo no puede estar en blanco");

        assertStillRequested(returnId);
    }

    @Test
    void reject_with_a_reason_of_501_characters_is_400_and_the_return_stays_requested() {
        String returnId = givenRequestedReturn();

        reject(returnId, reasonJson("a".repeat(501)))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);

        assertStillRequested(returnId);
    }

    // --- R6 de punta a punta ---

    @Test
    void after_rejecting_a_return_the_same_units_can_be_requested_again() {
        String orderId = givenDeliveredOrderWithThreeTshirts();
        String requestJson = "{ \"orderId\": \"%s\", \"lines\": [ { \"productId\": \"%s\", \"quantity\": %d, \"reason\": \"DAMAGED\" } ] }";

        String firstReturnId = client.post().uri("/returns")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestJson.formatted(orderId, TSHIRT, 3))
                .exchange()
                .expectStatus().isCreated()
                .expectBody().returnResult().getResponseHeaders().getLocation().getPath()
                .substring("/returns/".length());

        // Las 3 camisetas están gastadas: ni una más
        client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestJson.formatted(orderId, TSHIRT, 1)).exchange()
                .expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.rule").isEqualTo("QUANTITY_EXCEEDED");

        reject(firstReturnId, reasonJson(REASON)).expectStatus().isOk();

        // Rechazada, deja de gastar cantidad: se pueden volver a pedir las 3
        client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(requestJson.formatted(orderId, TSHIRT, 3)).exchange()
                .expectStatus().isCreated();
    }

    // --- bloqueo optimista ---

    /**
     * Determinista: dos copias leídas por el port (las dos con {@code version 0}); se guarda la
     * primera (pasa a 1) y al guardar la segunda MongoDB no encuentra la versión 0.
     */
    @Test
    void saving_a_stale_copy_fails_with_concurrent_update_keeping_the_cause() {
        String returnId = givenRequestedReturn();
        ReturnId id = ReturnId.of(returnId);

        Mono<ReturnRequest> secondSave = Mono.zip(returnRepository.findById(id), returnRepository.findById(id))
                .flatMap(copies -> returnRepository.save(copies.getT1().approve())
                        .then(returnRepository.save(copies.getT2().reject(REASON))));

        StepVerifier.create(secondSave)
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ConcurrentReturnUpdateException.class, ex -> {
                            assertThat(ex.returnId()).isEqualTo(id);
                            assertThat(ex.getCause()).isInstanceOf(OptimisticLockingFailureException.class);
                        }))
                .verify();

        assertStored(returnId, document -> {
            assertThat(document.getString("status")).isEqualTo("APPROVED");
            assertThat(document.getLong("version")).isEqualTo(1L);
            assertThat(document.get("rejectionReason")).isNull();
        });
    }

    /** Lo que ha contestado el servidor a una de las dos peticiones. */
    record Outcome(String action, int status, String body) {
    }

    private Mono<Outcome> send(WebClient webClient, String action, String returnId, String json) {
        WebClient.RequestBodySpec request = webClient.post().uri("/returns/{id}/{action}", returnId, action);
        WebClient.RequestHeadersSpec<?> withBody = json == null
                ? request
                : request.contentType(MediaType.APPLICATION_JSON).bodyValue(json);
        return withBody.exchangeToMono(response -> response.bodyToMono(String.class)
                .defaultIfEmpty("")
                .map(body -> new Outcome(action, response.statusCode().value(), body)));
    }

    /**
     * Aprobar y rechazar a la vez la misma devolución, con un {@code WebClient} no bloqueante
     * contra el puerto real: {@code Mono.zip} lanza las dos peticiones a la vez. Siempre gana
     * una (200) y la otra recibe 409, sea INVALID_TRANSITION (llegó cuando ya estaba guardada) o
     * VERSION_CONFLICT (las dos leyeron la versión 0). En MongoDB queda solo la que ganó.
     */
    @RepeatedTest(20)
    void approving_and_rejecting_at_the_same_time_only_one_wins() {
        String returnId = givenRequestedReturn();
        WebClient webClient = WebClient.create("http://localhost:" + port);

        Mono<List<Object>> race = Mono.zip(
                        send(webClient, "approve", returnId, null),
                        send(webClient, "reject", returnId, reasonJson(REASON)))
                .flatMap(outcomes -> mongoTemplate.findById(returnId, Document.class, "returns")
                        .map(document -> List.<Object>of(outcomes.getT1(), outcomes.getT2(), document)));

        StepVerifier.create(race)
                .assertNext(result -> {
                    Outcome approve = (Outcome) result.get(0);
                    Outcome reject = (Outcome) result.get(1);
                    Document stored = (Document) result.get(2);
                    assertThat(List.of(approve.status(), reject.status())).containsExactlyInAnyOrder(200, 409);

                    Outcome winner = approve.status() == 200 ? approve : reject;
                    Outcome loser = winner == approve ? reject : approve;
                    String conflict = loser.body().contains("\"conflict\":\"VERSION_CONFLICT\"")
                            ? "VERSION_CONFLICT" : "INVALID_TRANSITION";
                    assertThat(loser.body()).contains("\"conflict\":\"" + conflict + "\"");

                    String expectedStatus = winner == approve ? "APPROVED" : "REJECTED";
                    assertThat(stored.getString("status")).isEqualTo(expectedStatus);
                    assertThat(stored.getLong("version")).isEqualTo(1L);
                    if (winner == approve) {
                        assertThat(stored.get("rejectionReason")).isNull();
                    } else {
                        assertThat(stored.getString("rejectionReason")).isEqualTo(REASON);
                    }
                })
                .verifyComplete();
    }
}
