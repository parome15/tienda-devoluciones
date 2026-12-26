package com.shop.returns.domain.model;

import java.util.Objects;

/** Una línea de un pedido: qué producto, de qué categoría, cuántas unidades y a qué precio. */
public record OrderLine(ProductId productId, String name, String category, int quantity, Money unitPrice) {

    public OrderLine {
        Objects.requireNonNull(productId, "El producto de la línea es obligatorio");
        Objects.requireNonNull(name, "El nombre del producto es obligatorio");
        Objects.requireNonNull(category, "La categoría del producto es obligatoria");
        Objects.requireNonNull(unitPrice, "El precio unitario es obligatorio");
        if (name.isBlank()) {
            throw new IllegalArgumentException("El nombre del producto no puede estar vacío");
        }
        if (category.isBlank()) {
            throw new IllegalArgumentException("La categoría del producto no puede estar vacía");
        }
        if (quantity < 1) {
            throw new IllegalArgumentException("La cantidad de una línea de pedido debe ser al menos 1: " + quantity);
        }
    }
}
