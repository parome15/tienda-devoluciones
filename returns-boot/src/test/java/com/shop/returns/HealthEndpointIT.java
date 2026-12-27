package com.shop.returns;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * Comprueba que la aplicación arranca y que Actuator informa de que está sana.
 *
 * <p>Era {@code HealthEndpointTest}, pero desde la etapa 1 el contexto necesita MongoDB (y su
 * indicador de salud forma parte de {@code /actuator/health}). Un {@code *Test} de la fase
 * {@code test} no debe necesitar Docker, así que ahora es un IT con MongoDB de Testcontainers.
 * Desde la etapa 3 también necesita Kafka ({@link KafkaContainerSupport}).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers(disabledWithoutDocker = false)
class HealthEndpointIT extends KafkaContainerSupport {

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    WebTestClient client;

    @Test
    void health_endpoint_reports_up() {
        client.get().uri("/actuator/health").exchange()
              .expectStatus().isOk()
              .expectBody().jsonPath("$.status").isEqualTo("UP");
    }
}
