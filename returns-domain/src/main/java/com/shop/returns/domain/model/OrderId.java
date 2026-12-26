package com.shop.returns.domain.model;

import java.util.Objects;

/** Identificador de un pedido. Lo asigna el servicio de pedidos, por eso es texto. */
public record OrderId(String value) {

    public OrderId {
        Objects.requireNonNull(value, "El id del pedido es obligatorio");
        if (value.isBlank()) {
            throw new IllegalArgumentException("El id del pedido no puede estar vacío");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
