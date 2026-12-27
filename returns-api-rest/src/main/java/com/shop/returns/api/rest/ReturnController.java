package com.shop.returns.api.rest;

import com.shop.returns.api.rest.generated.api.ReturnsApi;
import com.shop.returns.api.rest.generated.model.RejectReturnRequest;
import com.shop.returns.api.rest.generated.model.RequestReturnRequest;
import com.shop.returns.api.rest.generated.model.ReturnResponse;
import com.shop.returns.application.approve.ApproveReturnCommandHandler;
import com.shop.returns.application.query.GetReturnQueryHandler;
import com.shop.returns.application.refund.RefundReturnCommandHandler;
import com.shop.returns.application.reject.RejectReturnCommandHandler;
import com.shop.returns.application.request.RequestReturnCommandHandler;
import java.net.URI;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Controlador REST de devoluciones. Implementa la interfaz {@link ReturnsApi} que genera
 * openapi-generator a partir de {@code returns-api.yaml} (contract-first): la ruta, los
 * {@code @RequestBody}, el {@code @Valid} y la conversión del id a {@link UUID} vienen de la interfaz.
 *
 * <p>Usa handlers de comandos (solicitar, aprobar, rechazar, reembolsar) y de consultas (ver una
 * devolución): en CQRS se separan los casos de uso, no los controladores.
 *
 * <p>Los errores no se tratan aquí: los traduce a Problem Details {@link ApiExceptionHandler}.
 */
@RestController
@RequiredArgsConstructor
public class ReturnController implements ReturnsApi {

    private final RequestReturnCommandHandler requestReturnHandler;
    private final ApproveReturnCommandHandler approveReturnHandler;
    private final RejectReturnCommandHandler rejectReturnHandler;
    private final RefundReturnCommandHandler refundReturnHandler;
    private final GetReturnQueryHandler getReturnHandler;
    private final ReturnRestMapper mapper;

    @Override
    public Mono<ResponseEntity<ReturnResponse>> requestReturn(
            Mono<RequestReturnRequest> requestReturnRequest, ServerWebExchange exchange) {
        return requestReturnRequest
                .map(mapper::toCommand)
                .flatMap(requestReturnHandler::handle)
                .map(view -> ResponseEntity
                        .created(URI.create("/returns/" + view.id()))
                        .body(mapper.toResponse(view)));
    }

    @Override
    public Mono<ResponseEntity<ReturnResponse>> approveReturn(UUID returnId, ServerWebExchange exchange) {
        return Mono.fromCallable(() -> mapper.toApproveCommand(returnId))
                .flatMap(approveReturnHandler::handle)
                .map(view -> ResponseEntity.ok(mapper.toResponse(view)));
    }

    @Override
    public Mono<ResponseEntity<ReturnResponse>> rejectReturn(
            UUID returnId, Mono<RejectReturnRequest> rejectReturnRequest, ServerWebExchange exchange) {
        return rejectReturnRequest
                .map(request -> mapper.toRejectCommand(returnId, request))
                .flatMap(rejectReturnHandler::handle)
                .map(view -> ResponseEntity.ok(mapper.toResponse(view)));
    }

    @Override
    public Mono<ResponseEntity<ReturnResponse>> refundReturn(UUID returnId, ServerWebExchange exchange) {
        return Mono.fromCallable(() -> mapper.toRefundCommand(returnId))
                .flatMap(refundReturnHandler::handle)
                .map(view -> ResponseEntity.ok(mapper.toResponse(view)));
    }

    @Override
    public Mono<ResponseEntity<ReturnResponse>> getReturn(UUID returnId, ServerWebExchange exchange) {
        return Mono.fromCallable(() -> mapper.toGetQuery(returnId))
                .flatMap(getReturnHandler::handle)
                .map(view -> ResponseEntity.ok(mapper.toResponse(view)));
    }
}
