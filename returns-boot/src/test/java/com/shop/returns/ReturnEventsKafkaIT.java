package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerRecord;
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
 * Spec §5.2 y §8: los eventos de solicitar, aprobar y rechazar (etapas 1 y 2) también llegan a
 * {@code returns.events}, con la clave = id de la devolución, en orden y con los campos de la spec.
 * Desde la etapa 5 se leen en Avro con {@code KafkaAvroDeserializer} (ver {@link KafkaContainerSupport}).
 * La hora está fijada ({@link RequestReturnIT.FixedClockConfiguration}) para comprobar {@code occurredAt}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient(timeout = "20s")
@Testcontainers(disabledWithoutDocker = false)
@Import(RequestReturnIT.FixedClockConfiguration.class)
class ReturnEventsKafkaIT extends KafkaContainerSupport {

    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");
    private static final String OCCURRED_AT = RequestReturnIT.NOW.toString();

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    WebTestClient client;
    @Autowired
    com.shop.returns.domain.port.OrderRepositoryPort orderRepository;

    private String givenDeliveredOrder() {
        String orderId = "it-order-" + UUID.randomUUID();
        Order order = new Order(new OrderId(orderId), "customer-it",
                List.of(new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99"))),
                OrderStatus.DELIVERED, RequestReturnIT.NOW.minus(Duration.ofDays(2)), PaymentMethod.CARD, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        return orderId;
    }

    private String requestReturn(String orderId) {
        String json = "{ \"orderId\": \"%s\", \"lines\": [ { \"productId\": \"%s\", \"quantity\": 2, \"reason\": \"DAMAGED\" } ] }"
                .formatted(orderId, TSHIRT);
        return client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange()
                .expectStatus().isCreated()
                .expectBody().returnResult().getResponseHeaders().getLocation().getPath()
                .substring("/returns/".length());
    }

    /** Los campos que no son null del evento Avro (lo mismo que escribía el JSON de las etapas 3 y 4). */
    private static Map<String, Object> json(ConsumerRecord<String, GenericRecord> kafkaRecord) {
        return fields(kafkaRecord.value());
    }

    @Test
    void requesting_a_return_publishes_return_requested_with_only_the_amount() {
        String orderId = givenDeliveredOrder();
        String returnId = requestReturn(orderId);

        assertThat(returnEventsWithKey(returnId, 1, Duration.ofSeconds(15))).singleElement().satisfies(kafkaRecord -> {
            assertThat(kafkaRecord.key()).isEqualTo(returnId);
            assertThat(json(kafkaRecord)).containsExactlyInAnyOrderEntriesOf(Map.of(
                    "eventType", "ReturnRequested",
                    "returnId", returnId,
                    "orderId", orderId,
                    "refundAmount", "19.98",
                    "currency", "EUR",
                    "occurredAt", OCCURRED_AT));
        });
    }

    @Test
    void approving_publishes_return_approved_after_return_requested_with_the_same_key() {
        String orderId = givenDeliveredOrder();
        String returnId = requestReturn(orderId);

        client.post().uri("/returns/{id}/approve", returnId).exchange().expectStatus().isOk();

        List<ConsumerRecord<String, GenericRecord>> records = returnEventsWithKey(returnId, 2, Duration.ofSeconds(15));
        assertThat(records).extracting(kafkaRecord -> json(kafkaRecord).get("eventType"))
                .containsExactly("ReturnRequested", "ReturnApproved");
        assertThat(records).extracting(ConsumerRecord::key).containsOnly(returnId);
        assertThat(records).extracting(ConsumerRecord::partition).as("misma clave, misma partición").hasSize(2)
                .containsOnly(records.getFirst().partition());
        assertThat(json(records.get(1))).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnApproved",
                "returnId", returnId,
                "orderId", orderId,
                "refundAmount", "19.98",
                "currency", "EUR",
                "occurredAt", OCCURRED_AT));
    }

    @Test
    void rejecting_publishes_return_rejected_with_the_reason_instead_of_the_amount() {
        String orderId = givenDeliveredOrder();
        String returnId = requestReturn(orderId);

        client.post().uri("/returns/{id}/reject", returnId).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"reason\": \"  Producto usado  \" }").exchange()
                .expectStatus().isOk();

        List<ConsumerRecord<String, GenericRecord>> records = returnEventsWithKey(returnId, 2, Duration.ofSeconds(15));
        assertThat(records).hasSize(2);
        assertThat(json(records.get(1))).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnRejected",
                "returnId", returnId,
                "orderId", orderId,
                "rejectionReason", "Producto usado",
                "occurredAt", OCCURRED_AT));
    }
}
