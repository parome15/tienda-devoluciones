package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.port.OrderRepositoryPort;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord;
import io.confluent.kafka.schemaregistry.avro.AvroSchema;
import io.confluent.kafka.schemaregistry.client.CachedSchemaRegistryClient;
import io.confluent.kafka.schemaregistry.client.SchemaRegistryClient;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.apache.avro.JsonProperties;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.test.StepVerifier;

/**
 * Spec etapa 5 §2 y §7: los eventos de {@code returns.events} van en Avro con el formato de
 * Confluent y el esquema queda en el registro real (Testcontainers), en el <i>subject</i>
 * {@code returns.events-value} con compatibilidad {@code BACKWARD}. También la evolución del
 * esquema, preguntando al registro si un cambio es compatible (sin registrarlo).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient(timeout = "20s")
@Testcontainers(disabledWithoutDocker = false)
class AvroReturnEventsIT extends KafkaContainerSupport {

    private static final ProductId SHOES = new ProductId("sku-shoes-42");
    private static final Duration WAIT = Duration.ofSeconds(15);

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    static SchemaRegistryClient registry;

    @BeforeAll
    static void registryClient() {
        registry = new CachedSchemaRegistryClient(schemaRegistryUrl(), 10);
    }

    @AfterAll
    static void closeRegistryClient() throws Exception {
        registry.close();
    }

    @Autowired
    WebTestClient client;
    @Autowired
    OrderRepositoryPort orderRepository;

    // --- preparación ---

    private String givenDeliveredOrderPaidWith(PaymentMethod method) {
        String orderId = "it-avro-order-" + UUID.randomUUID();
        Order order = new Order(new OrderId(orderId), "customer-it",
                List.of(new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90"))),
                OrderStatus.DELIVERED, Instant.now().minus(Duration.ofDays(2)), method, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        return orderId;
    }

    private String requestReturn(String orderId) {
        String json = "{ \"orderId\": \"%s\", \"lines\": [ { \"productId\": \"%s\", \"quantity\": 1, \"reason\": \"DAMAGED\" } ] }"
                .formatted(orderId, SHOES);
        return client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange()
                .expectStatus().isCreated()
                .expectBody().returnResult().getResponseHeaders().getLocation().getPath()
                .substring("/returns/".length());
    }

    /** Hace que la aplicación publique (y registre el esquema, si aún no lo estaba). */
    private String givenPublishedEvent() {
        String returnId = requestReturn(givenDeliveredOrderPaidWith(PaymentMethod.CARD));
        assertThat(returnEventsWithKey(returnId, 1, WAIT)).hasSize(1);
        return returnId;
    }

    /** Los mensajes crudos (bytes) de {@code returns.events} con esa clave. */
    private static List<ConsumerRecord<String, byte[]>> rawReturnEventsWithKey(String key, int atLeast) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "it-raw-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(properties)) {
            consumer.subscribe(List.of(RETURN_EVENTS_TOPIC));
            long deadline = System.nanoTime() + WAIT.toNanos();
            while (System.nanoTime() < deadline && found.size() < atLeast) {
                for (ConsumerRecord<String, byte[]> consumerRecord : consumer.poll(Duration.ofMillis(200))) {
                    if (key.equals(consumerRecord.key())) {
                        found.add(consumerRecord);
                    }
                }
            }
        }
        return found;
    }

    // --- los eventos en Avro ---

    /** §7: solicitar, aprobar y reembolsar publican tres eventos Avro, en orden, con la clave y los campos correctos. */
    @Test
    void request_approve_and_refund_publish_three_avro_events_in_order() {
        String orderId = givenDeliveredOrderPaidWith(PaymentMethod.WALLET);
        String returnId = requestReturn(orderId);
        client.post().uri("/returns/{id}/approve", returnId).exchange().expectStatus().isOk();
        client.post().uri("/returns/{id}/refund", returnId).exchange().expectStatus().isOk();

        List<ConsumerRecord<String, GenericRecord>> records = returnEventsWithKey(returnId, 3, WAIT);

        assertThat(records).hasSize(3);
        assertThat(records).extracting(ConsumerRecord::key).containsOnly(returnId);
        assertThat(records).extracting(ConsumerRecord::partition).containsOnly(records.getFirst().partition());
        assertThat(records).extracting(kafkaRecord -> kafkaRecord.value().get("eventType").toString())
                .containsExactly("ReturnRequested", "ReturnApproved", "ReturnRefunded");
        assertThat(records).extracting(kafkaRecord -> kafkaRecord.value().getSchema().getFullName())
                .containsOnly("com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord");

        Map<String, Object> requested = fields(records.get(0).value());
        assertThat(requested).containsOnlyKeys("eventType", "returnId", "orderId", "refundAmount", "currency", "occurredAt");
        assertThat(requested).containsEntry("returnId", returnId).containsEntry("orderId", orderId)
                .containsEntry("refundAmount", "59.90").containsEntry("currency", "EUR");

        Map<String, Object> approved = fields(records.get(1).value());
        assertThat(approved).containsOnlyKeys("eventType", "returnId", "orderId", "refundAmount", "currency", "occurredAt");
        assertThat(approved).containsEntry("refundAmount", "59.90");

        Map<String, Object> refunded = fields(records.get(2).value());
        assertThat(refunded).containsOnlyKeys("eventType", "returnId", "orderId", "refundAmount", "currency",
                "paymentMethod", "refundReference", "occurredAt");
        assertThat(refunded).containsEntry("returnId", returnId).containsEntry("orderId", orderId)
                .containsEntry("refundAmount", "59.90").containsEntry("currency", "EUR")
                .containsEntry("paymentMethod", "WALLET").containsEntry("refundReference", "WALLET-" + returnId);
        for (ConsumerRecord<String, GenericRecord> kafkaRecord : records) {
            assertThat(Instant.parse(kafkaRecord.value().get("occurredAt").toString())).isNotNull();
        }
    }

    /**
     * §2.1: el valor tiene el formato de Confluent: byte mágico {@code 0}, el id del esquema (4
     * bytes) y los datos. El id es el del esquema de {@code ReturnEventRecord} en el subject. Ya no
     * es JSON. La clave sigue siendo el id de la devolución en UTF-8.
     */
    @Test
    void the_value_has_the_confluent_wire_format_with_the_registered_schema_id() throws Exception {
        String returnId = givenPublishedEvent();

        ConsumerRecord<String, byte[]> raw = rawReturnEventsWithKey(returnId, 1).getFirst();
        ByteBuffer value = ByteBuffer.wrap(raw.value());

        assertThat(value.get()).as("byte mágico").isZero();
        int schemaId = value.getInt();
        assertThat(schemaId).isEqualTo(registry.getId(RETURN_EVENTS_SUBJECT, new AvroSchema(ReturnEventRecord.getClassSchema())));
        assertThat(raw.value()[0]).as("no es JSON").isNotEqualTo((byte) '{');
        assertThat(new String(raw.value(), StandardCharsets.UTF_8)).doesNotContain("\"eventType\"");
    }

    /** §2.3: la aplicación registra el esquema en returns.events-value y la compatibilidad es BACKWARD. */
    @Test
    void the_schema_is_registered_in_the_subject_with_backward_compatibility() throws Exception {
        givenPublishedEvent();

        assertThat(registry.getAllSubjects()).contains(RETURN_EVENTS_SUBJECT);
        Schema latest = new Schema.Parser().parse(registry.getLatestSchemaMetadata(RETURN_EVENTS_SUBJECT).getSchema());
        assertThat(latest).isEqualTo(ReturnEventRecord.getClassSchema());
        StepVerifier.create(WebClient.create(schemaRegistryUrl()).get()
                        .uri("/config/{subject}?defaultToGlobal=true", RETURN_EVENTS_SUBJECT)
                        .retrieve().bodyToMono(Map.class))
                .assertNext(config -> assertThat(config).containsEntry("compatibilityLevel", "BACKWARD"))
                .expectComplete()
                .verify(WAIT);
    }

    // --- evolución de esquemas (contra el registro real, sin registrar nada) ---

    private static Schema currentSchema() {
        return ReturnEventRecord.getClassSchema();
    }

    /** Una copia del esquema actual con los campos cambiados por {@code change}. */
    private static Schema evolved(UnaryOperator<List<Schema.Field>> change) {
        Schema current = currentSchema();
        List<Schema.Field> fields = new ArrayList<>();
        for (Schema.Field field : current.getFields()) {
            fields.add(new Schema.Field(field, field.schema()));
        }
        return Schema.createRecord(current.getName(), current.getDoc(), current.getNamespace(), false, change.apply(fields));
    }

    private static Schema withoutField(String name) {
        return evolved(fields -> {
            fields.removeIf(field -> field.name().equals(name));
            return fields;
        });
    }

    private static boolean compatibleWith(String subject, Schema candidate) throws Exception {
        return registry.testCompatibility(subject, new AvroSchema(candidate));
    }

    @Test
    void adding_an_optional_field_with_default_is_compatible() throws Exception {
        givenPublishedEvent();
        Schema candidate = evolved(fields -> {
            fields.add(new Schema.Field("customerSegment",
                    Schema.createUnion(Schema.create(Schema.Type.NULL), Schema.create(Schema.Type.STRING)),
                    "Campo nuevo opcional", JsonProperties.NULL_VALUE));
            return fields;
        });

        assertThat(compatibleWith(RETURN_EVENTS_SUBJECT, candidate)).isTrue();
    }

    /** El cambio que rompe BACKWARD de verdad: un campo nuevo obligatorio, sin valor por defecto. */
    @Test
    void adding_a_required_field_without_default_is_not_compatible() throws Exception {
        givenPublishedEvent();
        Schema candidate = evolved(fields -> {
            fields.add(new Schema.Field("customerId", Schema.create(Schema.Type.STRING), "Obligatorio, sin default"));
            return fields;
        });

        assertThat(compatibleWith(RETURN_EVENTS_SUBJECT, candidate)).isFalse();
    }

    @Test
    void changing_order_id_to_int_is_not_compatible() throws Exception {
        givenPublishedEvent();
        Schema candidate = evolved(fields -> fields.stream()
                .map(field -> field.name().equals("orderId")
                        ? new Schema.Field("orderId", Schema.create(Schema.Type.INT), field.doc())
                        : field)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new)));

        assertThat(compatibleWith(RETURN_EVENTS_SUBJECT, candidate)).isFalse();
    }

    @Test
    void removing_an_event_type_symbol_is_not_compatible() throws Exception {
        givenPublishedEvent();
        Schema candidate = evolved(fields -> fields.stream()
                .map(field -> field.name().equals("eventType")
                        ? new Schema.Field("eventType", Schema.createEnum("ReturnEventType", null, currentSchema().getNamespace(),
                                List.of("ReturnRequested", "ReturnApproved", "ReturnRejected")), field.doc())
                        : field)
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new)));

        assertThat(compatibleWith(RETURN_EVENTS_SUBJECT, candidate)).isFalse();
    }

    /**
     * Quitar {@code returnId} <b>sí</b> es compatible con {@code BACKWARD}: el consumidor con el
     * esquema nuevo lee los mensajes viejos ignorando ese campo. (La spec §7 esperaba lo contrario;
     * ver el test siguiente: lo que rompe quitarlo son los consumidores <i>viejos</i>, y eso lo
     * comprueba {@code FORWARD}).
     */
    @Test
    void removing_return_id_is_compatible_with_backward() throws Exception {
        givenPublishedEvent();

        assertThat(compatibleWith(RETURN_EVENTS_SUBJECT, withoutField("returnId"))).isTrue();
    }

    /**
     * Con {@code FORWARD} (o {@code FULL}) quitar un campo obligatorio no es compatible: un
     * consumidor con el esquema viejo no encontraría {@code returnId} en los mensajes nuevos. Se
     * prueba en un subject propio del test, para no tocar la configuración de returns.events-value.
     */
    @Test
    void removing_return_id_is_not_compatible_with_forward() throws Exception {
        String subject = "it-evolution-" + UUID.randomUUID() + "-value";
        registry.updateCompatibility(subject, "FORWARD");
        registry.register(subject, new AvroSchema(currentSchema()));

        assertThat(compatibleWith(subject, withoutField("returnId"))).isFalse();
        assertThat(compatibleWith(subject, withoutField("rejectionReason")))
                .as("un campo opcional con default sí se puede quitar").isTrue();
    }
}
