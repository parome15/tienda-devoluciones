package com.shop.returns.api.rest;

import com.shop.returns.api.rest.generated.api.ReturnsApi;
import com.shop.returns.api.rest.generated.model.RequestReturnRequest;
import com.shop.returns.api.rest.generated.model.ReturnResponse;
import com.shop.returns.application.request.RequestReturnCommandHandler;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Controlador REST de devoluciones. Implementa la interfaz {@link ReturnsApi} que genera
 * openapi-generator a partir de {@code returns-api.yaml} (contract-first): la ruta, los
 * {@code @RequestBody} y el {@code @Valid} vienen de la interfaz.
 *
 * <p>Los errores no se tratan aquí: los traduce a Problem Details {@link ApiExceptionHandler}.
 */
@RestController
@RequiredArgsConstructor
public class ReturnController implements ReturnsApi {

    private final RequestReturnCommandHandler requestReturnHandler;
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
}
