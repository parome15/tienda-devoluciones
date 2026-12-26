package com.shop.returns.domain.model;

import java.util.Objects;
import java.util.UUID;

/** Identificador de una devolución. Lo genera este servicio, con un UUID aleatorio. */
public record ReturnId(UUID value) {

    public ReturnId {
        Objects.requireNonNull(value, "El id de la devolución es obligatorio");
    }

    public static ReturnId newId() {
        return new ReturnId(UUID.randomUUID());
    }

    /** Reconstruye el id a partir de su texto (por ejemplo, al leerlo de la base de datos). */
    public static ReturnId of(String value) {
        Objects.requireNonNull(value, "El id de la devolución es obligatorio");
        return new ReturnId(UUID.fromString(value));
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
