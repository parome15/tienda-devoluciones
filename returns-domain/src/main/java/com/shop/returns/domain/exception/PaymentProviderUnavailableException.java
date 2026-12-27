package com.shop.returns.domain.exception;

import com.shop.returns.domain.model.ReturnId;

/**
 * F6: el proveedor de pagos no ha podido hacer el reembolso (no responde bien tras los
 * reintentos, el circuito está abierto o su respuesta no es válida). La devolución sigue en
 * {@code APPROVED} y se puede reintentar más tarde. Lleva como causa el error original.
 */
public class PaymentProviderUnavailableException extends DomainException {

    private final transient ReturnId returnId;

    public PaymentProviderUnavailableException(ReturnId returnId, Throwable cause) {
        super("El proveedor de pagos no ha podido reembolsar la devolución %s; reinténtalo más tarde"
                .formatted(returnId), cause);
        this.returnId = returnId;
    }

    public ReturnId returnId() {
        return returnId;
    }
}
