package com.shop.returns.application.refund;

import static com.shop.returns.application.request.TestData.NOW;
import static com.shop.returns.application.request.TestData.ORDER_ID;
import static com.shop.returns.application.request.TestData.TSHIRT;
import static com.shop.returns.application.request.TestData.defaultLines;
import static com.shop.returns.application.request.TestData.line;
import static com.shop.returns.application.request.TestData.receiptFor;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.util.List;

/** Datos de prueba del reembolso. */
public final class RefundTestData {

    private RefundTestData() {
    }

    /** El pedido entregado de la devolución, pagado con el método que se pida. */
    public static Order orderPaidWith(PaymentMethod method) {
        return new Order(ORDER_ID, "customer-1", defaultLines(), OrderStatus.DELIVERED,
                NOW.minusSeconds(5 * 24 * 3600), method, 0L);
    }

    /** Una devolución guardada (versión 3) con el estado y el importe que se pidan. */
    public static ReturnRequest storedReturn(ReturnStatus status, Money amount) {
        return new ReturnRequest(ReturnId.newId(), ORDER_ID, List.of(line(TSHIRT, 2)), status, amount,
                status == ReturnStatus.REJECTED ? "Producto usado" : null, receiptFor(status),
                NOW.minusSeconds(3600), 3L);
    }
}
