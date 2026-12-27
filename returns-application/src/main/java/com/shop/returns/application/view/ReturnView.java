package com.shop.returns.application.view;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;

/**
 * Lo que los casos de uso devuelven hacia fuera: una foto de la devolución, sin la versión interna.
 *
 * @param rejectionReason motivo del rechazo; {@code null} si no está rechazada
 * @param refund          justificante del reembolso; {@code null} si no está reembolsada
 */
public record ReturnView(
        ReturnId id,
        OrderId orderId,
        ReturnStatus status,
        List<ReturnLine> lines,
        Money refundAmount,
        String rejectionReason,
        RefundReceipt refund,
        Instant requestedAt) {

    public ReturnView {
        lines = List.copyOf(lines);
    }

    public static ReturnView from(ReturnRequest returnRequest) {
        return new ReturnView(
                returnRequest.id(),
                returnRequest.orderId(),
                returnRequest.status(),
                returnRequest.lines(),
                returnRequest.refundAmount(),
                returnRequest.rejectionReason(),
                returnRequest.refund(),
                returnRequest.requestedAt());
    }
}
