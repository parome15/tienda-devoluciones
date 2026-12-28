package com.shop.returns;

import static com.shop.returns.OrderDeliveredKafka.WAIT;
import static com.shop.returns.OrderDeliveredKafka.recordsWithKey;
import static com.shop.returns.OrderDeliveredKafka.header;
import static com.shop.returns.OrderDeliveredKafka.orderJson;
import static com.shop.returns.OrderDeliveredKafka.record;
import static com.shop.returns.OrderDeliveredKafka.send;
import static com.shop.returns.OrderDeliveredKafka.uniqueId;
import static com.shop.returns.OrderDeliveredKafka.utf8;
import static com.shop.returns.OrderDeliveredKafka.yesterday;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.port.OrderRepositoryPort;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.test.StepVerifier;

/**
 * Spec etapa 4 §7 (integración): el consumidor de {@code orders.delivered} con la configuración
 * real de {@code application.yml} (topic, DLQ, grupo {@code returns-service}, content-type,
 * reintentos), Kafka y MongoDB reales.
 *
 * <p>Es uno de los dos IT que arrancan el consumidor ({@code it.order-consumer.enabled=true}, ver
 * {@link KafkaContainerSupport}); los contextos de las demás clases no lo arrancan, así ningún
 * otro contexto en caché se queda con los mensajes de este.
 *
 * <p>Para saber que un mensaje ya se ha procesado aunque no deje rastro (O2 no guarda nada), se
 * manda detrás un <b>marcador</b> con la misma clave (misma partición, se procesa después) y se
 * espera a que el marcador esté en MongoDB.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = KafkaContainerSupport.ORDER_CONSUMER_ENABLED + "=true")
@AutoConfigureWebTestClient(timeout = "20s")
@Testcontainers(disabledWithoutDocker = false)
class OrderDeliveredConsumerIT extends KafkaContainerSupport {

    private static final String TOPIC = "orders.delivered";
    private static final String DLQ = "orders.delivered.dlq";

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    WebTestClient client;
    @Autowired
    OrderRepositoryPort orderRepository;

    @BeforeAll
    static void createDlqTopic() {
        // Así el lector de la DLQ tiene topic aunque aún no haya llegado nada
        send(DLQ, List.of(record(DLQ, "warm-up", "warm-up")));
    }

    // --- ayudas ---

    private Order awaitOrder(String orderId) {
        AtomicReference<Order> found = new AtomicReference<>();
        await().atMost(WAIT).pollInterval(Duration.ofMillis(200)).untilAsserted(() ->
                StepVerifier.create(orderRepository.findById(new OrderId(orderId)))
                        .consumeNextWith(found::set)
                        .expectComplete()
                        .verify(Duration.ofSeconds(5)));
        return found.get();
    }

    /** Manda un marcador detrás (misma clave) y espera a que se procese: todo lo anterior ya está hecho. */
    private void sendMarkerAndAwait(String key) {
        String marker = uniqueId("it-marker");
        send(TOPIC, List.of(record(TOPIC, key, orderJson(marker, yesterday()))));
        awaitOrder(marker);
    }

    // --- tests ---

    @Test
    void a_valid_message_ends_as_an_order_and_a_return_can_be_requested_for_it() {
        String orderId = uniqueId("it-order");
        String deliveredAt = yesterday();

        send(TOPIC, List.of(record(TOPIC, orderId, orderJson(orderId, deliveredAt))));

        Order order = awaitOrder(orderId);
        assertThat(order.withVersion(null)).isEqualTo(new Order(new OrderId(orderId), "customer-010",
                List.of(new OrderLine(new ProductId("sku-shoes-42"), "Zapatillas de running", "FOOTWEAR", 1,
                        Money.euros("59.90"))),
                OrderStatus.DELIVERED, Instant.parse(deliveredAt), PaymentMethod.CARD, null));
        assertThat(order.version()).isZero();

        // De punta a punta: el pedido que ha llegado por Kafka ya se puede devolver por la API
        client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        { "orderId": "%s", "lines": [ { "productId": "sku-shoes-42", "quantity": 1, "reason": "DAMAGED" } ] }
                        """.formatted(orderId))
                .exchange()
                .expectStatus().isCreated()
                .expectBody()
                .jsonPath("$.orderId").isEqualTo(orderId)
                .jsonPath("$.status").isEqualTo("REQUESTED")
                .jsonPath("$.refundAmount.amount").isEqualTo("59.90");
    }

    @Test
    void the_same_message_twice_leaves_the_order_equal_and_with_the_same_version() {
        String orderId = uniqueId("it-order");
        String json = orderJson(orderId, yesterday());

        send(TOPIC, List.of(record(TOPIC, orderId, json)));
        Order first = awaitOrder(orderId);
        send(TOPIC, List.of(record(TOPIC, orderId, json)));
        sendMarkerAndAwait(orderId);

        Order second = awaitOrder(orderId);
        assertThat(second).isEqualTo(first);
        assertThat(second.version()).isZero();
    }

    @Test
    void the_same_message_with_microseconds_twice_keeps_the_same_version_and_milliseconds() {
        String orderId = uniqueId("it-order");
        String seconds = yesterday().replace("Z", "");
        String json = orderJson(orderId, seconds + ".123456789Z");

        send(TOPIC, List.of(record(TOPIC, orderId, json), record(TOPIC, orderId, json)));
        sendMarkerAndAwait(orderId);

        Order order = awaitOrder(orderId);
        assertThat(order.deliveredAt()).isEqualTo(Instant.parse(seconds + ".123Z"));
        assertThat(order.version()).as("el repetido no ha subido la versión (O2)").isZero();
    }

    @Test
    void a_changed_order_is_overwritten_with_a_new_version() {
        String orderId = uniqueId("it-order");
        String json = orderJson(orderId, yesterday());

        send(TOPIC, List.of(record(TOPIC, orderId, json),
                record(TOPIC, orderId, json.replace("customer-010", "customer-011"))));
        sendMarkerAndAwait(orderId);

        Order order = awaitOrder(orderId);
        assertThat(order.customerId()).isEqualTo("customer-011");
        assertThat(order.version()).isEqualTo(1L);
    }

    @Test
    void a_tombstone_does_not_stop_the_consumer_and_the_next_valid_message_is_processed() {
        String key = uniqueId("it-tombstone");
        String orderId = uniqueId("it-order");

        send(TOPIC, List.of(record(TOPIC, key, (byte[]) null), record(TOPIC, key, orderJson(orderId, yesterday()))));

        assertThat(awaitOrder(orderId).id()).isEqualTo(new OrderId(orderId));
    }

    @Test
    void an_invalid_message_goes_to_the_real_dlq_topic_with_its_headers() {
        String key = uniqueId("it-corrupt");
        byte[] corrupt = utf8("{ \"orderId\": ");

        send(TOPIC, List.of(record(TOPIC, key, corrupt)));
        sendMarkerAndAwait(key);

        // Exactamente uno: si otro contexto en caché (un "zombi") escuchara orders.delivered con el
        // mismo grupo o con otro, o se repartiría el mensaje o habría dos en la DLQ
        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, key);
        assertThat(dlq).hasSize(1);
        assertThat(dlq.getFirst().value()).isEqualTo(corrupt);
        assertThat(header(dlq.getFirst(), "x-dlq-reason")).isEqualTo("INVALID_MESSAGE");
    }

    @Test
    void an_order_with_a_lower_case_excluded_category_cannot_be_returned() {
        // R4 de punta a punta: "hygiene" llega en minúsculas por Kafka, se guarda como HYGIENE y la
        // devolución se rechaza (antes de la etapa 4 se habría saltado la regla)
        String orderId = uniqueId("it-order");
        String json = orderJson(orderId, yesterday())
                .replace("sku-shoes-42", "sku-toothbrush")
                .replace("\"FOOTWEAR\"", "\"hygiene\"");

        send(TOPIC, List.of(record(TOPIC, orderId, json)));

        assertThat(awaitOrder(orderId).lines().getFirst().category()).isEqualTo("HYGIENE");
        client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        { "orderId": "%s", "lines": [ { "productId": "sku-toothbrush", "quantity": 1, "reason": "DAMAGED" } ] }
                        """.formatted(orderId))
                .exchange()
                .expectStatus().isEqualTo(422)
                .expectBody()
                .jsonPath("$.rule").isEqualTo("EXCLUDED_CATEGORY");
    }

    @Test
    void an_order_with_a_mixed_case_category_is_stored_in_upper_case_and_can_be_returned() {
        String orderId = uniqueId("it-order");
        String json = orderJson(orderId, yesterday()).replace("\"FOOTWEAR\"", "\"Footwear\"");

        send(TOPIC, List.of(record(TOPIC, orderId, json)));

        assertThat(awaitOrder(orderId).lines().getFirst().category()).isEqualTo("FOOTWEAR");
        client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("""
                        { "orderId": "%s", "lines": [ { "productId": "sku-shoes-42", "quantity": 1, "reason": "DAMAGED" } ] }
                        """.formatted(orderId))
                .exchange()
                .expectStatus().isCreated();
    }
}
