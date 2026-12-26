package com.shop.returns.infrastructure.persistence;

/** Línea de pedido embebida en {@link OrderDocument}. */
public record OrderLineDocument(
        String productId,
        String name,
        String category,
        int quantity,
        MoneyDocument unitPrice) {
}
