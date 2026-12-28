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
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Spec §5.2 y §9 "Kafka caído al publicar": la operación ya está guardada en MongoDB, así que la
 * petición responde bien (201) en unos segundos y queda un {@code log.error} con el tipo de
 * evento y el id de la devolución. Aquí el broker apunta a un puerto donde no escucha nadie.
 *
 * <p>"Unos segundos": el productor tiene {@code max.block.ms} de 3 s y {@code delivery.timeout.ms}
 * de 5 s; se da un margen de 15 s a la respuesta.
 *
 * <p>{@code @DirtiesContext}: este contexto (con el broker inalcanzable) se cierra al acabar la
 * clase; si se quedara en la caché de contextos, su cliente de Kafka seguiría reintentando y
 * molestaría a los IT siguientes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = false)
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class KafkaDownIT {

    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");
    private static final Duration MAX_RESPONSE_TIME = Duration.ofSeconds(15);

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @DynamicPropertySource
    static void unreachableKafka(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:" + closedPort());
        // Etapa 5: el registro también inalcanzable (no se usa: el productor falla antes, al
        // esperar los metadatos), y el servidor gRPC en un puerto libre, no en el 9090.
        registry.add("SCHEMA_REGISTRY_URL", () -> "http://localhost:" + closedPort());
        registry.add("spring.grpc.server.port", () -> "0");
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    OrderRepositoryPort orderRepository;
    @LocalServerPort
    int port;

    @Test
    void with_kafka_down_the_request_is_still_201_and_the_failure_is_logged_as_error(CapturedOutput output) {
        String orderId = "it-order-" + UUID.randomUUID();
        Order order = new Order(new OrderId(orderId), "customer-it",
                List.of(new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99"))),
                OrderStatus.DELIVERED, Instant.now().minus(Duration.ofDays(2)), PaymentMethod.CARD, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        String json = "{ \"orderId\": \"%s\", \"lines\": [ { \"productId\": \"%s\", \"quantity\": 1, \"reason\": \"DAMAGED\" } ] }"
                .formatted(orderId, TSHIRT);

        // Se espera la respuesta de verdad (sin el timeout de WebTestClient) para medir cuánto
        // tarda y para no dejar un envío a medias que moleste a los IT siguientes.
        long start = System.nanoTime();
        StepVerifier.create(WebClient.create("http://localhost:" + port).post().uri("/returns")
                        .contentType(MediaType.APPLICATION_JSON).bodyValue(json)
                        .exchangeToMono(response -> Mono.just(response.statusCode().value())))
                .assertNext(status -> assertThat(status).isEqualTo(201))
                .expectComplete()
                .verify(Duration.ofSeconds(120));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

        assertThat(output.getOut())
                .contains("ERROR")
                .contains("el evento ReturnRequested");
        assertThat(elapsed).as("con Kafka caído la petición debe responder en unos segundos").isLessThan(MAX_RESPONSE_TIME);
    }
}
