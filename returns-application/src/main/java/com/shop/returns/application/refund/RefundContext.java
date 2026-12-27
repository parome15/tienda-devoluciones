package com.shop.returns.application.refund;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnRequest;
import java.util.Objects;

/**
 * Lo que va pasando de un paso a otro del pipeline de reembolso. Es inmutable: cada paso
 * devuelve un contexto nuevo con lo que ha cambiado.
 *
 * @param returnRequest la devolución (la leída y, después de {@code MarkRefundedStep}, la guardada)
 * @param order         el pedido de la devolución (de él sale el método de pago)
 * @param receipt       el justificante del reembolso; {@code null} hasta que lo crea {@code ExecuteRefundStep}
 */
public record RefundContext(ReturnRequest returnRequest, Order order, RefundReceipt receipt) {

    public RefundContext {
        Objects.requireNonNull(returnRequest, "La devolución es obligatoria");
        Objects.requireNonNull(order, "El pedido es obligatorio");
    }

    /** El contexto con el que empieza el pipeline: todavía sin justificante. */
    public static RefundContext start(ReturnRequest returnRequest, Order order) {
        return new RefundContext(returnRequest, order, null);
    }

    public RefundContext withReceipt(RefundReceipt newReceipt) {
        return new RefundContext(returnRequest, order, Objects.requireNonNull(newReceipt, "El justificante es obligatorio"));
    }

    public RefundContext withReturnRequest(ReturnRequest newReturnRequest) {
        return new RefundContext(newReturnRequest, order, receipt);
    }
}
