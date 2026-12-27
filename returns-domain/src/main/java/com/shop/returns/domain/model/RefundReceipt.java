package com.shop.returns.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Justificante de un reembolso: por qué camino se ha devuelto el dinero, con qué referencia y cuándo.
 *
 * @param method     método de pago por el que se ha reembolsado (el mismo con el que pagó el cliente)
 * @param reference  para tarjeta, el id que devuelve el proveedor de pagos; para tarjeta regalo y
 *                   monedero, {@code GIFT_CARD-<returnId>} y {@code WALLET-<returnId>}. Obligatoria,
 *                   no en blanco y de como mucho 100 caracteres: el proveedor es externo y no nos
 *                   fiamos de lo que mande
 * @param refundedAt cuándo se ha hecho el reembolso
 */
public record RefundReceipt(PaymentMethod method, String reference, Instant refundedAt) {

    /** Longitud máxima de la referencia del reembolso. */
    public static final int MAX_REFERENCE_LENGTH = 100;

    public RefundReceipt {
        Objects.requireNonNull(method, "El método de pago del reembolso es obligatorio");
        Objects.requireNonNull(reference, "La referencia del reembolso es obligatoria");
        Objects.requireNonNull(refundedAt, "La fecha del reembolso es obligatoria");
        if (reference.isBlank()) {
            throw new IllegalArgumentException("La referencia del reembolso no puede estar en blanco");
        }
        if (reference.length() > MAX_REFERENCE_LENGTH) {
            throw new IllegalArgumentException(
                    "La referencia del reembolso no puede tener más de %d caracteres".formatted(MAX_REFERENCE_LENGTH));
        }
    }
}
