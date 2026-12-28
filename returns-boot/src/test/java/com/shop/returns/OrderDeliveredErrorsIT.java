package com.shop.returns;

import static com.shop.returns.OrderDeliveredKafka.WAIT;
import static com.shop.returns.OrderDeliveredKafka.header;
import static com.shop.returns.OrderDeliveredKafka.orderJson;
import static com.shop.returns.OrderDeliveredKafka.record;
import static com.shop.returns.OrderDeliveredKafka.recordsWithKey;
import static com.shop.returns.OrderDeliveredKafka.send;
import static com.shop.returns.OrderDeliveredKafka.uniqueId;
import static com.shop.returns.OrderDeliveredKafka.utf8;
import static com.shop.returns.OrderDeliveredKafka.yesterday;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.port.OrderRepositoryPort;
import com.shop.returns.infrastructure.persistence.OrderRepositoryAdapter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Spec etapa 4 §4.1 y §7 (integración): mensajes inválidos, fallos temporales, DLQ y que el
 * consumidor sigue vivo, con Kafka y MongoDB reales.
 *
 * <p>Esta clase usa <b>sus propios topics</b> de entrada y DLQ (el resto de la configuración es la
 * de {@code application.yml}, con los reintentos reales: 3 intentos, 500 ms y el doble). Así solo
 * este contexto los consume y se puede contar <b>exactamente</b> cuántos mensajes llegan a la DLQ.
 *
 * <p>El {@code OrderRepositoryPort} es un envoltorio del adapter real ({@link FlakyOrderRepository})
 * que falla a propósito según el prefijo del id del pedido.
 */
@SpringBootTest(properties = {
        "spring.cloud.stream.bindings.orderDelivered-in-0.destination=" + OrderDeliveredErrorsIT.TOPIC,
        "spring.cloud.stream.bindings.orderDelivered-in-0.group=it-order-delivered-errors",
        "spring.cloud.stream.bindings.orderDeliveredDlq.destination=" + OrderDeliveredErrorsIT.DLQ,
        KafkaContainerSupport.ORDER_CONSUMER_ENABLED + "=true"})
@Testcontainers(disabledWithoutDocker = false)
@Import(OrderDeliveredErrorsIT.FlakyRepositoryConfiguration.class)
class OrderDeliveredErrorsIT extends KafkaContainerSupport {

    static final String TOPIC = "it.errors.orders.delivered";
    static final String DLQ = "it.errors.orders.delivered.dlq";

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    OrderRepositoryPort orderRepository;
    @Autowired
    FlakyOrderRepository flaky;

    @TestConfiguration(proxyBeanMethods = false)
    static class FlakyRepositoryConfiguration {

        @Bean
        @Primary
        FlakyOrderRepository flakyOrderRepository(OrderRepositoryAdapter delegate) {
            return new FlakyOrderRepository(delegate);
        }
    }

    /**
     * Envoltorio del adapter de MongoDB que falla según el id del pedido:
     * <ul>
     *   <li>{@code flaky-...}: el primer {@code save} falla (MongoDB caído un momento).</li>
     *   <li>{@code down-...}: todos los {@code save} fallan.</li>
     *   <li>{@code race-...}: el primer {@code save} encuentra que "otro" acaba de crear el mismo
     *       pedido: se guarda una vez por el adapter real y se vuelve a insertar, y MongoDB
     *       contesta con su {@link DuplicateKeyException} de verdad.</li>
     * </ul>
     */
    static final class FlakyOrderRepository implements OrderRepositoryPort {

        private final OrderRepositoryAdapter delegate;
        final Map<String, AtomicInteger> saves = new ConcurrentHashMap<>();
        final List<Throwable> errors = new CopyOnWriteArrayList<>();

        FlakyOrderRepository(OrderRepositoryAdapter delegate) {
            this.delegate = delegate;
        }

        int savesOf(String orderId) {
            AtomicInteger count = saves.get(orderId);
            return count == null ? 0 : count.get();
        }

        @Override
        public Mono<Order> findById(OrderId id) {
            return delegate.findById(id);
        }

        @Override
        public Mono<Order> save(Order order) {
            return Mono.defer(() -> {
                String id = order.id().value();
                int attempt = saves.computeIfAbsent(id, ignored -> new AtomicInteger()).incrementAndGet();
                if (id.startsWith("flaky-") && attempt == 1) {
                    return Mono.<Order>error(new DataAccessResourceFailureException("MongoDB caído un momento"));
                }
                if (id.startsWith("down-")) {
                    return Mono.<Order>error(new DataAccessResourceFailureException("MongoDB caído del todo"));
                }
                if (id.startsWith("race-") && attempt == 1) {
                    return delegate.save(order).then(delegate.save(order));
                }
                return delegate.save(order);
            }).doOnError(errors::add);
        }
    }

