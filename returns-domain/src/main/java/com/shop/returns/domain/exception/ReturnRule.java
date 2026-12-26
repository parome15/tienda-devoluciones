package com.shop.returns.domain.exception;

/** Códigos de las reglas de devolución R2–R6. Viajan al cliente en la propiedad {@code rule} del 422. */
public enum ReturnRule {
    /** R2: el pedido no está entregado. */
    ORDER_NOT_DELIVERED,
    /** R3: han pasado más de 30 días desde la entrega. */
    RETURN_WINDOW_EXPIRED,
    /** R4: algún producto es de una categoría que no se puede devolver. */
    EXCLUDED_CATEGORY,
    /** R5: algún producto no está en el pedido. */
    PRODUCT_NOT_IN_ORDER,
    /** R6: se piden más unidades de las que quedan por devolver. */
    QUANTITY_EXCEEDED
}
