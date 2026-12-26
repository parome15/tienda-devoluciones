package com.shop.returns.domain.exception;

import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnStatus;
import java.util.Objects;

/**
 * A2: se ha pedido un cambio de estado que no está permitido desde el estado actual
 * (por ejemplo, aprobar una devolución que ya está aprobada).
 */
public class InvalidReturnTransitionException extends DomainException {

    private final transient ReturnId returnId;
    private final ReturnStatus currentStatus;
    private final ReturnStatus targetStatus;

    public InvalidReturnTransitionException(ReturnId returnId, ReturnStatus currentStatus, ReturnStatus targetStatus) {
        super("La devolución %s está en %s y no se puede pasar a %s".formatted(returnId, currentStatus, targetStatus));
        this.returnId = Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
        this.currentStatus = Objects.requireNonNull(currentStatus, "El estado actual es obligatorio");
        this.targetStatus = Objects.requireNonNull(targetStatus, "El estado destino es obligatorio");
    }

    public ReturnId returnId() {
        return returnId;
    }

    /** El estado en el que está la devolución. */
    public ReturnStatus currentStatus() {
        return currentStatus;
    }

    /** El estado al que se quería pasar. */
    public ReturnStatus targetStatus() {
        return targetStatus;
    }
}
