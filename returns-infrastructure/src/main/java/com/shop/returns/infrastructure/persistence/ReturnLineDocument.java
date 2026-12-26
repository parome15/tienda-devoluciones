package com.shop.returns.infrastructure.persistence;

/** Línea de devolución embebida en {@link ReturnDocument}. */
public record ReturnLineDocument(String productId, int quantity, String reason) {
}
