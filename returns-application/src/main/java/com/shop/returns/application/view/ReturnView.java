package com.shop.returns.application.view;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;

/** Lo que el caso de uso devuelve hacia fuera: una foto de la devolución, sin la versión interna. */
public record ReturnView(
        ReturnId id,
        OrderId orderId,
        ReturnStatus status,
        List<ReturnLine> lines,
        Money refundAmount,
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
                returnRequest.requestedAt());
    }
}