    @BeforeAll
    static void createDlqTopic() {
        // Solo crea el topic de la DLQ (el broker lo crea al primer envío), mandándole directamente
        // un mensaje "warm-up": así el lector de la DLQ tiene topic aunque el consumidor aún no
        // haya mandado nada. El topic de entrada lo crea el binder al arrancar el consumidor.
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

    private void assertNoOrder(String orderId) {
        StepVerifier.create(orderRepository.findById(new OrderId(orderId))).expectComplete().verify(Duration.ofSeconds(5));
    }

    private static String valid(String orderId) {
        return orderJson(orderId, yesterday());
    }

    /**
     * Manda los mensajes y, detrás, un marcador válido con la misma clave; espera a que el
     * marcador esté en MongoDB. Como se procesan uno detrás de otro, todo lo anterior (reintentos y
     * envíos a la DLQ incluidos) ya ha terminado.
     */
    private void sendThenMarker(String key, List<ProducerRecord<byte[], byte[]>> records) {
        String marker = uniqueId("marker");
        List<ProducerRecord<byte[], byte[]>> all = new ArrayList<>(records);
        all.add(record(TOPIC, key, valid(marker)));
        send(TOPIC, all);
        awaitOrder(marker);
    }

    // --- mensajes inválidos ---

    @Test
    void corrupt_json_goes_to_the_dlq_once_without_retries_with_the_same_bytes_key_and_headers() {
        String key = uniqueId("corrupt");
        // Ni siquiera es UTF-8 válido: la DLQ tiene que llevar los mismos bytes, no un texto "arreglado"
        byte[] corrupt = {'{', '"', 'o', '"', ':', (byte) 0xFF, (byte) 0xFE, 0x00, (byte) 0xC3};

        sendThenMarker(key, List.of(record(TOPIC, key, corrupt)));

        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, key);
        assertThat(dlq).as("un solo mensaje en la DLQ").hasSize(1);
        ConsumerRecord<byte[], byte[]> sent = dlq.getFirst();
        assertThat(sent.value()).isEqualTo(corrupt);
        assertThat(sent.key()).isEqualTo(key.getBytes(StandardCharsets.UTF_8));
        assertThat(header(sent, "x-dlq-reason")).isEqualTo("INVALID_MESSAGE");
        assertThat(header(sent, "x-dlq-exception")).startsWith("tools.jackson.");
        assertThat(header(sent, "x-dlq-message")).isNotBlank().hasSizeLessThanOrEqualTo(500);
    }

