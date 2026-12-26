package com.shop.returns.application.reject;

import com.shop.returns.domain.model.ReturnId;
import java.util.Objects;

/**
 * Datos de entrada del caso de uso "rechazar una devolución".
 *
 * <p>El motivo lo valida el dominio ({@code ReturnRequest.reject}): no en blanco y de como
 * mucho 500 caracteres. La API ya lo para antes con un 400.
 */
public record RejectReturnCommand(ReturnId returnId, String reason) {

    public RejectReturnCommand {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
    }
}
