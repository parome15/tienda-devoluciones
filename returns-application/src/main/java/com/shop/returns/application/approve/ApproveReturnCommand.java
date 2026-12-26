package com.shop.returns.application.approve;

import com.shop.returns.domain.model.ReturnId;
import java.util.Objects;

/** Datos de entrada del caso de uso "aprobar una devolución". */
public record ApproveReturnCommand(ReturnId returnId) {

    public ApproveReturnCommand {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
    }
}
