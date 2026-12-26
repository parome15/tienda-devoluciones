package com.shop.returns.application.query;

import com.shop.returns.domain.model.OrderId;
import java.util.Objects;

/** Datos de entrada de la consulta "devoluciones de un pedido". */
public record ListOrderReturnsQuery(OrderId orderId) {

    public ListOrderReturnsQuery {
        Objects.requireNonNull(orderId, "El id del pedido es obligatorio");
    }
}
