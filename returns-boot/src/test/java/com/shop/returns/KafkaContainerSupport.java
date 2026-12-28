package com.shop.returns;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Kafka real (Testcontainers) para los IT, desde la etapa 3: la aplicación envía los eventos a
 * {@code returns.events} y sin broker cada petición que publica se queda esperando.
 *
 * <p>Es un contenedor <b>único</b> para todas las clases de IT (se arranca una vez, al cargar
 * esta clase, y lo para Testcontainers al acabar la JVM). Cada test filtra los mensajes por su
 * clave (el id de su devolución), así que no se pisan aunque compartan el topic.
 *
 * <p>Se conecta con {@code @DynamicPropertySource} y no con {@code @ServiceConnection}: el binder
 * de Kafka de Spring Cloud Stream no usa los {@code KafkaConnectionDetails} de Spring Boot y su
 * productor seguiría yendo a {@code localhost:9092} (comprobado en la etapa 3).
 */
public abstract class KafkaContainerSupport {

    static final String RETURN_EVENTS_TOPIC = "returns.events";

    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0");

    static {
        KAFKA.start();
    }

    /** Propiedad que pone a {@code true} un IT que sí quiere el consumidor de {@code orders.delivered}. */
    static final String ORDER_CONSUMER_ENABLED = "it.order-consumer.enabled";

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        // Sin contextos zombis: Spring guarda en caché los contextos de cada clase de IT y siguen
        // vivos hasta el final. Si todos arrancaran el consumidor de orders.delivered (grupo
        // returns-service), Kafka repartiría los mensajes de los IT del consumidor entre contextos
        // de otras clases, con su MongoDB ya parado. Por eso, por defecto, el binding se crea pero
        // no se arranca. Los IT del consumidor lo activan con it.order-consumer.enabled=true.
        // (Con un placeholder porque @DynamicPropertySource manda sobre las properties del test.)
        registry.add("spring.cloud.stream.bindings.orderDelivered-in-0.consumer.auto-startup",
                () -> "${" + ORDER_CONSUMER_ENABLED + ":false}");
    }

    /**
     * Lee {@code returns.events} desde el principio y devuelve los mensajes con esa clave, en
     * orden. Espera hasta tener al menos {@code atLeast} (o hasta {@code timeout}) y después
     * sigue leyendo un momento, por si hay más de los esperados.
     */
    static List<ConsumerRecord<String, String>> returnEventsWithKey(String key, int atLeast, Duration timeout) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.METADATA_MAX_AGE_CONFIG, "500");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(properties)) {
            consumer.subscribe(List.of(RETURN_EVENTS_TOPIC));
            long deadline = System.nanoTime() + timeout.toNanos();
            while (System.nanoTime() < deadline && found.size() < atLeast) {
                collect(consumer, key, found);
            }
            long settle = System.nanoTime() + Duration.ofMillis(700).toNanos();
            while (System.nanoTime() < settle) {
                collect(consumer, key, found);
            }
        }
        return found;
    }

    private static void collect(KafkaConsumer<String, String> consumer, String key,
            List<ConsumerRecord<String, String>> found) {
        for (ConsumerRecord<String, String> consumerRecord : consumer.poll(Duration.ofMillis(200))) {
            if (key.equals(consumerRecord.key())) {
                found.add(consumerRecord);
            }
        }
    }
}
