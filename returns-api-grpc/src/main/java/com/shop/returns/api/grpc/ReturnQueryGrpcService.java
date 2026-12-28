package com.shop.returns.api.grpc;

import com.shop.returns.api.grpc.generated.GetReturnRequest;
import com.shop.returns.api.grpc.generated.ListOrderReturnsRequest;
import com.shop.returns.api.grpc.generated.ListOrderReturnsResponse;
import com.shop.returns.api.grpc.generated.ReturnQueryServiceGrpc;
import com.shop.returns.api.grpc.generated.ReturnResponse;
import com.shop.returns.application.query.GetReturnQueryHandler;
import com.shop.returns.application.query.ListOrderReturnsQueryHandler;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.grpc.server.service.GrpcService;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;

/**
 * Servicio gRPC de consulta de devoluciones: implementa la base que genera protoc a partir de
 * {@code returns.proto} (contract-first). Es un <b>segundo adaptador de entrada</b> al lado de la
 * API REST, que usa los mismos {@code QueryHandler} sin tocar la capa de aplicación.
 *
 * <p><b>Puente entre Reactor y gRPC, sin {@code .block()}.</b> Los handlers devuelven un
 * {@code Mono}/{@code Flux}, pero gRPC responde por un {@link StreamObserver}. Aquí nos
 * <b>suscribimos</b> al {@code Mono} (es el único sitio donde la suscripción es nuestra, igual que
 * en WebFlux la hace el framework): en el éxito {@code onNext} y {@code onCompleted}; en el fallo
 * solo {@code onError} con el {@link Status} de {@link ReturnGrpcErrorMapper}. El método vuelve
 * enseguida y la respuesta sale cuando llega el resultado de MongoDB, sin ocupar el hilo.
 *
 * <p><b>Cancelación:</b> si el cliente cancela (o vence su <i>deadline</i>), se cancela la
 * suscripción, para no seguir consultando MongoDB para nadie.
 */
@Slf4j
@GrpcService
@RequiredArgsConstructor
public class ReturnQueryGrpcService extends ReturnQueryServiceGrpc.ReturnQueryServiceImplBase {

    private final GetReturnQueryHandler getReturnHandler;
    private final ListOrderReturnsQueryHandler listOrderReturnsHandler;
    private final ReturnGrpcMapper mapper;
    private final ReturnGrpcErrorMapper errorMapper;

    @Override
    public void getReturn(GetReturnRequest request, StreamObserver<ReturnResponse> responseObserver) {
        respond("GetReturn",
                Mono.fromCallable(() -> mapper.toGetQuery(request.getReturnId()))
                        .flatMap(getReturnHandler::handle)
                        .map(mapper::toResponse),
                responseObserver);
    }

    /**
     * La lista se reúne entera ({@code collectList()}) antes de responder: es un RPC unario, con
     * un solo mensaje de respuesta. Sin devoluciones, la lista va vacía.
     */
    @Override
    public void listOrderReturns(
            ListOrderReturnsRequest request, StreamObserver<ListOrderReturnsResponse> responseObserver) {
        respond("ListOrderReturns",
                Mono.fromCallable(() -> mapper.toListOrderReturnsQuery(request.getOrderId()))
                        .flatMap(query -> listOrderReturnsHandler.handle(query).map(mapper::toResponse).collectList())
                        .map(returns -> ListOrderReturnsResponse.newBuilder().addAllReturns(returns).build()),
                responseObserver);
    }

    /**
     * Se suscribe al {@code Mono} y responde por el {@code StreamObserver}.
     *
     * <p>El manejador de cancelación se registra <b>antes</b> de suscribirse, con un
     * {@link Disposable.Swap}: si la cancelación llegara antes de tener la suscripción, el
     * {@code Swap} ya está cancelado y cancela la suscripción en cuanto se le da.
     *
     * <p>Un {@code Mono} vacío dejaría al cliente esperando para siempre; no debería pasar (los
     * dos handlers dan un valor o un error), pero por si acaso se trata como un error interno.
     */
    private <T> void respond(String method, Mono<T> result, StreamObserver<T> responseObserver) {
        Disposable.Swap subscription = Disposables.swap();
        if (responseObserver instanceof ServerCallStreamObserver<T> serverObserver) {
            serverObserver.setOnCancelHandler(subscription::dispose);
        }
        subscription.update(result
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("La consulta " + method + " no ha dado resultado")))
                .subscribe(
                        value -> {
                            responseObserver.onNext(value);
                            responseObserver.onCompleted();
                        },
                        error -> responseObserver.onError(toStatusException(method, error))));
    }

    private Throwable toStatusException(String method, Throwable error) {
        Status status = errorMapper.toStatus(error);
        if (status.getCode() == Status.Code.INTERNAL) {
            log.error("Error inesperado en la llamada gRPC {}", method, error);
        }
        return status.asRuntimeException();
    }
}
