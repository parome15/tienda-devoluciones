package com.shop.returns.application.refund;

import com.shop.returns.domain.model.ReturnId;
import java.util.Objects;

/** Datos de entrada del caso de uso "reembolsar una devolución". */
public record RefundReturnCommand(ReturnId returnId) {

    public RefundReturnCommand {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
    }
}
