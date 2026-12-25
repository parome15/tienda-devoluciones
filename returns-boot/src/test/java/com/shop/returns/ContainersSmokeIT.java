package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * Test de humo: comprueba que Testcontainers puede levantar MongoDB y Kafka en Docker.
 *
 * <p>Es el patrón que seguirán los tests de integración de las próximas etapas:
 * contenedores {@code static} compartidos por todos los tests de la clase, con
 * versiones de imagen fijas para que el test sea reproducible.
 * {@code disabledWithoutDocker = false} es el valor por defecto, escrito a propósito:
 * si Docker está apagado, el test <b>falla</b> en lugar de saltarse sin avisar.
 */
@Testcontainers(disabledWithoutDocker = false)
class ContainersSmokeIT {

    @Container
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.4.0");

    @Test
    void mongo_and_kafka_start() {
        assertThat(mongo.isRunning()).isTrue();
        assertThat(kafka.isRunning()).isTrue();
        assertThat(mongo.getReplicaSetUrl()).startsWith("mongodb://");
        assertThat(kafka.getBootstrapServers()).isNotBlank();
    }
}