    @Test
    void an_order_without_lines_goes_to_the_dlq_without_touching_the_repository() {
        String orderId = uniqueId("nolines");
        String body = valid(orderId).replaceAll("(?s)\\[.*]", "[]");

        sendThenMarker(orderId, List.of(record(TOPIC, orderId, body)));

        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, orderId);
        assertThat(dlq).hasSize(1);
        assertThat(dlq.getFirst().value()).isEqualTo(utf8(body));
        assertThat(header(dlq.getFirst(), "x-dlq-reason")).isEqualTo("INVALID_MESSAGE");
        assertThat(header(dlq.getFirst(), "x-dlq-exception")).isEqualTo(IllegalArgumentException.class.getName());
        assertThat(header(dlq.getFirst(), "x-dlq-message")).contains("no tiene líneas");
        assertThat(flaky.savesOf(orderId)).isZero();
        assertNoOrder(orderId);
    }

    @Test
    void a_very_long_error_message_is_truncated_to_500_characters_in_the_dlq() {
        String key = uniqueId("long");
        // El id del pedido va en el mensaje de error del dominio ("El pedido <id> no tiene líneas")
        String body = valid("x".repeat(5_000)).replaceAll("(?s)\\[.*]", "[]");

        sendThenMarker(key, List.of(record(TOPIC, key, body)));

        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, key);
        assertThat(dlq).hasSize(1);
        assertThat(header(dlq.getFirst(), "x-dlq-message")).hasSize(500).startsWith("El pedido xxx");
    }

    @Test
    void a_message_without_key_goes_to_the_dlq_without_key() {
        String marker = uniqueId("marker-nokey");
        String invalidBody = "{ \"orderId\": \"" + uniqueId("nokey") + "\" }";

        // Sin clave no se puede asegurar la partición; con un solo partition (el que crea el binder) sí
        send(TOPIC, List.of(new ProducerRecord<>(TOPIC, null, utf8(invalidBody)),
                new ProducerRecord<>(TOPIC, null, utf8(valid(marker)))));
        awaitOrder(marker);

        List<ConsumerRecord<byte[], byte[]>> all = new ArrayList<>();
        await().atMost(WAIT).untilAsserted(() -> {
            all.clear();
            all.addAll(recordsWithKey(DLQ, ""));
            assertThat(all).anySatisfy(r -> assertThat(r.value()).isEqualTo(utf8(invalidBody)));
        });
        assertThat(all).filteredOn(r -> java.util.Arrays.equals(r.value(), utf8(invalidBody)))
                .singleElement().satisfies(r -> assertThat(r.key()).isNull());
    }

    @Test
    void a_tombstone_goes_to_the_dlq_once_as_a_tombstone_and_the_next_valid_message_is_processed() {
        String key = uniqueId("tombstone");

        // sendThenMarker: detrás va un pedido válido con la misma clave, y se espera a que esté en MongoDB
        sendThenMarker(key, List.of(record(TOPIC, key, (byte[]) null)));

        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, key);
        assertThat(dlq).as("un solo mensaje en la DLQ").hasSize(1);
        ConsumerRecord<byte[], byte[]> sent = dlq.getFirst();
        assertThat(sent.value()).as("sale como tombstone (valor null)").isNull();
        assertThat(sent.key()).isEqualTo(key.getBytes(StandardCharsets.UTF_8));
        assertThat(header(sent, "x-dlq-reason")).isEqualTo("INVALID_MESSAGE");
        assertThat(header(sent, "x-dlq-exception")).isEqualTo(IllegalArgumentException.class.getName());
        assertThat(header(sent, "x-dlq-message")).contains("tombstone");
    }

    // --- Jackson con la configuración de Spring Boot 4 (el JsonMapper de verdad del contexto) ---

    @Test
    void with_the_spring_json_mapper_garbage_after_the_json_makes_the_message_invalid() {
        String orderId = uniqueId("trailing");
        String body = valid(orderId) + " {\"orderId\": \"otro\"}";

        sendThenMarker(orderId, List.of(record(TOPIC, orderId, body)));

        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, orderId);
        assertThat(dlq).hasSize(1);
        assertThat(header(dlq.getFirst(), "x-dlq-reason")).isEqualTo("INVALID_MESSAGE");
        assertThat(header(dlq.getFirst(), "x-dlq-exception")).startsWith("tools.jackson.");
        assertNoOrder(orderId);
    }

    @Test
    void known_limit_with_the_spring_json_mapper_a_decimal_quantity_is_stored_truncated() {
        String orderId = uniqueId("decimal-quantity");

        sendThenMarker(orderId, List.of(record(TOPIC, orderId,
                valid(orderId).replace("\"quantity\": 1", "\"quantity\": 1.5"))));

        assertThat(awaitOrder(orderId).lines().getFirst().quantity()).isEqualTo(1);
        assertThat(recordsWithKey(DLQ, orderId)).isEmpty();
    }

    @Test
    void a_huge_amount_in_scientific_notation_is_accepted_and_stored() {
        // Sin límites extra (§2). 1E+400 cabe exacto en Decimal128 (un dígito y un exponente).
        String orderId = uniqueId("huge");

        sendThenMarker(orderId, List.of(record(TOPIC, orderId, valid(orderId).replace("\"59.90\"", "\"1e400\""))));

        assertThat(awaitOrder(orderId).lines().getFirst().unitPrice().amount())
                .isEqualByComparingTo(new java.math.BigDecimal("1e400"));
        assertThat(recordsWithKey(DLQ, orderId)).isEmpty();
    }

    /**
     * Fija un <b>límite conocido de §8</b>: un importe con más de 34 cifras significativas pasa el
     * mapper (sin límites extra), pero MongoDB lo guarda como {@code Decimal128} (34 cifras como
     * mucho) y el {@code save} falla. El consumidor lo trata como temporal: 3 intentos y a la DLQ con
     * {@code RETRIES_EXHAUSTED}. Si algún día se valida en el mapper, este test tiene que cambiar.
     */
    @Test
    void known_limit_an_amount_with_more_than_34_digits_is_retried_3_times_and_ends_in_the_dlq() {
        String orderId = uniqueId("digits39");
        String body = valid(orderId).replace("\"59.90\"", "\"123456789012345678901234567890123456789\"");

        // sendThenMarker: detrás va un pedido válido con la misma clave, y se espera a que esté en MongoDB
        sendThenMarker(orderId, List.of(record(TOPIC, orderId, body)));

        assertThat(flaky.savesOf(orderId)).isEqualTo(3);
        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, orderId);
        assertThat(dlq).as("un solo mensaje en la DLQ").hasSize(1);
        assertThat(dlq.getFirst().value()).isEqualTo(utf8(body));
        assertThat(header(dlq.getFirst(), "x-dlq-reason")).isEqualTo("RETRIES_EXHAUSTED");
        assertThat(header(dlq.getFirst(), "x-dlq-exception"))
                .isEqualTo("org.springframework.core.convert.ConversionFailedException");
        assertNoOrder(orderId);
    }

    // --- fallos temporales ---

    @Test
    void a_temporary_error_is_retried_and_the_order_ends_saved() {
        String orderId = uniqueId("flaky");

        send(TOPIC, List.of(record(TOPIC, orderId, valid(orderId))));

        Order order = awaitOrder(orderId);
        assertThat(order.version()).isZero();
        assertThat(flaky.savesOf(orderId)).isEqualTo(2);
        sendThenMarker(orderId, List.of());
        assertThat(recordsWithKey(DLQ, orderId)).isEmpty();
    }

    @Test
    void a_concurrent_creation_with_a_real_duplicate_key_is_retried_and_ends_as_a_repeated_order() {
        String orderId = uniqueId("race");

        sendThenMarker(orderId, List.of(record(TOPIC, orderId, valid(orderId))));

        assertThat(flaky.errors).anySatisfy(error -> assertThat(error).isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining(orderId));
        Order order = awaitOrder(orderId);
        assertThat(order.version()).as("al reintentar ya existe igual: O2, no se guarda otra vez").isZero();
        assertThat(flaky.savesOf(orderId)).isEqualTo(1);
        assertThat(recordsWithKey(DLQ, orderId)).isEmpty();
    }

    @Test
    void a_temporary_error_that_does_not_go_away_uses_3_attempts_goes_to_the_dlq_and_the_consumer_goes_on() {
        String orderId = uniqueId("down");
        String body = valid(orderId);

        sendThenMarker(orderId, List.of(record(TOPIC, orderId, body)));

        assertThat(flaky.savesOf(orderId)).isEqualTo(3);
        List<ConsumerRecord<byte[], byte[]>> dlq = recordsWithKey(DLQ, orderId);
        assertThat(dlq).hasSize(1);
        ConsumerRecord<byte[], byte[]> sent = dlq.getFirst();
        assertThat(sent.value()).isEqualTo(utf8(body));
        assertThat(sent.key()).isEqualTo(orderId.getBytes(StandardCharsets.UTF_8));
        assertThat(header(sent, "x-dlq-reason")).isEqualTo("RETRIES_EXHAUSTED");
        assertThat(header(sent, "x-dlq-exception")).isEqualTo(DataAccessResourceFailureException.class.getName());
        assertThat(header(sent, "x-dlq-message")).isEqualTo("MongoDB caído del todo");
        assertNoOrder(orderId);
    }

    // --- el consumidor sigue vivo ---

    @Test
    void after_several_errors_in_a_row_the_consumer_is_still_alive() {
        String key = uniqueId("burst");
        String down = uniqueId("down");

        sendThenMarker(key, List.of(
                record(TOPIC, key, "{"),
                record(TOPIC, key, "null"),
                record(TOPIC, key, (byte[]) null),
                record(TOPIC, key, valid(down)),
                record(TOPIC, key, "[]"),
                record(TOPIC, key, valid(uniqueId("x")).replace("\"quantity\": 1", "\"quantity\": 0")),
                record(TOPIC, key, "{ \"orderId\": ")));

        // El marcador se ha procesado (sendThenMarker lo espera) y uno nuevo, después, también
        String later = uniqueId("later");
        send(TOPIC, List.of(record(TOPIC, uniqueId("other-key"), valid(later))));
        assertThat(awaitOrder(later).id()).isEqualTo(new OrderId(later));
        assertThat(recordsWithKey(DLQ, key)).extracting(r -> header(r, "x-dlq-reason"))
                .contains("INVALID_MESSAGE", "RETRIES_EXHAUSTED");
    }
}
