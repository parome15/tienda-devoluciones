package com.shop.returns.domain.event;

import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import java.time.Instant;
import java.util.Objects;

/** El equipo de soporte ha rechazado una devolución, con un motivo, y se ha guardado en {@code REJECTED}. */
public record ReturnRejected(ReturnId returnId, OrderId orderId, String rejectionReason, Instant occurredAt)
        implements ReturnEvent {

    public ReturnRejected {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
        Objects.requireNonNull(orderId, "El id del pedido es obligatorio");
        Objects.requireNonNull(rejectionReason, "El motivo del rechazo es obligatorio");
        Objects.requireNonNull(occurredAt, "La fecha del evento es obligatoria");
    }

    public static ReturnRejected of(ReturnRequest returnRequest, Instant occurredAt) {
        return new ReturnRejected(
                returnRequest.id(), returnRequest.orderId(), returnRequest.rejectionReason(), occurredAt);
    }
}
