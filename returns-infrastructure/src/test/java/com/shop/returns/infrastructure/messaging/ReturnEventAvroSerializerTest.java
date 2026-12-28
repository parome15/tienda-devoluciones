package com.shop.returns.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.event.ReturnApproved;
import com.shop.returns.domain.event.ReturnEvent;
import com.shop.returns.domain.event.ReturnRefunded;
import com.shop.returns.domain.event.ReturnRejected;
import com.shop.returns.domain.event.ReturnRequested;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord;
import io.confluent.kafka.schemaregistry.client.MockSchemaRegistryClient;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Spec etapa 5 §2.3: el {@link KafkaAvroSerializer} de Confluent, el que usa el binder como
 * {@code value.serializer}, tiene que poder escribir el record de cada evento. Con un registro de
 * mentira en memoria ({@link MockSchemaRegistryClient}), sin Docker.
 *
 * <p>Es el mismo camino que en producción: el serializador registra el esquema en
 * {@code returns.events-value}, escribe el byte mágico y el id, y después los datos.
 */
class ReturnEventAvroSerializerTest {

    private static final String TOPIC = "returns.events";
    private static final ReturnId RETURN_ID = ReturnId.of("3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final OrderId ORDER_ID = new OrderId("order-1001");
    private static final Instant AT = Instant.parse("2026-12-27T10:15:30Z");
    private static final Money AMOUNT = Money.euros("59.90");

    private MockSchemaRegistryClient registry;
    private KafkaAvroSerializer serializer;
    private KafkaAvroDeserializer deserializer;

    @BeforeEach
    void createSerializer() {
        registry = new MockSchemaRegistryClient();
        Map<String, Object> config = Map.of("schema.registry.url", "mock://returns-test", "auto.register.schemas", true);
        serializer = new KafkaAvroSerializer(registry);
        serializer.configure(config, false);
        deserializer = new KafkaAvroDeserializer(registry);
        deserializer.configure(Map.of("schema.registry.url", "mock://returns-test"), false);
    }

    @AfterEach
    void close() {
        serializer.close();
        deserializer.close();
    }

    private static List<ReturnEvent> everyEvent() {
        return List.of(
                new ReturnRequested(RETURN_ID, ORDER_ID, AMOUNT, AT),
                new ReturnApproved(RETURN_ID, ORDER_ID, AMOUNT, AT),
                new ReturnRejected(RETURN_ID, ORDER_ID, "Producto usado", AT),
                new ReturnRefunded(RETURN_ID, ORDER_ID, AMOUNT, PaymentMethod.CARD, "rf_abc", AT));
    }

    @Test
    void the_confluent_serializer_writes_every_event_in_the_confluent_format() throws Exception {
        for (ReturnEvent event : everyEvent()) {
            byte[] bytes = serializer.serialize(TOPIC, ReturnEventAvroMapper.toRecord(event));

            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            assertThat(buffer.get()).as("byte mágico").isZero();
            assertThat(buffer.getInt()).as("id del esquema registrado")
                    .isEqualTo(registry.getLatestSchemaMetadata(TOPIC + "-value").getId());
        }
    }

    @Test
    void what_the_serializer_writes_is_read_back_with_the_same_fields() {
        for (ReturnEvent event : everyEvent()) {
            ReturnEventRecord original = ReturnEventAvroMapper.toRecord(event);

            Object read = deserializer.deserialize(TOPIC, serializer.serialize(TOPIC, original));

            assertThat(read).isInstanceOf(GenericRecord.class);
            GenericRecord generic = (GenericRecord) read;
            assertThat(generic.get("eventType").toString()).isEqualTo(original.getEventType().name());
            assertThat(generic.get("returnId").toString()).isEqualTo(original.getReturnId());
            assertThat(String.valueOf(generic.get("rejectionReason"))).isEqualTo(String.valueOf(original.getRejectionReason()));
        }
    }

    @Test
    void the_serializer_registers_the_schema_in_the_value_subject() throws Exception {
        serializer.serialize(TOPIC, ReturnEventAvroMapper.toRecord(everyEvent().getFirst()));

        assertThat(registry.getAllSubjects()).containsExactly("returns.events-value");
    }
}
