package com.shop.returns;

import io.confluent.kafka.serializers.AbstractKafkaSchemaSerDeConfig;
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroDeserializerConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericRecord;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Kafka y Confluent Schema Registry reales (Testcontainers) para los IT. Desde la etapa 3 la
 * aplicación envía los eventos a {@code returns.events}; desde la etapa 5 van en <b>Avro</b> y el
 * serializador necesita el registro para obtener el id del esquema.
 *
 * <p>Son contenedores <b>únicos</b> para todas las clases de IT (se arrancan una vez, al cargar
 * esta clase, y los para Testcontainers al acabar la JVM). Cada test filtra los mensajes por su
 * clave (el id de su devolución), así que no se pisan aunque compartan el topic.
 *
 * <p><b>Red compartida.</b> El registro guarda los esquemas en el topic {@code _schemas} de Kafka,
 * así que tiene que llegar a Kafka <i>desde otro contenedor</i>: los dos van en la misma
 * {@link Network} y Kafka anuncia un listener más, {@code kafka:19092}, con el nombre que tiene en
 * esa red (la aplicación del test sigue usando el puerto publicado en el host).
 *
 * <p>Se conecta con {@code @DynamicPropertySource} y no con {@code @ServiceConnection}: el binder
 * de Kafka de Spring Cloud Stream no usa los {@code KafkaConnectionDetails} de Spring Boot y su
 * productor seguiría yendo a {@code localhost:9092} (comprobado en la etapa 3).
 */
public abstract class KafkaContainerSupport {

    static final String RETURN_EVENTS_TOPIC = "returns.events";
    static final String RETURN_EVENTS_SUBJECT = RETURN_EVENTS_TOPIC + "-value";

    static final Network NETWORK = Network.newNetwork();

    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.4.0")
            .withNetwork(NETWORK)
            .withNetworkAliases("kafka")
            .withListener("kafka:19092");

    /** La misma versión que {@code kafka-avro-serializer} y que {@code docker-compose.yml}. */
    @SuppressWarnings("resource")
    static final GenericContainer<?> SCHEMA_REGISTRY = new GenericContainer<>("confluentinc/cp-schema-registry:8.4.1")
            .withNetwork(NETWORK)
            .withNetworkAliases("schema-registry")
            .withExposedPorts(8081)
            .withEnv("SCHEMA_REGISTRY_HOST_NAME", "schema-registry")
            .withEnv("SCHEMA_REGISTRY_LISTENERS", "http://0.0.0.0:8081")
            .withEnv("SCHEMA_REGISTRY_KAFKASTORE_BOOTSTRAP_SERVERS", "PLAINTEXT://kafka:19092")
            .dependsOn(KAFKA)
            .waitingFor(Wait.forHttp("/subjects").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(2)));

    static {
        KAFKA.start();
        SCHEMA_REGISTRY.start();
    }

    /** Propiedad que pone a {@code true} un IT que sí quiere el consumidor de {@code orders.delivered}. */
    static final String ORDER_CONSUMER_ENABLED = "it.order-consumer.enabled";

    static String schemaRegistryUrl() {
        return "http://" + SCHEMA_REGISTRY.getHost() + ":" + SCHEMA_REGISTRY.getMappedPort(8081);
    }

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        // La variable que lee application.yml para schema.registry.url del binding returnEvents:
        // así el test pasa por la misma configuración que producción.
        registry.add("SCHEMA_REGISTRY_URL", KafkaContainerSupport::schemaRegistryUrl);
        // Cada contexto de IT en caché arranca su propio servidor gRPC: con el 9090 fijo, el
        // segundo no arrancaría. Con 0, un puerto libre cualquiera (GrpcQueriesIT lo lee).
        registry.add("spring.grpc.server.port", () -> "0");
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
     * Lee {@code returns.events} desde el principio con el {@link KafkaAvroDeserializer} de
     * Confluent (que pide el esquema al registro por el id que va en cada mensaje) y devuelve los
     * mensajes con esa clave, en orden. Espera hasta tener al menos {@code atLeast} (o hasta
     * {@code timeout}) y después sigue leyendo un momento, por si hay más de los esperados.
     *
     * <p>Se leen como {@link GenericRecord} (lo que haría un consumidor que no tiene nuestra clase
     * generada): así se comprueba el contrato, no nuestra clase Java.
     */
    static List<ConsumerRecord<String, GenericRecord>> returnEventsWithKey(String key, int atLeast, Duration timeout) {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "it-" + UUID.randomUUID());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.METADATA_MAX_AGE_CONFIG, "500");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, KafkaAvroDeserializer.class.getName());
        properties.put(AbstractKafkaSchemaSerDeConfig.SCHEMA_REGISTRY_URL_CONFIG, schemaRegistryUrl());
        properties.put(KafkaAvroDeserializerConfig.SPECIFIC_AVRO_READER_CONFIG, "false");
        List<ConsumerRecord<String, GenericRecord>> found = new ArrayList<>();
        try (KafkaConsumer<String, GenericRecord> consumer = new KafkaConsumer<>(properties)) {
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

    /**
     * Los campos de un evento que <b>no</b> son {@code null}, como texto (el enum
     * {@code eventType} como su nombre). Es lo que antes daba el JSON, que no escribía los nulos:
     * así los IT de las etapas 3 y 4 comprueban lo mismo que comprobaban.
     */
    static Map<String, Object> fields(GenericRecord event) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Schema.Field field : event.getSchema().getFields()) {
            Object value = event.get(field.name());
            if (value != null) {
                fields.put(field.name(), value.toString());
            }
        }
        return fields;
    }

    private static void collect(KafkaConsumer<String, GenericRecord> consumer, String key,
            List<ConsumerRecord<String, GenericRecord>> found) {
        for (ConsumerRecord<String, GenericRecord> consumerRecord : consumer.poll(Duration.ofMillis(200))) {
            if (key.equals(consumerRecord.key())) {
                found.add(consumerRecord);
            }
        }
    }
}
