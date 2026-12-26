package com.shop.returns.domain.port;

import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Port de salida del lado de comandos: dónde se guardan y se leen para cambiarlas las devoluciones. */
public interface ReturnRepositoryPort {

    /**
     * Guarda la devolución. Si ya existe, su {@code version} debe ser la guardada (bloqueo
     * optimista); si otro proceso la ha cambiado entre medias, el {@code Mono} falla con
     * {@link ConcurrentReturnUpdateException}.
     */
    Mono<ReturnRequest> save(ReturnRequest returnRequest);

    /** La devolución, o un {@code Mono} vacío si no existe. */
    Mono<ReturnRequest> findById(ReturnId id);

    /** Todas las devoluciones de un pedido, en cualquier estado. */
    Flux<ReturnRequest> findByOrderId(OrderId orderId);
}
