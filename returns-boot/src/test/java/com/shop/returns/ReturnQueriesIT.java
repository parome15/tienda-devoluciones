package com.shop.returns;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.test.StepVerifier;

/**
 * Consultas de punta a punta: {@code GET /returns/{id}} y {@code GET /orders/{id}/returns}
 * sobre un MongoDB real. Cada test usa ids de pedido y de devolución únicos.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers(disabledWithoutDocker = false)
@Import(RequestReturnIT.FixedClockConfiguration.class)
class ReturnQueriesIT extends KafkaContainerSupport {

    private static final Instant NOW = RequestReturnIT.NOW;
    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    WebTestClient client;
    @Autowired
    ReturnRepositoryPort returnRepository;

    private static String uniqueOrderId() {
        return "it-order-" + UUID.randomUUID();
    }

    private ReturnRequest givenReturn(ReturnId id, String orderId, ReturnStatus status, Instant requestedAt) {
        ReturnRequest returnRequest = new ReturnRequest(id, new OrderId(orderId),
                List.of(new ReturnLine(TSHIRT, 1, ReturnReason.DAMAGED)), status, Money.euros("9.99"),
                status == ReturnStatus.REJECTED ? "Producto usado" : null, null, requestedAt, null);
        StepVerifier.create(returnRepository.save(returnRequest)).expectNextCount(1).verifyComplete();
        return returnRequest;
    }

    private ReturnRequest givenReturn(String orderId, ReturnStatus status, Instant requestedAt) {
        return givenReturn(ReturnId.newId(), orderId, status, requestedAt);
    }

    // --- GET /returns/{id} ---

    @Test
    void get_returns_200_with_the_stored_data() {
        ReturnRequest stored = givenReturn(uniqueOrderId(), ReturnStatus.REQUESTED, NOW.minus(Duration.ofHours(2)));

        client.get().uri("/returns/{id}", stored.id().toString()).exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.id").isEqualTo(stored.id().toString())
                .jsonPath("$.orderId").isEqualTo(stored.orderId().value())
                .jsonPath("$.status").isEqualTo("REQUESTED")
                .jsonPath("$.lines[0].productId").isEqualTo("sku-tshirt-m")
                .jsonPath("$.refundAmount.amount").isEqualTo("9.99")
                .jsonPath("$.requestedAt").isEqualTo("2026-12-26T10:00:00Z")
                .jsonPath("$.rejectionReason").doesNotExist();
    }

    @Test
    void get_after_rejecting_by_http_includes_the_reason() {
        ReturnRequest stored = givenReturn(uniqueOrderId(), ReturnStatus.REQUESTED, NOW.minus(Duration.ofHours(1)));
        client.post().uri("/returns/{id}/reject", stored.id().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"reason\": \"El producto se ha usado\" }")
                .exchange()
                .expectStatus().isOk();

        client.get().uri("/returns/{id}", stored.id().toString()).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("REJECTED")
                .jsonPath("$.rejectionReason").isEqualTo("El producto se ha usado");
    }

    @Test
    void get_of_a_missing_return_is_404() {
        client.get().uri("/returns/{id}", UUID.randomUUID().toString()).exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.title").isEqualTo("Devolución no encontrada");
    }

    @Test
    void get_with_an_id_that_is_not_a_uuid_is_400() {
        client.get().uri("/returns/{id}", "abc").exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
    }

    // --- GET /orders/{id}/returns ---

    /** Se guardan en orden inverso: el orden de la respuesta lo pone MongoDB por requestedAt. */
    @Test
    void lists_the_returns_of_an_order_by_requested_at() {
        String orderId = uniqueOrderId();
        ReturnRequest later = givenReturn(orderId, ReturnStatus.REQUESTED, NOW.minus(Duration.ofHours(1)));
        ReturnRequest earlier = givenReturn(orderId, ReturnStatus.REJECTED, NOW.minus(Duration.ofDays(1)));
        givenReturn(uniqueOrderId(), ReturnStatus.REQUESTED, NOW); // de otro pedido: no sale

        client.get().uri("/orders/{id}/returns", orderId).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].id").isEqualTo(earlier.id().toString())
                .jsonPath("$[0].status").isEqualTo("REJECTED")
                .jsonPath("$[0].rejectionReason").isEqualTo("Producto usado")
                .jsonPath("$[1].id").isEqualTo(later.id().toString())
                .jsonPath("$[1].status").isEqualTo("REQUESTED")
                .jsonPath("$[1].rejectionReason").doesNotExist();
    }

    /** §9: con el mismo requestedAt, desempata el id. Se guarda primero el id mayor. */
    @Test
    void returns_with_the_same_requested_at_are_sorted_by_id() {
        String orderId = uniqueOrderId();
        Instant sameTime = NOW.minus(Duration.ofHours(3));
        ReturnId bigger = ReturnId.of("ffffffff-0000-4000-8000-" + randomSuffix());
        ReturnId smaller = ReturnId.of("00000000-0000-4000-8000-" + randomSuffix());
        givenReturn(bigger, orderId, ReturnStatus.REQUESTED, sameTime);
        givenReturn(smaller, orderId, ReturnStatus.APPROVED, sameTime);

        client.get().uri("/orders/{id}/returns", orderId).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].id").isEqualTo(smaller.toString())
                .jsonPath("$[1].id").isEqualTo(bigger.toString());
    }

    /** 12 cifras hexadecimales: la última parte de un UUID, distinta en cada test. */
    private static String randomSuffix() {
        return UUID.randomUUID().toString().substring(24);
    }

    @Test
    void order_without_returns_is_200_with_an_empty_list() {
        String orderId = uniqueOrderId();
        givenReturn(uniqueOrderId(), ReturnStatus.REQUESTED, NOW); // otro pedido sí tiene

        client.get().uri("/orders/{id}/returns", orderId).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
    }

    @Test
    void order_that_does_not_exist_is_200_with_an_empty_list() {
        client.get().uri("/orders/{id}/returns", "it-pedido-que-no-existe-" + UUID.randomUUID()).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
    }
}
