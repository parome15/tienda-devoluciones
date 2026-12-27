package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import com.shop.returns.application.query.GetReturnQueryHandler;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.core.publisher.Mono;

/**
 * El {@code @ExceptionHandler(Exception.class)} genérico, con la aplicación entera: no tapa los
 * errores que ya trata Spring (404 de una ruta que no existe, 405 de un método no permitido) y
 * convierte lo inesperado en un 500 sin el mensaje interno.
 *
 * <p>Para provocar un error inesperado de verdad se sustituye solo el handler de
 * {@code GET /returns/{id}} por un mock ({@code @MockitoBean}); el resto de la aplicación es la real.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers(disabledWithoutDocker = false)
class ApiErrorsIT extends KafkaContainerSupport {

    private static final String SECRET = "mongodb://admin:s3cr3t@10.0.0.7:27017";

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    WebTestClient client;

    @MockitoBean
    GetReturnQueryHandler getReturnHandler;

    private static String bodyOf(byte[] content) {
        return content == null ? "" : new String(content, StandardCharsets.UTF_8);
    }

    @Test
    void route_that_does_not_exist_is_still_404() {
        client.get().uri("/no-existe/" + UUID.randomUUID()).exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .consumeWith(result -> assertThat(bodyOf(result.getResponseBodyContent())).doesNotContain("Error interno"));
    }

    @Test
    void method_not_allowed_is_still_405() {
        client.delete().uri("/returns/{id}", UUID.randomUUID().toString()).exchange()
                .expectStatus().isEqualTo(HttpStatus.METHOD_NOT_ALLOWED)
                .expectBody()
                .consumeWith(result -> assertThat(bodyOf(result.getResponseBodyContent())).doesNotContain("Error interno"));
    }

    @Test
    void get_on_a_post_only_route_is_405() {
        client.get().uri("/returns/{id}/approve", UUID.randomUUID().toString()).exchange()
                .expectStatus().isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
    }

    @Test
    void unexpected_error_is_500_without_the_internal_message() {
        given(getReturnHandler.handle(any())).willReturn(Mono.error(
                new IllegalStateException("No se puede conectar a " + SECRET)));

        client.get().uri("/returns/{id}", UUID.randomUUID().toString()).exchange()
                .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(500)
                .jsonPath("$.title").isEqualTo("Error interno")
                .jsonPath("$.detail").isEqualTo("Se ha producido un error inesperado. Inténtalo de nuevo más tarde.")
                .consumeWith(result -> assertThat(bodyOf(result.getResponseBodyContent()))
                        .doesNotContain("s3cr3t")
                        .doesNotContain("10.0.0.7")
                        .doesNotContain("IllegalStateException")
                        .doesNotContain("trace"));
    }
}
