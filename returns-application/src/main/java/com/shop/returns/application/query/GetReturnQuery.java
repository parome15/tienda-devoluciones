package com.shop.returns.application.query;

import com.shop.returns.domain.model.ReturnId;
import java.util.Objects;

/** Datos de entrada de la consulta "ver una devolución". */
public record GetReturnQuery(ReturnId returnId) {

    public GetReturnQuery {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
    }
}
