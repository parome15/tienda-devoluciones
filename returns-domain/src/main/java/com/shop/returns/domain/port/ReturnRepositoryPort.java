package com.shop.returns.domain.port;

import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnRequest;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Port de salida: dónde se guardan las devoluciones. */
public interface ReturnRepositoryPort {

    Mono<ReturnRequest> save(ReturnRequest returnRequest);

    /** Todas las devoluciones de un pedido, en cualquier estado. */
    Flux<ReturnRequest> findByOrderId(OrderId orderId);
}
