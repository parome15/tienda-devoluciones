package com.shop.returns.domain.exception;

/** Base de las excepciones de dominio: una regla del negocio que no se cumple. */
public abstract class DomainException extends RuntimeException {

    protected DomainException(String message) {
        super(message);
    }

    /**
     * Para cuando la excepción de dominio traduce otra de más abajo (por ejemplo, de Spring Data):
     * se guarda la original como causa para no perder la traza al investigar un error.
     */
    protected DomainException(String message, Throwable cause) {
        super(message, cause);
    }
}
