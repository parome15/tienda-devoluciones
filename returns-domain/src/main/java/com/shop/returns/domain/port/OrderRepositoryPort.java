package com.shop.returns.domain.port;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import reactor.core.publisher.Mono;

/** Port de salida: dónde se guardan las copias de los pedidos. */
public interface OrderRepositoryPort {

    /** El pedido, o un {@code Mono} vacío si no existe. */
    Mono<Order> findById(OrderId id);

    /** Guarda el pedido. Si ya existe, su {@code version} debe ser la guardada (bloqueo optimista). */
    Mono<Order> save(Order order);
}
