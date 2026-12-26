package com.shop.returns.domain.exception;

/** Base de las excepciones de dominio: una regla del negocio que no se cumple. */
public abstract class DomainException extends RuntimeException {

    protected DomainException(String message) {
        super(message);
    }
}
