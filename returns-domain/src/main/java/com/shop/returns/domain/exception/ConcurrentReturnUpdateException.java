package com.shop.returns.domain.exception;

import com.shop.returns.domain.model.ReturnId;

/**
 * A3: otro proceso ha guardado la devolución entre que la leímos y la guardamos
 * (bloqueo optimista). Lleva como causa la excepción original de la persistencia.
 */
public class ConcurrentReturnUpdateException extends DomainException {

    private final transient ReturnId returnId;

    public ConcurrentReturnUpdateException(ReturnId returnId, Throwable cause) {
        super("Otra petición ha modificado la devolución %s; vuelve a consultarla".formatted(returnId), cause);
        this.returnId = returnId;
    }

    public ReturnId returnId() {
        return returnId;
    }
}
