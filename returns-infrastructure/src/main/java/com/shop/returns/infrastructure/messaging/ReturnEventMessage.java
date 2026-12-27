package com.shop.returns.infrastructure.messaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.shop.returns.domain.event.ReturnApproved;
import com.shop.returns.domain.event.ReturnEvent;
import com.shop.returns.domain.event.ReturnRefunded;
import com.shop.returns.domain.event.ReturnRejected;
import com.shop.returns.domain.event.ReturnRequested;
import com.shop.returns.domain.model.Money;

/**
 * El mensaje JSON que se escribe en el topic {@code returns.events}. Es el contrato con otros
 * servicios, por eso está separado de los eventos de dominio: el dominio puede cambiar sin
 * romper a quien lea el topic.
 *
 * <p>Todos los campos son texto ya formateado (el importe como {@code "59.90"} y la fecha en
 * ISO-8601, {@code "2026-12-27T10:15:30Z"}), así el JSON no depende de cómo esté configurado el
 * conversor. Los campos que no aplican a un evento quedan a {@code null} y no se escriben.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReturnEventMessage(
        String eventType,
        String returnId,
        String orderId,
        String refundAmount,
        String currency,
        String paymentMethod,
        String refundReference,
        String rejectionReason,
        String occurredAt) {

    /**
     * Convierte un evento de dominio en el mensaje. Es un {@code switch} con patrones sin
     * {@code default}: si mañana hay un quinto evento, esto no compila hasta que se trate.
     */
    public static ReturnEventMessage from(ReturnEvent event) {
        return switch (event) {
            case ReturnRequested requested -> withAmount("ReturnRequested", event,
                    requested.orderId().value(), requested.refundAmount());
            case ReturnApproved approved -> withAmount("ReturnApproved", event,
                    approved.orderId().value(), approved.refundAmount());
            case ReturnRejected rejected -> new ReturnEventMessage("ReturnRejected",
                    rejected.returnId().toString(), rejected.orderId().value(),
                    null, null, null, null, rejected.rejectionReason(), rejected.occurredAt().toString());
            case ReturnRefunded refunded -> new ReturnEventMessage("ReturnRefunded",
                    refunded.returnId().toString(), refunded.orderId().value(),
                    amount(refunded.refundAmount()), currency(refunded.refundAmount()),
                    refunded.paymentMethod().name(), refunded.refundReference(), null,
                    refunded.occurredAt().toString());
        };
    }

    private static ReturnEventMessage withAmount(String eventType, ReturnEvent event, String orderId, Money amount) {
        return new ReturnEventMessage(eventType, event.returnId().toString(), orderId,
                amount(amount), currency(amount), null, null, null, event.occurredAt().toString());
    }

    private static String amount(Money money) {
        return money.amount().toPlainString();
    }

    private static String currency(Money money) {
        return money.currency().getCurrencyCode();
    }
}
