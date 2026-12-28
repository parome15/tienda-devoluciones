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
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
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
 * Spec etapa 5 §7 y §8 "registro caído al publicar": Kafka funciona, pero el schema registry no
 * contesta. El serializador no puede obtener el id del esquema y el envío falla; la operación ya
 * está guardada en MongoDB, así que la petición REST responde bien (201) a tiempo y queda un
 * {@code log.error}, igual que con Kafka caído ({@link KafkaDownIT}). El evento se pierde.
 *
 * <p>El registro está <b>colgado</b>, no apagado: un {@link ServerSocket} que acepta la conexión
 * TCP (el sistema la completa en la cola del socket) pero nunca responde. Con un puerto cerrado
 * la conexión se rechazaría al momento y no se probarían los tiempos máximos del cliente del
 * registro ({@code http.read.timeout.ms} de 2 s y {@code max.retries} 0 en {@code application.yml});
 * sin ellos esperaría 60 s por intento.
 *
 * <p>No extiende {@link KafkaContainerSupport} para poner su propia {@code SCHEMA_REGISTRY_URL}, pero
 * usa su Kafka. Es un contexto propio y nuevo, así que el serializador no tiene el id en caché.
 * {@code @DirtiesContext}: se cierra al acabar la clase.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers(disabledWithoutDocker = false)
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext
class SchemaRegistryDownIT {

    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");
    /** Lo mismo que se pide con Kafka caído: "unos segundos" (spec, unos 3 s). */
    private static final Duration MAX_RESPONSE_TIME = Duration.ofSeconds(10);

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    static final ServerSocket HANGING_REGISTRY = hangingServer();

    private static ServerSocket hangingServer() {
        try {
            return new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void closeHangingRegistry() throws IOException {
        HANGING_REGISTRY.close();
    }

    @DynamicPropertySource
    static void kafkaUpRegistryHanging(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KafkaContainerSupport.KAFKA::getBootstrapServers);
        registry.add("SCHEMA_REGISTRY_URL", () -> "http://127.0.0.1:" + HANGING_REGISTRY.getLocalPort());
        registry.add("spring.grpc.server.port", () -> "0");
        registry.add("spring.cloud.stream.bindings.orderDelivered-in-0.consumer.auto-startup", () -> "false");
    }

    @Autowired
    OrderRepositoryPort orderRepository;
    @LocalServerPort
    int port;

    @Test
    void with_the_registry_hanging_the_request_is_still_201_in_time_and_the_failure_is_logged(CapturedOutput output) {
        String orderId = "it-order-" + UUID.randomUUID();
        Order order = new Order(new OrderId(orderId), "customer-it",
                List.of(new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99"))),
                OrderStatus.DELIVERED, Instant.now().minus(Duration.ofDays(2)), PaymentMethod.CARD, null);
        StepVerifier.create(orderRepository.save(order)).expectNextCount(1).verifyComplete();
        String json = "{ \"orderId\": \"%s\", \"lines\": [ { \"productId\": \"%s\", \"quantity\": 1, \"reason\": \"DAMAGED\" } ] }"
                .formatted(orderId, TSHIRT);

        long start = System.nanoTime();
        StepVerifier.create(WebClient.create("http://localhost:" + port).post().uri("/returns")
                        .contentType(MediaType.APPLICATION_JSON).bodyValue(json)
                        .exchangeToMono(response -> Mono.just(response.statusCode().value())))
                .assertNext(status -> assertThat(status).isEqualTo(201))
                .expectComplete()
                .verify(Duration.ofSeconds(120));
        Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
        System.out.println("[SchemaRegistryDownIT] respuesta en " + elapsed.toMillis() + " ms");

        assertThat(output.getOut())
                .contains("ERROR")
                .contains("No se ha podido enviar a Kafka el evento ReturnRequested");
        assertThat(elapsed).as("con el registro colgado la petición debe responder en unos segundos")
                .isLessThan(MAX_RESPONSE_TIME);
    }
}
