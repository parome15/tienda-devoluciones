package com.shop.returns.domain.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Eventos de la etapa 2: {@link ReturnApproved} y {@link ReturnRejected}. */
class ReturnDecisionEventsTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    private static ReturnRequest requested() {
        return new ReturnRequest(ReturnId.newId(), new OrderId("order-1"),
                List.of(new ReturnLine(new ProductId("sku-1"), 1, ReturnReason.DAMAGED)),
                ReturnStatus.REQUESTED, Money.euros("9.99"), null, null, NOW.minusSeconds(60), 1L);
    }

    @Test
    void return_approved_copies_id_order_and_amount() {
        ReturnRequest approved = requested().approve();

        ReturnApproved event = ReturnApproved.of(approved, NOW);

        assertThat(event.returnId()).isEqualTo(approved.id());
        assertThat(event.orderId()).isEqualTo(approved.orderId());
        assertThat(event.refundAmount()).isEqualTo(Money.euros("9.99"));
        assertThat(event.occurredAt()).isEqualTo(NOW);
    }

    @Test
    void return_rejected_copies_id_order_and_reason() {
        ReturnRequest rejected = requested().reject("Producto usado");

        ReturnRejected event = ReturnRejected.of(rejected, NOW);

        assertThat(event.returnId()).isEqualTo(rejected.id());
        assertThat(event.orderId()).isEqualTo(rejected.orderId());
        assertThat(event.rejectionReason()).isEqualTo("Producto usado");
        assertThat(event.occurredAt()).isEqualTo(NOW);
    }

    @Test
    void return_approved_rejects_null_fields() {
        OrderId orderId = new OrderId("order-1");
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnApproved(null, orderId, Money.euros("1.00"), NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnApproved(ReturnId.newId(), null, Money.euros("1.00"), NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnApproved(ReturnId.newId(), orderId, null, NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnApproved(ReturnId.newId(), orderId, Money.euros("1.00"), null));
    }

    @Test
    void return_rejected_rejects_null_fields() {
        OrderId orderId = new OrderId("order-1");
        assertThatNullPointerException().isThrownBy(() -> new ReturnRejected(null, orderId, "motivo", NOW));
        assertThatNullPointerException().isThrownBy(() -> new ReturnRejected(ReturnId.newId(), null, "motivo", NOW));
        assertThatNullPointerException().isThrownBy(() -> new ReturnRejected(ReturnId.newId(), orderId, null, NOW));
        assertThatNullPointerException().isThrownBy(() -> new ReturnRejected(ReturnId.newId(), orderId, "motivo", null));
    }

    /** {@code ReturnEvent} es sealed: un switch sin default cubre los tres casos. */
    @Test
    void return_event_covers_requested_approved_and_rejected() {
        ReturnRequest approved = requested().approve();
        ReturnEvent event = ReturnApproved.of(approved, NOW);

        String kind = switch (event) {
            case ReturnRequested requestedEvent -> "requested";
            case ReturnApproved approvedEvent -> "approved";
            case ReturnRejected rejectedEvent -> "rejected";
            case ReturnRefunded refundedEvent -> "refunded";
        };

        assertThat(kind).isEqualTo("approved");
    }
}
