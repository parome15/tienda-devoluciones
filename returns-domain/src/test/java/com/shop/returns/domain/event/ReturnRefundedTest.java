package com.shop.returns.domain.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Spec §2.3: el evento {@link ReturnRefunded}, y la excepción de §2.4. */
class ReturnRefundedTest {

    private static final Instant NOW = Instant.parse("2026-12-27T10:15:30Z");
    private static final OrderId ORDER_ID = new OrderId("order-1001");

    private static ReturnRequest approved() {
        return new ReturnRequest(ReturnId.newId(), ORDER_ID,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                ReturnStatus.APPROVED, Money.euros("59.90"), null, null, NOW.minusSeconds(3600), 2L);
    }

    @Test
    void return_refunded_copies_id_order_amount_method_and_reference() {
        ReturnRequest refunded = approved().refund(new RefundReceipt(PaymentMethod.GIFT_CARD, "GIFT_CARD-x", NOW));

        ReturnRefunded event = ReturnRefunded.of(refunded, NOW.plusSeconds(1));

        assertThat(event.returnId()).isEqualTo(refunded.id());
        assertThat(event.orderId()).isEqualTo(ORDER_ID);
        assertThat(event.refundAmount()).isEqualTo(Money.euros("59.90"));
        assertThat(event.paymentMethod()).isEqualTo(PaymentMethod.GIFT_CARD);
        assertThat(event.refundReference()).isEqualTo("GIFT_CARD-x");
        assertThat(event.occurredAt()).isEqualTo(NOW.plusSeconds(1));
    }

    @Test
    void return_refunded_of_a_return_that_is_not_refunded_is_not_allowed() {
        ReturnRequest approved = approved();

        assertThatIllegalArgumentException().isThrownBy(() -> ReturnRefunded.of(approved, NOW));
    }

    @Test
    void return_refunded_rejects_null_fields() {
        ReturnId id = ReturnId.newId();
        Money amount = Money.euros("1.00");
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRefunded(null, ORDER_ID, amount, PaymentMethod.CARD, "rf", NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRefunded(id, null, amount, PaymentMethod.CARD, "rf", NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRefunded(id, ORDER_ID, null, PaymentMethod.CARD, "rf", NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRefunded(id, ORDER_ID, amount, null, "rf", NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRefunded(id, ORDER_ID, amount, PaymentMethod.CARD, null, NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRefunded(id, ORDER_ID, amount, PaymentMethod.CARD, "rf", null));
    }

    @Test
    void return_refunded_is_a_return_event() {
        ReturnEvent event = new ReturnRefunded(
                ReturnId.newId(), ORDER_ID, Money.euros("1.00"), PaymentMethod.CARD, "rf", NOW);

        String kind = switch (event) {
            case ReturnRequested requested -> "requested";
            case ReturnApproved approvedEvent -> "approved";
            case ReturnRejected rejected -> "rejected";
            case ReturnRefunded refunded -> "refunded";
        };

        assertThat(kind).isEqualTo("refunded");
    }

    /** §2.4: la excepción del proveedor lleva el id de la devolución y la causa. */
    @Test
    void payment_provider_unavailable_keeps_the_return_id_and_the_cause() {
        ReturnId id = ReturnId.newId();
        RuntimeException cause = new RuntimeException("connection refused");

        PaymentProviderUnavailableException ex = new PaymentProviderUnavailableException(id, cause);

        assertThat(ex.returnId()).isEqualTo(id);
        assertThat(ex.getCause()).isSameAs(cause);
        assertThat(ex.getMessage()).contains(id.toString());
    }
}
