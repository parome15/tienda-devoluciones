package com.shop.returns.api.rest;

import com.shop.returns.api.rest.generated.api.OrdersApi;
import com.shop.returns.api.rest.generated.model.ReturnResponse;
import com.shop.returns.application.query.ListOrderReturnsQueryHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Controlador REST de las consultas por pedido. Implementa {@link OrdersApi}, generada a partir
 * del tag {@code Orders} de {@code returns-api.yaml}.
 *
 * <p>Siempre responde 200: si el pedido no tiene devoluciones, o no existe, la lista va vacía.
 */
@RestController
@RequiredArgsConstructor
public class OrderReturnsController implements OrdersApi {

    private final ListOrderReturnsQueryHandler listOrderReturnsHandler;
    private final ReturnRestMapper mapper;

    /**
     * Un id en blanco (por ejemplo, {@code /orders/%20/returns}) no puede ser un pedido: se
     * responde como a un pedido que no existe, con la lista vacía, en vez de dejar que el
     * constructor de {@code OrderId} falle y acabe en un 500.
     *
     * <p>La lista se reúne entera ({@code collectList()}) antes de construir la respuesta (spec
     * §6): si un documento no se puede leer, el error llega al {@code @ExceptionHandler} antes de
     * mandar la cabecera y el cliente recibe un 500 con Problem Details, no un 200 con el JSON
     * cortado. Sin paginación no hace falta streaming: un pedido tiene pocas devoluciones.
     */
    @Override
    public Mono<ResponseEntity<Flux<ReturnResponse>>> listOrderReturns(String orderId, ServerWebExchange exchange) {
        if (orderId.isBlank()) {
            return Mono.just(ResponseEntity.ok(Flux.empty()));
        }
        return Mono.fromCallable(() -> mapper.toListOrderReturnsQuery(orderId))
                .flatMap(query -> listOrderReturnsHandler.handle(query).map(mapper::toResponse).collectList())
                .map(responses -> ResponseEntity.ok(Flux.fromIterable(responses)));
    }
}
