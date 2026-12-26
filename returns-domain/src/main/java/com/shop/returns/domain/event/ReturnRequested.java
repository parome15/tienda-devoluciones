package com.shop.returns.domain.event;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import java.time.Instant;
import java.util.Objects;

/** Un cliente ha solicitado una devolución y se ha guardado en {@code REQUESTED}. */
public record ReturnRequested(ReturnId returnId, OrderId orderId, Money refundAmount, Instant occurredAt)
        implements ReturnEvent {

    public ReturnRequested {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
        Objects.requireNonNull(orderId, "El id del pedido es obligatorio");
        Objects.requireNonNull(refundAmount, "El importe es obligatorio");
        Objects.requireNonNull(occurredAt, "La fecha del evento es obligatoria");
    }

    public static ReturnRequested of(ReturnRequest returnRequest, Instant occurredAt) {
        return new ReturnRequested(
                returnRequest.id(), returnRequest.orderId(), returnRequest.refundAmount(), occurredAt);
    }
}
