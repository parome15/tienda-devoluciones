package com.shop.returns.domain.model;

/** Estado de un pedido. Solo se puede devolver lo que está entregado. */
public enum OrderStatus {
    CREATED,
    DELIVERED
}
