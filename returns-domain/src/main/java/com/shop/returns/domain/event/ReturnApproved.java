package com.shop.returns.domain.event;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import java.time.Instant;
import java.util.Objects;

/** El equipo de soporte ha aprobado una devolución y se ha guardado en {@code APPROVED}. */
public record ReturnApproved(ReturnId returnId, OrderId orderId, Money refundAmount, Instant occurredAt)
        implements ReturnEvent {

    public ReturnApproved {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
        Objects.requireNonNull(orderId, "El id del pedido es obligatorio");
        Objects.requireNonNull(refundAmount, "El importe es obligatorio");
        Objects.requireNonNull(occurredAt, "La fecha del evento es obligatoria");
    }

    public static ReturnApproved of(ReturnRequest returnRequest, Instant occurredAt) {
        return new ReturnApproved(
                returnRequest.id(), returnRequest.orderId(), returnRequest.refundAmount(), occurredAt);
    }
}
