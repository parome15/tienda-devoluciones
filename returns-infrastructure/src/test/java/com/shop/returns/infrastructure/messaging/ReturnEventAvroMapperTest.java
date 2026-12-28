package com.shop.returns.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.domain.event.ReturnApproved;
import com.shop.returns.domain.event.ReturnRefunded;
import com.shop.returns.domain.event.ReturnRejected;
import com.shop.returns.domain.event.ReturnRequested;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.avro.Schema;
import org.apache.avro.io.BinaryDecoder;
import org.apache.avro.io.BinaryEncoder;
import org.apache.avro.io.DecoderFactory;
import org.apache.avro.io.EncoderFactory;
import org.apache.avro.generic.GenericDatumReader;
import org.apache.avro.generic.GenericRecord;
import org.apache.avro.specific.SpecificDatumWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Spec etapa 5 §2.2 y §2.3: {@link ReturnEventAvroMapper} convierte cada evento de dominio en el
 * record Avro de {@code returns.events}, con los mismos campos que el JSON de las etapas 3 y 4 y
 * los opcionales a {@code null} donde no aplican.
 */
class ReturnEventAvroMapperTest {

    private static final ReturnId RETURN_ID = ReturnId.of("3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final OrderId ORDER_ID = new OrderId("order-1001");
    private static final Instant AT = Instant.parse("2026-12-27T10:15:30Z");
    private static final Money AMOUNT = Money.euros("59.90");

    /** Los campos del record que no son {@code null}, con el enum como texto. */
    private static Map<String, Object> nonNullFields(ReturnEventRecord eventRecord) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Schema.Field field : eventRecord.getSchema().getFields()) {
            Object value = eventRecord.get(field.pos());
            if (value != null) {
                fields.put(field.name(), value.toString());
            }
        }
        return fields;
    }

    // --- los cuatro eventos ---

    @Test
    void return_requested_has_only_the_amount() {
        ReturnEventRecord eventRecord =
                ReturnEventAvroMapper.toRecord(new ReturnRequested(RETURN_ID, ORDER_ID, AMOUNT, AT));

        assertThat(eventRecord.getEventType()).isEqualTo(ReturnEventType.ReturnRequested);
        assertThat(nonNullFields(eventRecord)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnRequested",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "refundAmount", "59.90",
                "currency", "EUR",
                "occurredAt", "2026-12-27T10:15:30Z"));
        assertThat(eventRecord.getPaymentMethod()).isNull();
        assertThat(eventRecord.getRefundReference()).isNull();
        assertThat(eventRecord.getRejectionReason()).isNull();
    }

    @Test
    void return_approved_has_only_the_amount() {
        ReturnEventRecord eventRecord =
                ReturnEventAvroMapper.toRecord(new ReturnApproved(RETURN_ID, ORDER_ID, AMOUNT, AT));

        assertThat(eventRecord.getEventType()).isEqualTo(ReturnEventType.ReturnApproved);
        assertThat(nonNullFields(eventRecord)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnApproved",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "refundAmount", "59.90",
                "currency", "EUR",
                "occurredAt", "2026-12-27T10:15:30Z"));
    }

    @Test
    void return_rejected_has_the_reason_and_no_refund_fields() {
        ReturnEventRecord eventRecord =
                ReturnEventAvroMapper.toRecord(new ReturnRejected(RETURN_ID, ORDER_ID, "Producto usado", AT));

        assertThat(eventRecord.getEventType()).isEqualTo(ReturnEventType.ReturnRejected);
        assertThat(nonNullFields(eventRecord)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnRejected",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "rejectionReason", "Producto usado",
                "occurredAt", "2026-12-27T10:15:30Z"));
        assertThat(eventRecord.getRefundAmount()).isNull();
        assertThat(eventRecord.getCurrency()).isNull();
    }

    @Test
    void return_refunded_has_the_amount_the_method_and_the_reference() {
        ReturnEventRecord eventRecord = ReturnEventAvroMapper.toRecord(
                new ReturnRefunded(RETURN_ID, ORDER_ID, AMOUNT, PaymentMethod.CARD, "rf_abc", AT));

        assertThat(eventRecord.getEventType()).isEqualTo(ReturnEventType.ReturnRefunded);
        assertThat(nonNullFields(eventRecord)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnRefunded",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "refundAmount", "59.90",
                "currency", "EUR",
                "paymentMethod", "CARD",
                "refundReference", "rf_abc",
                "occurredAt", "2026-12-27T10:15:30Z"));
        assertThat(eventRecord.getRejectionReason()).isNull();
    }

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void payment_method_is_the_name_of_the_enum(PaymentMethod method) {
        ReturnEventRecord eventRecord = ReturnEventAvroMapper.toRecord(
                new ReturnRefunded(RETURN_ID, ORDER_ID, AMOUNT, method, "ref", AT));

        assertThat(eventRecord.getPaymentMethod()).isEqualTo(method.name());
    }

    // --- formato del importe y de la fecha (como en el JSON) ---

    @Test
    void amount_keeps_two_decimals_and_is_never_in_scientific_notation() {
        assertThat(ReturnEventAvroMapper.toRecord(new ReturnApproved(RETURN_ID, ORDER_ID, Money.euros("10"), AT))
                .getRefundAmount()).isEqualTo("10.00");
        assertThat(ReturnEventAvroMapper.toRecord(new ReturnApproved(RETURN_ID, ORDER_ID, Money.euros("0"), AT))
                .getRefundAmount()).isEqualTo("0.00");
        assertThat(ReturnEventAvroMapper.toRecord(
                        new ReturnApproved(RETURN_ID, ORDER_ID, Money.euros("12345678901234567890.10"), AT))
                .getRefundAmount()).isEqualTo("12345678901234567890.10");
    }

    @Test
    void occurred_at_keeps_the_nanoseconds_in_iso_8601() {
        Instant withNanos = Instant.parse("2026-12-27T10:15:30.123456789Z");

        assertThat(ReturnEventAvroMapper.toRecord(new ReturnRequested(RETURN_ID, ORDER_ID, AMOUNT, withNanos))
                .getOccurredAt()).isEqualTo("2026-12-27T10:15:30.123456789Z");
    }

    // --- el record cumple el esquema ---

    /** Los cuatro eventos se escriben en Avro binario y se leen igual (los null caben en el esquema). */
    @Test
    void every_event_survives_a_binary_round_trip() throws IOException {
        List<ReturnEventRecord> records = List.of(
                ReturnEventAvroMapper.toRecord(new ReturnRequested(RETURN_ID, ORDER_ID, AMOUNT, AT)),
                ReturnEventAvroMapper.toRecord(new ReturnApproved(RETURN_ID, ORDER_ID, AMOUNT, AT)),
                ReturnEventAvroMapper.toRecord(new ReturnRejected(RETURN_ID, ORDER_ID, "ñandú 🙂 \"x\"", AT)),
                ReturnEventAvroMapper.toRecord(
                        new ReturnRefunded(RETURN_ID, ORDER_ID, AMOUNT, PaymentMethod.GIFT_CARD, "GIFT_CARD-x", AT)));

        for (ReturnEventRecord original : records) {
            GenericRecord read = roundTrip(original);
            for (Schema.Field field : ReturnEventRecord.getClassSchema().getFields()) {
                Object expected = original.get(field.pos());
                Object actual = read.get(field.name());
                assertThat(actual == null ? null : actual.toString())
                        .as("%s de %s", field.name(), original.getEventType())
                        .isEqualTo(expected == null ? null : expected.toString());
            }
        }
    }

    /** §2.2: los campos opcionales son {@code ["null","string"]} con {@code null} por defecto; los demás, obligatorios. */
    @Test
    void schema_has_the_optional_fields_with_null_default_and_the_rest_required() {
        Schema schema = ReturnEventRecord.getClassSchema();

        assertThat(schema.getFullName()).isEqualTo("com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord");
        assertThat(schema.getFields()).extracting(Schema.Field::name).containsExactly(
                "eventType", "returnId", "orderId", "refundAmount", "currency", "paymentMethod",
                "refundReference", "rejectionReason", "occurredAt");
        for (String optional : List.of("refundAmount", "currency", "paymentMethod", "refundReference", "rejectionReason")) {
            Schema.Field field = schema.getField(optional);
            assertThat(field.schema().getType()).as(optional).isEqualTo(Schema.Type.UNION);
            assertThat(field.schema().getTypes()).extracting(Schema::getType)
                    .as(optional).containsExactly(Schema.Type.NULL, Schema.Type.STRING);
            assertThat(field.hasDefaultValue()).as(optional).isTrue();
            assertThat(field.defaultVal()).as(optional).isEqualTo(org.apache.avro.JsonProperties.NULL_VALUE);
        }
        for (String required : List.of("returnId", "orderId", "occurredAt")) {
            assertThat(schema.getField(required).schema().getType()).as(required).isEqualTo(Schema.Type.STRING);
        }
        assertThat(schema.getField("eventType").schema().getEnumSymbols())
                .containsExactly("ReturnRequested", "ReturnApproved", "ReturnRejected", "ReturnRefunded");
    }

    /** Un campo obligatorio a {@code null} no se puede construir: el contrato no se rompe en silencio. */
    @Test
    void a_record_without_a_required_field_cannot_be_built() {
        assertThatThrownBy(() -> ReturnEventRecord.newBuilder()
                        .setEventType(ReturnEventType.ReturnRequested)
                        .setReturnId(RETURN_ID.toString())
                        .setOccurredAt(AT.toString())
                        .build())
                .isInstanceOf(RuntimeException.class);
    }

    /**
     * Se lee como {@link GenericRecord}: Avro 1.12 no deja leer a una clase {@code SpecificRecord}
     * que no esté en {@code org.apache.avro.SERIALIZABLE_PACKAGES} (protección contra cargar clases
     * arbitrarias). Para comprobar el esquema basta con el lector genérico.
     */
    private static GenericRecord roundTrip(ReturnEventRecord original) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        BinaryEncoder encoder = EncoderFactory.get().binaryEncoder(out, null);
        new SpecificDatumWriter<>(ReturnEventRecord.class).write(original, encoder);
        encoder.flush();
        BinaryDecoder decoder = DecoderFactory.get().binaryDecoder(out.toByteArray(), null);
        return new GenericDatumReader<GenericRecord>(ReturnEventRecord.getClassSchema()).read(null, decoder);
    }
}
