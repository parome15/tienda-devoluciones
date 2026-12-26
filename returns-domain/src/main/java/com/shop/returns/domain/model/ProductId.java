package com.shop.returns.domain.model;

import java.util.Objects;

/** Identificador de un producto (por ejemplo, su SKU). */
public record ProductId(String value) {

    public ProductId {
        Objects.requireNonNull(value, "El id del producto es obligatorio");
        if (value.isBlank()) {
            throw new IllegalArgumentException("El id del producto no puede estar vacío");
        }
    }

    @Override
    public String toString() {
        return value;
    }
}
