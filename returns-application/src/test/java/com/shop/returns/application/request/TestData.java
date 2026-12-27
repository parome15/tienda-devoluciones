package com.shop.returns.application.request;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

/** Datos de prueba compartidos por los tests de la capa de aplicación. */
public final class TestData {

    public static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    public static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    public static final OrderId ORDER_ID = new OrderId("order-1001");
    public static final ProductId SHOES = new ProductId("sku-shoes-42");
    public static final ProductId TSHIRT = new ProductId("sku-tshirt-m");
    public static final ProductId TOOTHBRUSH = new ProductId("sku-toothbrush");
    public static final ProductId UNKNOWN = new ProductId("sku-no-existe");

    private TestData() {
    }

    /** Zapatillas ×1 a 59,90 y camisetas ×3 a 9,99. */
    public static List<OrderLine> defaultLines() {
        return List.of(
                new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90")),
                new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99")));
    }

    public static Order deliveredAt(Instant deliveredAt) {
        return deliveredAt(deliveredAt, defaultLines());
    }

    public static Order deliveredAt(Instant deliveredAt, List<OrderLine> lines) {
        return new Order(ORDER_ID, "customer-1", lines, OrderStatus.DELIVERED, deliveredAt, PaymentMethod.CARD, 0L);
    }

    public static Order deliveredOrder() {
        return deliveredAt(NOW.minusSeconds(5 * 24 * 3600));
    }

    public static Order notDeliveredOrder() {
        return new Order(ORDER_ID, "customer-1", defaultLines(), OrderStatus.CREATED, null, PaymentMethod.CARD, 0L);
    }

    public static ReturnLine line(ProductId productId, int quantity) {
        return new ReturnLine(productId, quantity, ReturnReason.DAMAGED);
    }

    public static RequestReturnCommand command(ReturnLine... lines) {
        return new RequestReturnCommand(ORDER_ID, List.of(lines));
    }

    /** Una devolución guardada (con versión 3), en el estado que se pida: para aprobar, rechazar y consultar. */
    public static ReturnRequest storedReturn(ReturnStatus status) {
        return new ReturnRequest(ReturnId.newId(), ORDER_ID, List.of(line(TSHIRT, 2)), status, Money.euros("19.98"),
                status == ReturnStatus.REJECTED ? "Producto usado" : null, receiptFor(status), NOW.minusSeconds(3600), 3L);
    }

    /** Lo que devuelve MongoDB al guardar: lo mismo con la versión siguiente. */
    public static ReturnRequest withNextVersion(ReturnRequest toSave) {
        return new ReturnRequest(toSave.id(), toSave.orderId(), toSave.lines(), toSave.status(),
                toSave.refundAmount(), toSave.rejectionReason(), toSave.refund(), toSave.requestedAt(),
                toSave.version() + 1);
    }

    /** El justificante que exige la invariante: solo una devolución {@code REFUNDED} lo tiene. */
    public static RefundReceipt receiptFor(ReturnStatus status) {
        return status == ReturnStatus.REFUNDED
                ? new RefundReceipt(PaymentMethod.CARD, "rf_test", NOW.minusSeconds(60))
                : null;
    }

    /** Una devolución anterior del pedido, en el estado que se pida. */
    public static ReturnRequest previousReturn(ReturnStatus status, ReturnLine... lines) {
        return new ReturnRequest(ReturnId.newId(), ORDER_ID, List.of(lines), status, Money.euros("1.00"),
                status == ReturnStatus.REJECTED ? "Producto usado" : null, receiptFor(status), NOW.minusSeconds(3600), 1L);
    }
}
