package com.shop.returns.domain.model;

import java.util.Objects;

/** Una línea de una devolución: qué producto, cuántas unidades y por qué. */
public record ReturnLine(ProductId productId, int quantity, ReturnReason reason) {

    public ReturnLine {
        Objects.requireNonNull(productId, "El producto de la línea es obligatorio");
        Objects.requireNonNull(reason, "El motivo de la devolución es obligatorio");
        if (quantity < 1) {
            throw new IllegalArgumentException("La cantidad a devolver debe ser al menos 1: " + quantity);
        }
    }
}
