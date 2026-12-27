package com.shop.returns.infrastructure.payment;

/**
 * El proveedor de pagos ha respondido 200 pero sin lo que esperamos (cuerpo vacío o sin
 * {@code refundId}). No se reintenta: repetir la llamada daría lo mismo. Al final se traduce a
 * {@code PaymentProviderUnavailableException}, con esta como causa.
 */
public class InvalidPaymentProviderResponseException extends RuntimeException {

    public InvalidPaymentProviderResponseException(String message) {
        super(message);
    }
}
