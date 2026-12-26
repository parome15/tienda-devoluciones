package com.shop.returns.domain.port;

import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Port de salida del lado de lectura (CQRS): <b>solo lecturas</b>. No tiene {@code save},
 * así que un caso de uso de consulta no puede escribir aunque quiera.
 */
public interface ReturnQueryPort {

    /** La devolución, o un {@code Mono} vacío si no existe. */
    Mono<ReturnRequest> findById(ReturnId id);

    /**
     * Las devoluciones de un pedido, ordenadas por {@code requestedAt} ascendente y, si
     * empatan, por {@code id}, para que la lista salga siempre en el mismo orden.
     * Vacío si el pedido no tiene devoluciones o no existe.
     */
    Flux<ReturnRequest> findByOrderId(OrderId orderId);
}
