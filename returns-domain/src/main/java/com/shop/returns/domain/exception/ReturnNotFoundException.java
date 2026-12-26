package com.shop.returns.domain.exception;

import com.shop.returns.domain.model.ReturnId;

/** A1: la devolución no existe en este servicio. */
public class ReturnNotFoundException extends DomainException {

    private final transient ReturnId returnId;

    public ReturnNotFoundException(ReturnId returnId) {
        super("No existe la devolución " + returnId);
        this.returnId = returnId;
    }

    public ReturnId returnId() {
        return returnId;
    }
}
