package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.api.grpc.generated.GetReturnRequest;
import com.shop.returns.api.grpc.generated.ListOrderReturnsRequest;
import com.shop.returns.api.grpc.generated.ListOrderReturnsResponse;
import com.shop.returns.api.grpc.generated.PaymentMethodCode;
import com.shop.returns.api.grpc.generated.ReturnQueryServiceGrpc;
import com.shop.returns.api.grpc.generated.ReturnReasonCode;
import com.shop.returns.api.grpc.generated.ReturnResponse;
import com.shop.returns.api.grpc.generated.ReturnStatusCode;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.StreamObserver;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Spec etapa 5 §3 y §7: el endpoint gRPC de consulta con un <b>canal real</b> (Netty, HTTP/2 en
 * texto plano) contra el servidor gRPC del test, en un puerto libre ({@code spring.grpc.server.port=0}
 * en {@link KafkaContainerSupport}; el puerto real lo da {@link GrpcServerLifecycle}). El servidor
 * gRPC y el de WebFlux arrancan juntos en el mismo contexto: aquí se usan los dos.
 *
 * <p><b>Sin {@code .block()}.</b> Se usa el stub <i>asíncrono</i>, que responde por un
 * {@code StreamObserver}, y se envuelve en un {@code Mono} ({@link #call}); el resultado se
 * comprueba con {@code StepVerifier} con un tiempo máximo. Además cada llamada lleva un
 * <i>deadline</i> de gRPC, por si el servidor no contestara.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient(timeout = "20s")
@Testcontainers(disabledWithoutDocker = false)
@ExtendWith(OutputCaptureExtension.class)
class GrpcQueriesIT extends KafkaContainerSupport {

    private static final ProductId SHOES = new ProductId("sku-shoes-42");
    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");
    private static final Duration MAX_WAIT = Duration.ofSeconds(15);
    private static final Instant BASE = Instant.parse("2026-12-20T10:00:00Z");

    @Container
    @ServiceConnection
    static MongoDBContainer mongo = new MongoDBContainer("mongo:8");

    @Autowired
    GrpcServerLifecycle grpcServer;
    @Autowired
    ReturnRepositoryPort returnRepository;
    @Autowired
    ReactiveMongoTemplate mongoTemplate;
    @Autowired
    WebTestClient client;

    ManagedChannel channel;
    ReturnQueryServiceGrpc.ReturnQueryServiceStub stub;

    @BeforeEach
    void openChannel() {
        assertThat(grpcServer.getPort()).as("puerto real del servidor gRPC").isPositive().isNotEqualTo(9090);
        channel = NettyChannelBuilder.forAddress("localhost", grpcServer.getPort()).usePlaintext().build();
        stub = ReturnQueryServiceGrpc.newStub(channel);
    }

    @AfterEach
    void closeChannel() throws InterruptedException {
        channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    /** Una llamada unaria del stub asíncrono, como un {@code Mono}: un valor o el error de gRPC. */
    private <Q, R> Mono<R> call(BiConsumer<Q, StreamObserver<R>> rpc, Q request) {
        return Mono.create(sink -> rpc.accept(request, new StreamObserver<>() {
            @Override
            public void onNext(R value) {
                sink.success(value);
            }

            @Override
            public void onError(Throwable error) {
                sink.error(error);
            }

            @Override
            public void onCompleted() {
                sink.success();
            }
        }));
    }

    private Mono<ReturnResponse> getReturn(String returnId) {
        ReturnQueryServiceGrpc.ReturnQueryServiceStub withDeadline = stub.withDeadlineAfter(10, TimeUnit.SECONDS);
        return call(withDeadline::getReturn, GetReturnRequest.newBuilder().setReturnId(returnId).build());
    }

    private Mono<ListOrderReturnsResponse> listOrderReturns(String orderId) {
        ReturnQueryServiceGrpc.ReturnQueryServiceStub withDeadline = stub.withDeadlineAfter(10, TimeUnit.SECONDS);
        return call(withDeadline::listOrderReturns, ListOrderReturnsRequest.newBuilder().setOrderId(orderId).build());
    }

    private static Consumer<Throwable> status(Status.Code code) {
        return error -> {
            assertThat(error).isInstanceOf(StatusRuntimeException.class);
            assertThat(((StatusRuntimeException) error).getStatus().getCode()).isEqualTo(code);
        };
    }

    private static String description(Throwable error) {
        return ((StatusRuntimeException) error).getStatus().getDescription();
    }

    private static String uniqueOrderId() {
        return "it-grpc-order-" + UUID.randomUUID();
    }

    private ReturnRequest givenReturn(String orderId, ReturnStatus status, Instant requestedAt,
            String rejectionReason, RefundReceipt refund) {
        ReturnRequest returnRequest = new ReturnRequest(ReturnId.newId(), new OrderId(orderId),
                List.of(new ReturnLine(SHOES, 1, ReturnReason.DAMAGED),
                        new ReturnLine(TSHIRT, 2, ReturnReason.NO_LONGER_NEEDED)),
                status, Money.euros("59.90"), rejectionReason, refund, requestedAt, null);
        StepVerifier.create(returnRepository.save(returnRequest)).expectNextCount(1).verifyComplete();
        return returnRequest;
    }

    private ReturnRequest givenRequestedReturn(String orderId, Instant requestedAt) {
        return givenReturn(orderId, ReturnStatus.REQUESTED, requestedAt, null, null);
    }

    // --- GetReturn ---

    @Test
    void get_return_of_an_existing_return_answers_ok_with_every_field() {
        String orderId = uniqueOrderId();
        ReturnRequest stored = givenRequestedReturn(orderId, BASE);

        StepVerifier.create(getReturn(stored.id().toString()))
                .assertNext(response -> {
                    assertThat(response.getId()).isEqualTo(stored.id().toString());
                    assertThat(response.getOrderId()).isEqualTo(orderId);
                    assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.RETURN_STATUS_REQUESTED);
                    assertThat(response.getRefundAmount()).isEqualTo("59.90");
                    assertThat(response.getCurrency()).isEqualTo("EUR");
                    assertThat(response.getRequestedAt()).isEqualTo("2026-12-20T10:00:00Z");
                    assertThat(response.getLinesList()).hasSize(2);
                    assertThat(response.getLines(0).getProductId()).isEqualTo("sku-shoes-42");
                    assertThat(response.getLines(0).getReason()).isEqualTo(ReturnReasonCode.RETURN_REASON_DAMAGED);
                    assertThat(response.getLines(1).getQuantity()).isEqualTo(2);
                    assertThat(response.getRejectionReason()).isEmpty();
                    assertThat(response.hasRefund()).isFalse();
                })
                .expectComplete()
                .verify(MAX_WAIT);
    }

    @Test
    void get_return_of_a_refunded_return_has_the_refund() {
        Instant refundedAt = Instant.parse("2026-12-21T09:30:00.123Z");
        ReturnRequest stored = givenReturn(uniqueOrderId(), ReturnStatus.REFUNDED, BASE, null,
                new RefundReceipt(PaymentMethod.GIFT_CARD, "GIFT_CARD-ref", refundedAt));

        StepVerifier.create(getReturn(stored.id().toString()))
                .assertNext(response -> {
                    assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.RETURN_STATUS_REFUNDED);
                    assertThat(response.hasRefund()).isTrue();
                    assertThat(response.getRefund().getMethod()).isEqualTo(PaymentMethodCode.PAYMENT_METHOD_GIFT_CARD);
                    assertThat(response.getRefund().getReference()).isEqualTo("GIFT_CARD-ref");
                    assertThat(Instant.parse(response.getRefund().getRefundedAt()))
                            .isEqualTo(refundedAt.truncatedTo(ChronoUnit.MILLIS));
                })
                .expectComplete()
                .verify(MAX_WAIT);
    }

    @Test
    void get_return_of_a_rejected_return_has_the_reason() {
        ReturnRequest stored = givenReturn(uniqueOrderId(), ReturnStatus.REJECTED, BASE, "Producto usado", null);

        StepVerifier.create(getReturn(stored.id().toString()))
                .assertNext(response -> {
                    assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.RETURN_STATUS_REJECTED);
                    assertThat(response.getRejectionReason()).isEqualTo("Producto usado");
                    assertThat(response.hasRefund()).isFalse();
                })
                .expectComplete()
                .verify(MAX_WAIT);
    }

    @Test
    void get_return_of_a_missing_return_is_not_found_without_the_id() {
        String missing = UUID.randomUUID().toString();

        StepVerifier.create(getReturn(missing))
                .expectErrorSatisfies(status(Status.Code.NOT_FOUND)
                        .andThen(error -> assertThat(description(error)).doesNotContain(missing)))
                .verify(MAX_WAIT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "not-a-uuid", "1-2-3-4-5", "3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a1g"})
    void get_return_with_an_id_that_is_not_a_uuid_is_invalid_argument(String returnId) {
        StepVerifier.create(getReturn(returnId))
                .expectErrorSatisfies(status(Status.Code.INVALID_ARGUMENT))
                .verify(MAX_WAIT);
    }

    /** §8: un id enorme (100 000 caracteres) es INVALID_ARGUMENT y no se repite en la respuesta. */
    @Test
    void get_return_with_a_huge_id_is_invalid_argument_without_echoing_it() {
        String huge = "x".repeat(100_000);

        StepVerifier.create(getReturn(huge))
                .expectErrorSatisfies(status(Status.Code.INVALID_ARGUMENT)
                        .andThen(error -> assertThat(description(error)).doesNotContain("xxxx")))
                .verify(MAX_WAIT);
    }

    /** §3.2: un error inesperado (aquí un documento corrupto en MongoDB) es INTERNAL sin detalles y con log.error. */
    @Test
    void get_return_of_a_corrupt_document_is_internal_without_details_and_logged(CapturedOutput output) {
        ReturnRequest stored = givenRequestedReturn(uniqueOrderId(), BASE);
        Query byId = Query.query(Criteria.where("_id").is(stored.id().toString()));
        StepVerifier.create(mongoTemplate.updateFirst(byId, Update.update("status", "CANCELLED"), "returns"))
                .assertNext(result -> assertThat(result.getModifiedCount()).isEqualTo(1))
                .verifyComplete();

        StepVerifier.create(getReturn(stored.id().toString()))
                .expectErrorSatisfies(status(Status.Code.INTERNAL)
                        .andThen(error -> assertThat(description(error))
                                .doesNotContain("CANCELLED").doesNotContain(stored.id().toString())))
                .verify(MAX_WAIT);
        assertThat(output.getOut()).contains("ERROR").contains("Error inesperado en la llamada gRPC GetReturn");
    }

    // --- ListOrderReturns ---

    @Test
    void list_order_returns_with_several_returns_answers_all_in_order() {
        String orderId = uniqueOrderId();
        ReturnRequest first = givenRequestedReturn(orderId, BASE);
        ReturnRequest second = givenReturn(orderId, ReturnStatus.REJECTED, BASE.plus(Duration.ofHours(1)),
                "Fuera de plazo", null);
        ReturnRequest third = givenRequestedReturn(orderId, BASE.plus(Duration.ofHours(2)));
        givenRequestedReturn(uniqueOrderId(), BASE);

        StepVerifier.create(listOrderReturns(orderId))
                .assertNext(response -> {
                    assertThat(response.getReturnsList()).extracting(ReturnResponse::getId).containsExactly(
                            first.id().toString(), second.id().toString(), third.id().toString());
                    assertThat(response.getReturnsList()).extracting(ReturnResponse::getOrderId).containsOnly(orderId);
                    assertThat(response.getReturns(1).getRejectionReason()).isEqualTo("Fuera de plazo");
                })
                .expectComplete()
                .verify(MAX_WAIT);
    }

    @Test
    void list_order_returns_of_an_order_without_returns_is_ok_and_empty() {
        StepVerifier.create(listOrderReturns(uniqueOrderId()))
                .assertNext(response -> assertThat(response.getReturnsList()).isEmpty())
                .expectComplete()
                .verify(MAX_WAIT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t \n"})
    void list_order_returns_with_an_empty_or_blank_order_id_is_invalid_argument(String orderId) {
        StepVerifier.create(listOrderReturns(orderId))
                .expectErrorSatisfies(status(Status.Code.INVALID_ARGUMENT))
                .verify(MAX_WAIT);
    }

    /**
     * Spec §3.2 (diferencia conocida, apuntada en el tracker): el mismo id en blanco por REST da
     * {@code 200} con lista vacía, y por gRPC {@code INVALID_ARGUMENT} (test de arriba).
     */
    @Test
    void rest_with_a_blank_order_id_is_200_with_an_empty_list_unlike_grpc() {
        client.get().uri("/orders/{id}/returns", " ").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
    }

    /** Los dos servidores (WebFlux y gRPC) conviven en el mismo contexto, cada uno en su puerto. */
    @Test
    void rest_and_grpc_answer_the_same_return_side_by_side() {
        ReturnRequest stored = givenRequestedReturn(uniqueOrderId(), BASE);

        client.get().uri("/returns/{id}", stored.id().toString()).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.id").isEqualTo(stored.id().toString());
        StepVerifier.create(getReturn(stored.id().toString()))
                .assertNext(response -> assertThat(response.getId()).isEqualTo(stored.id().toString()))
                .expectComplete()
                .verify(MAX_WAIT);
    }
}
