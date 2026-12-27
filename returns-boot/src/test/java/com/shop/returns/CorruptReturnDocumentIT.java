package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Un documento de MongoDB que el dominio no acepta (por ejemplo, {@code status: "CANCELLED"},
 * que no existe en {@code ReturnStatus}). Spec §6: la lista se reúne entera antes de responder,
 * así que el cliente recibe un 500 con Problem Details y no un 200 con el JSON cortado.
 *
 * <p>El documento corrupto se prepara guardando uno válido con el port y cambiándole después el
 * {@code status} directamente con {@link ReactiveMongoTemplate}, sin pasar por los mappers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
@Testcontainers(disabledWithoutDocker = false)
@Import(RequestReturnIT.FixedClockConfiguration.class)
class CorruptReturnDocumentIT extends KafkaContainerSupport {

    private static final Instant NOW = RequestReturnIT.NOW;
    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    WebTestClient client;
    @Autowired
    ReturnRepositoryPort returnRepository;
    @Autowired
    ReactiveMongoTemplate mongoTemplate;
    @LocalServerPort
    int port;

    private static String uniqueOrderId() {
        return "it-order-" + UUID.randomUUID();
    }

    private ReturnRequest givenRequestedReturn(String orderId, Instant requestedAt) {
        ReturnRequest returnRequest = new ReturnRequest(ReturnId.newId(), new OrderId(orderId),
                List.of(new ReturnLine(TSHIRT, 1, ReturnReason.DAMAGED)), ReturnStatus.REQUESTED,
                Money.euros("9.99"), null, null, requestedAt, null);
        StepVerifier.create(returnRepository.save(returnRequest)).expectNextCount(1).verifyComplete();
        return returnRequest;
    }

    /** Cambia el {@code status} en MongoDB a un valor que {@code ReturnStatus} no conoce. */
    private void corruptStatus(ReturnId id) {
        Query byId = Query.query(Criteria.where("_id").is(id.toString()));
        StepVerifier.create(mongoTemplate.updateFirst(byId, Update.update("status", "CANCELLED"), "returns"))
                .assertNext(result -> assertThat(result.getModifiedCount()).isEqualTo(1))
                .verifyComplete();
    }

    private static void expectInternalErrorProblem(WebTestClient.ResponseSpec response) {
        response
                .expectStatus().isEqualTo(500)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(500)
                .jsonPath("$.title").isEqualTo("Error interno")
                .jsonPath("$.detail").exists();
    }

    /**
     * El válido sale primero (requestedAt anterior) y el corrupto después: si la lista se
     * mandara en streaming, la cabecera 200 ya habría salido antes de leer el corrupto.
     */
    @Test
    void listing_an_order_with_a_corrupt_document_after_a_valid_one_is_500_problem_details() {
        String orderId = uniqueOrderId();
        givenRequestedReturn(orderId, NOW.minus(Duration.ofDays(1)));
        ReturnRequest corrupt = givenRequestedReturn(orderId, NOW.minus(Duration.ofHours(1)));
        corruptStatus(corrupt.id());

        expectInternalErrorProblem(client.get().uri("/orders/{id}/returns", orderId).exchange());
    }

    /** El cuerpo no lleva el mensaje interno (el nombre del estado que falla). */
    @Test
    void listing_with_a_corrupt_document_does_not_leak_the_internal_message() {
        String orderId = uniqueOrderId();
        givenRequestedReturn(orderId, NOW.minus(Duration.ofDays(1)));
        ReturnRequest corrupt = givenRequestedReturn(orderId, NOW.minus(Duration.ofHours(1)));
        corruptStatus(corrupt.id());

        client.get().uri("/orders/{id}/returns", orderId).exchange()
                .expectBody(String.class)
                .value(body -> assertThat(body).doesNotContain("CANCELLED").doesNotContain(corrupt.id().toString()));
    }

    /**
     * La respuesta cruda (status, cabeceras y los trozos de cuerpo que lleguen antes de que se
     * corte la conexión), con un {@code WebClient} no bloqueante. Si falla, el mensaje del fallo
     * muestra la respuesta entera: es la evidencia de lo que recibe el cliente.
     */
    @Test
    void raw_response_of_listing_with_a_corrupt_document_is_a_complete_500_problem_details() {
        String orderId = uniqueOrderId();
        givenRequestedReturn(orderId, NOW.minus(Duration.ofDays(1)));
        ReturnRequest corrupt = givenRequestedReturn(orderId, NOW.minus(Duration.ofHours(1)));
        corruptStatus(corrupt.id());

        Mono<RawResponse> raw = WebClient.create("http://localhost:" + port)
                .get().uri("/orders/{id}/returns", orderId)
                .exchangeToMono(response -> response.bodyToFlux(DataBuffer.class)
                        .map(buffer -> {
                            String chunk = buffer.toString(StandardCharsets.UTF_8);
                            DataBufferUtils.release(buffer);
                            return chunk;
                        })
                        .onErrorResume(error -> Flux.just("<<CORTADO: " + error + ">>"))
                        .reduce("", String::concat)
                        .map(body -> new RawResponse(response.statusCode().value(),
                                response.headers().asHttpHeaders().toString(), body)));

        StepVerifier.create(raw)
                .assertNext(response -> {
                    assertThat(response.status()).as(response.toString()).isEqualTo(500);
                    assertThat(response.headers()).as(response.toString()).contains("application/problem+json");
                    assertThat(response.body()).as(response.toString())
                            .contains("\"title\":\"Error interno\"")
                            .doesNotContain("<<CORTADO");
                })
                .verifyComplete();
    }

    private record RawResponse(int status, String headers, String body) {
    }

    @Test
    void getting_a_corrupt_document_is_500_problem_details() {
        ReturnRequest corrupt = givenRequestedReturn(uniqueOrderId(), NOW.minus(Duration.ofHours(1)));
        corruptStatus(corrupt.id());

        expectInternalErrorProblem(client.get().uri("/returns/{id}", corrupt.id().toString()).exchange());
    }
}
