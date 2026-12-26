package com.shop.returns.domain.model;

/**
 * Estados de una devolución: {@code REQUESTED → APPROVED | REJECTED} y {@code APPROVED → REFUNDED}.
 * Las transiciones están en {@link ReturnRequest}; {@code APPROVED → REFUNDED} llega en la etapa 3.
 * {@code REJECTED} y {@code REFUNDED} son estados finales.
 */
public enum ReturnStatus {
    REQUESTED,
    APPROVED,
    REJECTED,
    REFUNDED;

    /**
     * Si las unidades de una devolución en este estado ya están "gastadas" (regla R6).
     * Una devolución rechazada no cuenta: el cliente puede volver a pedir esas unidades.
     */
    public boolean consumesReturnableQuantity() {
        return this != REJECTED;
    }
}
