package com.shop.returns.api.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import com.shop.returns.api.grpc.generated.GetReturnRequest;
import com.shop.returns.api.grpc.generated.ListOrderReturnsRequest;
import com.shop.returns.api.grpc.generated.ListOrderReturnsResponse;
import com.shop.returns.api.grpc.generated.ReturnResponse;
import com.shop.returns.application.query.GetReturnQuery;
import com.shop.returns.application.query.GetReturnQueryHandler;
import com.shop.returns.application.query.ListOrderReturnsQuery;
import com.shop.returns.application.query.ListOrderReturnsQueryHandler;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnStatus;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.publisher.PublisherProbe;
import reactor.test.publisher.TestPublisher;

/**
 * Spec etapa 5 §3.3 y §8: el puente entre Reactor y gRPC, con los handlers simulados y un
 * {@link RecordingStreamObserver}. Éxito: un {@code onNext} y un {@code onCompleted}. Fallo: solo
 * {@code onError} con su {@link Status}. Cancelación del cliente: se cancela la suscripción.
 *
 * <p>Los handlers simulados devuelven {@code Mono}/{@code Flux} que emiten al suscribirse (o
 * {@link TestPublisher} que emiten cuando el test lo dice), así que no hace falta esperar a nada:
 * nada de {@code .block()} ni de {@code sleep}.
 */
@ExtendWith(MockitoExtension.class)
class ReturnQueryGrpcServiceTest {

    private static final String RETURN_ID = "3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10";
    private static final String OTHER_ID = "9b1c2d3e-4f50-4a6b-8c7d-0e1f2a3b4c5d";

    @Mock
    GetReturnQueryHandler getReturnHandler;
    @Mock
    ListOrderReturnsQueryHandler listOrderReturnsHandler;

    ReturnQueryGrpcService service;

    @BeforeEach
    void createService() {
        service = new ReturnQueryGrpcService(getReturnHandler, listOrderReturnsHandler,
                new ReturnGrpcMapper(), new ReturnGrpcErrorMapper());
    }

    private static ReturnView view(String id, String orderId) {
        return new ReturnView(ReturnId.of(id), new OrderId(orderId), ReturnStatus.REQUESTED,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.90"), null, null, Instant.parse("2026-12-27T10:15:30Z"));
    }

    private static GetReturnRequest getRequest(String id) {
        return GetReturnRequest.newBuilder().setReturnId(id).build();
    }

    private static ListOrderReturnsRequest listRequest(String orderId) {
        return ListOrderReturnsRequest.newBuilder().setOrderId(orderId).build();
    }

    private static Status statusOf(Throwable error) {
        assertThat(error).isInstanceOf(StatusRuntimeException.class);
        return ((StatusRuntimeException) error).getStatus();
    }

    private static <T> void assertOnlyError(RecordingStreamObserver<T> observer, Status.Code code) {
        assertThat(observer.values).as("sin onNext").isEmpty();
        assertThat(observer.completions).as("sin onCompleted").isZero();
        assertThat(observer.errors).singleElement()
                .satisfies(error -> assertThat(statusOf(error).getCode()).isEqualTo(code));
    }

    // --- GetReturn ---

    @Test
    void get_return_found_sends_one_response_and_completes() {
        given(getReturnHandler.handle(new GetReturnQuery(ReturnId.of(RETURN_ID))))
                .willReturn(Mono.just(view(RETURN_ID, "order-1001")));
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest(RETURN_ID), observer);

        assertThat(observer.values).singleElement().satisfies(response -> {
            assertThat(response.getId()).isEqualTo(RETURN_ID);
            assertThat(response.getOrderId()).isEqualTo("order-1001");
        });
        assertThat(observer.completions).isEqualTo(1);
        assertThat(observer.errors).isEmpty();
    }

    @Test
    void get_return_not_found_sends_only_not_found() {
        given(getReturnHandler.handle(any()))
                .willReturn(Mono.error(new ReturnNotFoundException(ReturnId.of(RETURN_ID))));
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest(RETURN_ID), observer);

