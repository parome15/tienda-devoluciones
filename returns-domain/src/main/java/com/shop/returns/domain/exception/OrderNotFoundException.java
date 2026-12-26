package com.shop.returns.domain.exception;

import com.shop.returns.domain.model.OrderId;

/** R1: el pedido no existe en este servicio. */
public class OrderNotFoundException extends DomainException {

    private final transient OrderId orderId;

    public OrderNotFoundException(OrderId orderId) {
        super("No existe el pedido " + orderId);
        this.orderId = orderId;
    }

    public OrderId orderId() {
        return orderId;
    }
}
