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
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.test.StepVerifier;

/**
 * {@code POST /returns} de punta a punta: HTTP con {@code WebTestClient}, reglas R1–R6 y lo
 * guardado en un MongoDB real (Testcontainers). La hora está fijada con un {@code Clock}
 * {@code @Primary} para probar el día 30 y el 31. Cada test usa un id de pedido único.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers(disabledWithoutDocker = false)
@Import(RequestReturnIT.FixedClockConfiguration.class)
class RequestReturnIT extends KafkaContainerSupport {

    static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    private static final ProductId SHOES = new ProductId("sku-shoes-42");
    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");
    private static final ProductId TOOTHBRUSH = new ProductId("sku-toothbrush");
    private static final ProductId EBOOK = new ProductId("sku-ebook");

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    /** Otro nombre de bean que el de {@code ClockConfiguration}: Boot no deja sobrescribirlo. */
    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfiguration {

        @Bean
        @Primary
        Clock fixedTestClock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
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

    // --- preparación ---

    private static String uniqueOrderId() {
        return "it-order-" + UUID.randomUUID();
    }

    private static List<OrderLine> defaultLines() {
        return List.of(
                new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90")),
                new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99")),
                new OrderLine(TOOTHBRUSH, "Cepillo de dientes", "HYGIENE", 1, Money.euros("39.95")),
                new OrderLine(EBOOK, "Libro electrónico", "DIGITAL", 1, Money.euros("7.99")));
    }

    private String givenOrderDeliveredAgo(Duration ago) {
        return givenOrder(OrderStatus.DELIVERED, NOW.minus(ago));
    }

    private String givenOrder(OrderStatus status, Instant deliveredAt) {
        String orderId = uniqueOrderId();
        Order order = new Order(new OrderId(orderId), "customer-it", defaultLines(), status, deliveredAt,
                PaymentMethod.CARD, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        return orderId;
    }

    private void givenPreviousReturn(String orderId, ReturnStatus status, ProductId productId, int quantity) {
        ReturnRequest previous = new ReturnRequest(ReturnId.newId(), new OrderId(orderId),
                List.of(new ReturnLine(productId, quantity, ReturnReason.OTHER)), status, Money.euros("1.00"),
                status == ReturnStatus.REJECTED ? "Producto usado" : null, null, NOW.minus(Duration.ofDays(1)), null);
        StepVerifier.create(returnRepository.save(previous)).expectNextCount(1).verifyComplete();
    }

    // --- petición ---

    private static String line(ProductId productId, int quantity) {
        return "{ \"productId\": \"%s\", \"quantity\": %d, \"reason\": \"DAMAGED\" }".formatted(productId, quantity);
    }

    private WebTestClient.ResponseSpec requestReturn(String orderId, String... lines) {
        return client.post().uri("/returns")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"orderId\": \"%s\", \"lines\": [ %s ] }".formatted(orderId, String.join(",", lines)))
                .exchange();
    }

    private void expectRuleViolation(WebTestClient.ResponseSpec response, String rule) {
        response.expectStatus().isEqualTo(422)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(422)
                .jsonPath("$.title").isEqualTo("Regla de devolución incumplida")
                .jsonPath("$.detail").exists()
                .jsonPath("$.rule").isEqualTo(rule);
    }

    private void expectReturnsStored(String orderId, long count) {
        StepVerifier.create(mongoTemplate.count(Query.query(Criteria.where("orderId").is(orderId)), "returns"))
                .expectNext(count)
                .verifyComplete();
    }

    // --- 201 ---

    @Test
    void accepted_return_is_stored_in_requested_with_the_right_amount() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(5));

        requestReturn(orderId, line(SHOES, 1), line(TSHIRT, 3))
                .expectStatus().isCreated()
                .expectHeader().value(HttpHeaders.LOCATION, location -> {
                    assertThat(location).startsWith("/returns/");
                    assertStoredReturn(location.substring("/returns/".length()), orderId);
                })
                .expectBody()
                .jsonPath("$.orderId").isEqualTo(orderId)
                .jsonPath("$.status").isEqualTo("REQUESTED")
                .jsonPath("$.refundAmount.amount").isEqualTo("89.87")
                .jsonPath("$.refundAmount.currency").isEqualTo("EUR")
                .jsonPath("$.requestedAt").isEqualTo("2026-12-26T12:00:00Z")
                .jsonPath("$.lines.length()").isEqualTo(2);
    }

    /** Lee el documento tal cual está en MongoDB, sin pasar por los mappers. */
    private void assertStoredReturn(String returnId, String orderId) {
        StepVerifier.create(mongoTemplate.findById(returnId, Document.class, "returns"))
                .assertNext(document -> {
                    assertThat(document.getString("orderId")).isEqualTo(orderId);
                    assertThat(document.getString("status")).isEqualTo("REQUESTED");
                    Document refund = document.get("refundAmount", Document.class);
                    assertThat(refund.get("amount")).isInstanceOf(Decimal128.class);
                    assertThat(refund.get("amount", Decimal128.class).bigDecimalValue())
                            .isEqualByComparingTo(new BigDecimal("89.87"));
                    assertThat(refund.getString("currency")).isEqualTo("EUR");
                    assertThat(document.getList("lines", Document.class)).hasSize(2);
                    assertThat(document.get("rejectionReason")).isNull();
                    assertThat(document.getLong("version")).isZero();
                })
                .verifyComplete();
    }

    @Test
    void refund_with_decimals_is_exact() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(1));

        requestReturn(orderId, line(TSHIRT, 3))
                .expectStatus().isCreated()
                .expectBody().jsonPath("$.refundAmount.amount").isEqualTo("29.97");
    }

    // --- 404 (R1) ---

    @Test
    void unknown_order_is_404() {
        String orderId = uniqueOrderId();

        requestReturn(orderId, line(SHOES, 1))
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.detail").value(detail -> assertThat((String) detail).contains(orderId));

        expectReturnsStored(orderId, 0);
    }

    // --- 422 R2 ---

    @Test
    void order_not_delivered_is_422_order_not_delivered() {
        String orderId = givenOrder(OrderStatus.CREATED, null);

        expectRuleViolation(requestReturn(orderId, line(SHOES, 1)), "ORDER_NOT_DELIVERED");
        expectReturnsStored(orderId, 0);
    }

    // --- R3: día 30 y 31 ---

    @Test
    void return_exactly_30_days_after_delivery_is_accepted() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(30));

        requestReturn(orderId, line(SHOES, 1)).expectStatus().isCreated();
        expectReturnsStored(orderId, 1);
    }

    @Test
    void return_30_days_and_one_second_after_delivery_is_422() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(30).plusSeconds(1));

        expectRuleViolation(requestReturn(orderId, line(SHOES, 1)), "RETURN_WINDOW_EXPIRED");
    }

    @Test
    void return_31_days_after_delivery_is_422_return_window_expired() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(31));

        expectRuleViolation(requestReturn(orderId, line(SHOES, 1)), "RETURN_WINDOW_EXPIRED");
        expectReturnsStored(orderId, 0);
    }

    // --- R4 (categorías por defecto de application.yml) ---

    @Test
    void hygiene_product_is_422_excluded_category() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        expectRuleViolation(requestReturn(orderId, line(SHOES, 1), line(TOOTHBRUSH, 1)), "EXCLUDED_CATEGORY");
        expectReturnsStored(orderId, 0);
    }

    @Test
    void digital_product_is_422_excluded_category() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        expectRuleViolation(requestReturn(orderId, line(EBOOK, 1)), "EXCLUDED_CATEGORY");
    }

    // --- R5 ---

    @Test
    void product_not_in_order_is_422_product_not_in_order() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        expectRuleViolation(requestReturn(orderId, line(SHOES, 1), line(new ProductId("sku-otro"), 1)),
                "PRODUCT_NOT_IN_ORDER");
        expectReturnsStored(orderId, 0);
    }

    // --- R6 ---

    @Test
    void more_units_than_purchased_is_422_quantity_exceeded() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        expectRuleViolation(requestReturn(orderId, line(TSHIRT, 4)), "QUANTITY_EXCEEDED");
        expectReturnsStored(orderId, 0);
    }

    @Test
    void previous_requested_return_counts_and_rejected_one_does_not() {
        // 3 camisetas: 1 en una devolución REQUESTED (cuenta) y 2 en una REJECTED (no cuenta)
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));
        givenPreviousReturn(orderId, ReturnStatus.REQUESTED, TSHIRT, 1);
        givenPreviousReturn(orderId, ReturnStatus.REJECTED, TSHIRT, 2);

        expectRuleViolation(requestReturn(orderId, line(TSHIRT, 3)), "QUANTITY_EXCEEDED");
        requestReturn(orderId, line(TSHIRT, 2)).expectStatus().isCreated();
        // Ya están gastadas las 3: la REQUESTED anterior y la que se acaba de crear
        expectRuleViolation(requestReturn(orderId, line(TSHIRT, 1)), "QUANTITY_EXCEEDED");
        expectReturnsStored(orderId, 3);
    }

    @Test
    void only_rejected_previous_return_leaves_all_units_available() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));
        givenPreviousReturn(orderId, ReturnStatus.REJECTED, TSHIRT, 3);

        requestReturn(orderId, line(TSHIRT, 3)).expectStatus().isCreated();
    }

    @Test
    void two_previous_returns_of_the_same_product_are_added_up() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));
        givenPreviousReturn(orderId, ReturnStatus.REQUESTED, TSHIRT, 1);
        givenPreviousReturn(orderId, ReturnStatus.APPROVED, TSHIRT, 1);

        expectRuleViolation(requestReturn(orderId, line(TSHIRT, 2)), "QUANTITY_EXCEEDED");
        requestReturn(orderId, line(TSHIRT, 1)).expectStatus().isCreated();
    }

    // --- orden de la cadena ---

    @Test
    void window_is_checked_before_category() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(45));

        expectRuleViolation(requestReturn(orderId, line(TOOTHBRUSH, 1)), "RETURN_WINDOW_EXPIRED");
    }

    @Test
    void category_is_checked_before_quantity() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        expectRuleViolation(requestReturn(orderId, line(TOOTHBRUSH, 2)), "EXCLUDED_CATEGORY");
    }

    // --- 400 ---

    @Test
    void quantity_zero_is_400_and_nothing_is_stored() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        requestReturn(orderId, line(SHOES, 0))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.errors").isArray();

        expectReturnsStored(orderId, 0);
    }

    @Test
    void quantity_100_is_400_and_nothing_is_stored() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        requestReturn(orderId, line(TSHIRT, 100))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400);

        expectReturnsStored(orderId, 0);
    }

    @Test
    void malformed_json_is_400_with_problem_details() {
        client.post().uri("/returns")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"orderId\": ")
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(400);
    }

    @Test
    void unknown_reason_is_400_with_problem_details() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        client.post().uri("/returns")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"orderId\": \"%s\", \"lines\": [ { \"productId\": \"sku-shoes-42\", \"quantity\": 1, \"reason\": \"BORED\" } ] }"
                        .formatted(orderId))
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(400);

        expectReturnsStored(orderId, 0);
    }

    @Test
    void repeated_product_is_400() {
        String orderId = givenOrderDeliveredAgo(Duration.ofDays(2));

        requestReturn(orderId, line(TSHIRT, 1), line(TSHIRT, 1))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);

        expectReturnsStored(orderId, 0);
    }

    // --- índice ---

    @Test
    void returns_collection_has_an_index_on_order_id() {
        StepVerifier.create(mongoTemplate.indexOps("returns").getIndexInfo()
                        .filter(index -> index.isIndexForFields(List.of("orderId")))
                        .map(IndexInfo::getName))
                .assertNext(name -> assertThat(name).isNotBlank())
                .verifyComplete();
    }
}
