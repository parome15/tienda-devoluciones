package com.shop.returns.domain.event;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import java.time.Instant;
import java.util.Objects;

/** Se ha devuelto el dinero de una devolución aprobada y se ha guardado en {@code REFUNDED}. */
public record ReturnRefunded(
        ReturnId returnId,
        OrderId orderId,
        Money refundAmount,
        PaymentMethod paymentMethod,
        String refundReference,
        Instant occurredAt) implements ReturnEvent {

    public ReturnRefunded {
        Objects.requireNonNull(returnId, "El id de la devolución es obligatorio");
        Objects.requireNonNull(orderId, "El id del pedido es obligatorio");
        Objects.requireNonNull(refundAmount, "El importe es obligatorio");
        Objects.requireNonNull(paymentMethod, "El método de pago es obligatorio");
        Objects.requireNonNull(refundReference, "La referencia del reembolso es obligatoria");
        Objects.requireNonNull(occurredAt, "La fecha del evento es obligatoria");
    }

    /**
     * El evento de una devolución ya reembolsada: el método y la referencia salen de su justificante.
     *
     * @throws IllegalArgumentException si la devolución no tiene justificante (no está en {@code REFUNDED})
     */
    public static ReturnRefunded of(ReturnRequest returnRequest, Instant occurredAt) {
        if (returnRequest.refund() == null) {
            throw new IllegalArgumentException(
                    "La devolución " + returnRequest.id() + " no está reembolsada: no tiene justificante");
        }
        return new ReturnRefunded(
                returnRequest.id(),
                returnRequest.orderId(),
                returnRequest.refundAmount(),
                returnRequest.refund().method(),
                returnRequest.refund().reference(),
                occurredAt);
    }
}