        assertOnlyError(observer, Status.Code.NOT_FOUND);
        assertThat(statusOf(observer.errors.getFirst()).getDescription()).doesNotContain(RETURN_ID);
    }

    @Test
    void get_return_with_an_invalid_id_sends_invalid_argument_without_calling_the_handler() {
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest("not-a-uuid"), observer);

        assertOnlyError(observer, Status.Code.INVALID_ARGUMENT);
        then(getReturnHandler).shouldHaveNoInteractions();
    }

    /** En proto3 un campo sin enviar llega como {@code ""}. */
    @Test
    void get_return_without_id_sends_invalid_argument() {
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(GetReturnRequest.getDefaultInstance(), observer);

        assertOnlyError(observer, Status.Code.INVALID_ARGUMENT);
        then(getReturnHandler).shouldHaveNoInteractions();
    }

    @Test
    void get_return_with_an_unexpected_error_sends_internal_without_details() {
        given(getReturnHandler.handle(any()))
                .willReturn(Mono.error(new IllegalStateException("MongoDB caído en db-prod-7")));
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest(RETURN_ID), observer);

        assertOnlyError(observer, Status.Code.INTERNAL);
        Status status = statusOf(observer.errors.getFirst());
        assertThat(status.getDescription()).doesNotContain("MongoDB").doesNotContain("db-prod-7");
        assertThat(observer.errors.getFirst().getCause()).isNull();
    }

    /** Un handler que lanza en vez de devolver {@code Mono.error} tampoco rompe la llamada. */
    @Test
    void get_return_with_a_handler_that_throws_sends_internal() {
        given(getReturnHandler.handle(any())).willThrow(new IllegalStateException("boom"));
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest(RETURN_ID), observer);

        assertOnlyError(observer, Status.Code.INTERNAL);
    }

    /** §3.3: un Mono vacío dejaría al cliente esperando para siempre; se responde INTERNAL. */
    @Test
    void get_return_with_an_empty_mono_sends_internal_instead_of_hanging() {
        given(getReturnHandler.handle(any())).willReturn(Mono.empty());
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest(RETURN_ID), observer);

        assertOnlyError(observer, Status.Code.INTERNAL);
    }

    /** La respuesta sale cuando llega el resultado, no al llamar al método (no se bloquea el hilo). */
    @Test
    void get_return_answers_when_the_result_arrives() {
        TestPublisher<ReturnView> result = TestPublisher.create();
        given(getReturnHandler.handle(any())).willReturn(result.mono());
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest(RETURN_ID), observer);
        assertThat(observer.values).isEmpty();
        assertThat(observer.completions).isZero();

        result.emit(view(RETURN_ID, "order-1001"));
        assertThat(observer.values).hasSize(1);
        assertThat(observer.completions).isEqualTo(1);
        assertThat(observer.errors).isEmpty();
    }

    /** Con un {@code StreamObserver} simple (sin cancelación) también responde. */
    @Test
    void get_return_works_with_a_plain_stream_observer() {
        given(getReturnHandler.handle(any())).willReturn(Mono.just(view(RETURN_ID, "order-1001")));
        AtomicReference<ReturnResponse> received = new AtomicReference<>();
        AtomicReference<Boolean> completed = new AtomicReference<>(false);

        service.getReturn(getRequest(RETURN_ID), new StreamObserver<>() {
            @Override
            public void onNext(ReturnResponse value) {
                received.set(value);
            }

            @Override
            public void onError(Throwable error) {
                throw new AssertionError("no se esperaba un error", error);
            }

            @Override
            public void onCompleted() {
                completed.set(true);
            }
        });

        assertThat(received.get().getId()).isEqualTo(RETURN_ID);
        assertThat(completed.get()).isTrue();
    }

    // --- cancelación (§8) ---

    @Test
    void client_cancellation_cancels_the_get_return_subscription() {
        PublisherProbe<ReturnView> probe = PublisherProbe.of(Mono.never());
        given(getReturnHandler.handle(any())).willReturn(probe.mono());
        RecordingStreamObserver<ReturnResponse> observer = new RecordingStreamObserver<>();

        service.getReturn(getRequest(RETURN_ID), observer);
        probe.assertWasSubscribed();
        probe.assertWasNotCancelled();

        observer.cancelByClient();

        probe.assertWasCancelled();
        assertThat(observer.values).isEmpty();
        assertThat(observer.errors).isEmpty();
        assertThat(observer.completions).isZero();
    }

    /** Si la cancelación llega antes de tener la suscripción, la suscripción se cancela igual. */
    @Test
    void a_cancellation_before_subscribing_cancels_the_subscription_too() {
        PublisherProbe<ReturnView> probe = PublisherProbe.of(Mono.never());
        given(getReturnHandler.handle(any())).willReturn(probe.mono());
        RecordingStreamObserver<ReturnResponse> observer = RecordingStreamObserver.cancelledBeforeHandler();

        service.getReturn(getRequest(RETURN_ID), observer);

        probe.assertWasCancelled();
    }

    @Test
    void client_cancellation_cancels_the_list_order_returns_subscription() {
        PublisherProbe<ReturnView> probe = PublisherProbe.of(Flux.never());
        given(listOrderReturnsHandler.handle(any())).willReturn(probe.flux());
        RecordingStreamObserver<ListOrderReturnsResponse> observer = new RecordingStreamObserver<>();

        service.listOrderReturns(listRequest("order-1001"), observer);
        assertThat(observer.hasCancelHandler()).isTrue();
        observer.cancelByClient();

        probe.assertWasCancelled();
        assertThat(observer.values).isEmpty();
        assertThat(observer.errors).isEmpty();
    }

    // --- ListOrderReturns ---

    @Test
    void list_order_returns_sends_one_response_with_every_return_in_order_and_completes() {
        given(listOrderReturnsHandler.handle(new ListOrderReturnsQuery(new OrderId("order-1001"))))
                .willReturn(Flux.just(view(RETURN_ID, "order-1001"), view(OTHER_ID, "order-1001")));
        RecordingStreamObserver<ListOrderReturnsResponse> observer = new RecordingStreamObserver<>();

        service.listOrderReturns(listRequest("order-1001"), observer);

        assertThat(observer.values).singleElement().satisfies(response ->
                assertThat(response.getReturnsList()).extracting(ReturnResponse::getId)
                        .containsExactly(RETURN_ID, OTHER_ID));
        assertThat(observer.completions).isEqualTo(1);
        assertThat(observer.errors).isEmpty();
    }

    @Test
    void list_order_returns_without_returns_sends_an_empty_list() {
        given(listOrderReturnsHandler.handle(any())).willReturn(Flux.empty());
        RecordingStreamObserver<ListOrderReturnsResponse> observer = new RecordingStreamObserver<>();

        service.listOrderReturns(listRequest("order-sin-devoluciones"), observer);

        assertThat(observer.values).singleElement()
                .satisfies(response -> assertThat(response.getReturnsList()).isEmpty());
        assertThat(observer.completions).isEqualTo(1);
        assertThat(observer.errors).isEmpty();
    }

    @Test
    void list_order_returns_with_a_blank_order_id_sends_invalid_argument_without_calling_the_handler() {
        RecordingStreamObserver<ListOrderReturnsResponse> observer = new RecordingStreamObserver<>();

        service.listOrderReturns(listRequest("   "), observer);

        assertOnlyError(observer, Status.Code.INVALID_ARGUMENT);
        then(listOrderReturnsHandler).shouldHaveNoInteractions();
    }

    @Test
    void list_order_returns_without_order_id_sends_invalid_argument() {
        RecordingStreamObserver<ListOrderReturnsResponse> observer = new RecordingStreamObserver<>();

        service.listOrderReturns(ListOrderReturnsRequest.getDefaultInstance(), observer);

        assertOnlyError(observer, Status.Code.INVALID_ARGUMENT);
        then(listOrderReturnsHandler).shouldHaveNoInteractions();
    }

    /** Si falla a mitad de la lista no se manda una lista a medias: solo el error. */
    @Test
    void list_order_returns_failing_midway_sends_only_internal() {
        given(listOrderReturnsHandler.handle(any())).willReturn(Flux.concat(
                Flux.just(view(RETURN_ID, "order-1001")),
                Flux.error(new IllegalStateException("cursor de MongoDB cerrado"))));
        RecordingStreamObserver<ListOrderReturnsResponse> observer = new RecordingStreamObserver<>();

        service.listOrderReturns(listRequest("order-1001"), observer);

        assertOnlyError(observer, Status.Code.INTERNAL);
        assertThat(statusOf(observer.errors.getFirst()).getDescription()).doesNotContain("MongoDB");
    }
}
