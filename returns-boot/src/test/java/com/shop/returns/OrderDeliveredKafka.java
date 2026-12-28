package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;

/**
 * Herramientas de los IT de la etapa 4: mandar mensajes a {@code orders.delivered} (como haría el
 * servicio de pedidos) y leer lo que llega a la DLQ. Se espera con Awaitility, sin pausas fijas.
 */
final class OrderDeliveredKafka {

    static final Duration WAIT = Duration.ofSeconds(45);

    private OrderDeliveredKafka() {
    }

    static byte[] utf8(String text) {
        return text == null ? null : text.getBytes(StandardCharsets.UTF_8);
    }

    /** Un pedido válido (el JSON de la spec §2) con la fecha de entrega que se pida. */
    static String orderJson(String orderId, String deliveredAt) {
        return """
                {
                  "orderId": "%s",
                  "customerId": "customer-010",
                  "lines": [
                    { "productId": "sku-shoes-42", "name": "Zapatillas de running", "category": "FOOTWEAR",
                      "quantity": 1, "unitPrice": { "amount": "59.90", "currency": "EUR" } }
                  ],
                  "paymentMethod": "CARD",
                  "deliveredAt": "%s"
                }
                """.formatted(orderId, deliveredAt);
    }

    /** Hace un día, con precisión de segundos (así cabe en la ventana de 30 días). */
    static String yesterday() {
        return Instant.now().minus(Duration.ofDays(1)).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
    }

    static String uniqueId(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    /**
     * Manda los mensajes en orden (la misma clave → la misma partición) y espera a que Kafka los
     * confirme con {@code flush()}. Un valor {@code null} es un <i>tombstone</i>.
     */
    static void send(String topic, List<ProducerRecord<byte[], byte[]>> records) {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KafkaContainerSupport.KAFKA.getBootstrapServers());
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        properties.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, "1");
        List<Exception> errors = new CopyOnWriteArrayList<>();
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(properties)) {
            for (ProducerRecord<byte[], byte[]> producerRecord : records) {
                producer.send(producerRecord, (metadata, error) -> {
                    if (error != null) {
                        errors.add(error);
                    }
                });
            }
            producer.flush();
        }
        assertThat(errors).as("errores al mandar a %s", topic).isEmpty();
    }

    static ProducerRecord<byte[], byte[]> record(String topic, String key, byte[] value) {
        return new ProducerRecord<>(topic, utf8(key), value);
    }

    static ProducerRecord<byte[], byte[]> record(String topic, String key, String value) {
        return record(topic, key, utf8(value));
    }

    /**
     * Lee el topic desde el principio hasta su final <b>actual</b> y devuelve los mensajes con
     * esa clave. Si se llama después de saber que el consumidor ya ha procesado un mensaje
     * posterior (de la misma partición), el resultado es definitivo: el envío a la DLQ es
     * síncrono y se hace antes de pasar al siguiente mensaje.
     */
    static List<ConsumerRecord<byte[], byte[]>> recordsWithKey(String topic, String key) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KafkaContainerSupport.KAFKA.getBootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "it-reader-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.METADATA_MAX_AGE_CONFIG, "500");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        List<ConsumerRecord<byte[], byte[]>> found = new ArrayList<>();
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(properties)) {
            consumer.subscribe(List.of(topic));
            await().atMost(WAIT).pollInSameThread().pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(50))
                    .until(() -> {
                        for (ConsumerRecord<byte[], byte[]> consumerRecord : consumer.poll(Duration.ofMillis(200))) {
                            if (key.equals(new String(consumerRecord.key() == null ? new byte[0] : consumerRecord.key(),
                                    StandardCharsets.UTF_8))) {
                                found.add(consumerRecord);
                            }
                        }
                        return reachedTheEnd(consumer);
                    });
        }
        return found;
    }

    /** Hay particiones asignadas y la posición de cada una ha llegado a su último offset. */
    private static boolean reachedTheEnd(KafkaConsumer<byte[], byte[]> consumer) {
        if (consumer.assignment().isEmpty()) {
            return false;
        }
        Map<TopicPartition, Long> end = consumer.endOffsets(consumer.assignment());
        return end.entrySet().stream().allMatch(entry -> consumer.position(entry.getKey()) >= entry.getValue());
    }

    /** Espera a que el topic tenga al menos {@code atLeast} mensajes con esa clave y los devuelve todos. */
    static List<ConsumerRecord<byte[], byte[]>> awaitRecordsWithKey(String topic, String key, int atLeast) {
        List<List<ConsumerRecord<byte[], byte[]>>> last = new ArrayList<>();
        await().atMost(WAIT).pollDelay(Duration.ZERO).pollInterval(Duration.ofMillis(200)).until(() -> {
            last.clear();
            last.add(recordsWithKey(topic, key));
            return last.getFirst().size() >= atLeast;
        });
        return last.getFirst();
    }

    static String header(ConsumerRecord<byte[], byte[]> consumerRecord, String name) {
        Header header = consumerRecord.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
