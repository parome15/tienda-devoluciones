package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Etapa 3 (spec §2.1 y §2.2): transición {@code APPROVED → REFUNDED} de {@link ReturnRequest} y la
 * invariante del campo {@code refund}. Java puro, sin mocks.
 */
class ReturnRequestRefundTest {

    private static final Instant REQUESTED_AT = Instant.parse("2026-12-20T10:00:00Z");
    private static final Instant REFUNDED_AT = Instant.parse("2026-12-27T10:15:30Z");
    private static final ReturnId ID = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final OrderId ORDER_ID = new OrderId("order-1001");
    private static final List<ReturnLine> LINES =
            List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED));
    private static final Money AMOUNT = Money.euros("59.90");
    private static final RefundReceipt RECEIPT = new RefundReceipt(PaymentMethod.CARD, "rf_123", REFUNDED_AT);

    private static ReturnRequest inStatus(ReturnStatus status) {
        String reason = status == ReturnStatus.REJECTED ? "Producto usado" : null;
        RefundReceipt receipt = status == ReturnStatus.REFUNDED ? RECEIPT : null;
        return new ReturnRequest(ID, ORDER_ID, LINES, status, AMOUNT, reason, receipt, REQUESTED_AT, 7L);
    }

    // --- refund ---

    @Test
    void refund_moves_approved_to_refunded_with_the_receipt() {
        ReturnRequest refunded = inStatus(ReturnStatus.APPROVED).refund(RECEIPT);

        assertThat(refunded.status()).isEqualTo(ReturnStatus.REFUNDED);
        assertThat(refunded.refund()).isEqualTo(RECEIPT);
    }

    @Test
    void refund_keeps_id_lines_amount_requested_at_and_version() {
        ReturnRequest refunded = inStatus(ReturnStatus.APPROVED).refund(RECEIPT);

        assertThat(refunded.id()).isEqualTo(ID);
        assertThat(refunded.orderId()).isEqualTo(ORDER_ID);
        assertThat(refunded.lines()).isEqualTo(LINES);
        assertThat(refunded.refundAmount()).isEqualTo(AMOUNT);
        assertThat(refunded.requestedAt()).isEqualTo(REQUESTED_AT);
        assertThat(refunded.version()).isEqualTo(7L);
        assertThat(refunded.rejectionReason()).isNull();
    }

    @Test
    void refund_does_not_change_the_original() {
        ReturnRequest original = inStatus(ReturnStatus.APPROVED);

        ReturnRequest refunded = original.refund(RECEIPT);

        assertThat(refunded).isNotSameAs(original);
        assertThat(original).isEqualTo(inStatus(ReturnStatus.APPROVED));
        assertThat(original.status()).isEqualTo(ReturnStatus.APPROVED);
        assertThat(original.refund()).isNull();
    }

    /** F2 y §9: REQUESTED, REJECTED y REFUNDED (reembolsar dos veces) no se pueden reembolsar. */
    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "REJECTED", "REFUNDED"})
    void refund_is_not_allowed_outside_approved(ReturnStatus current) {
        ReturnRequest returnRequest = inStatus(current);

        assertThatThrownBy(() -> returnRequest.refund(RECEIPT))
                .isInstanceOfSatisfying(InvalidReturnTransitionException.class, ex -> {
                    assertThat(ex.returnId()).isEqualTo(ID);
                    assertThat(ex.currentStatus()).isEqualTo(current);
                    assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.REFUNDED);
                    assertThat(ex.getMessage()).isEqualTo(
                            "La devolución " + ID + " está en " + current + " y no se puede pasar a REFUNDED");
                });
    }

    @Test
    void refunding_twice_is_not_allowed() {
        ReturnRequest refunded = inStatus(ReturnStatus.APPROVED).refund(RECEIPT);

        assertThatThrownBy(() -> refunded.refund(RECEIPT)).isInstanceOf(InvalidReturnTransitionException.class);
    }

    @Test
    void refund_without_receipt_is_not_allowed() {
        ReturnRequest approved = inStatus(ReturnStatus.APPROVED);

        assertThatNullPointerException().isThrownBy(() -> approved.refund(null));
    }

    /** El estado se comprueba antes que el justificante: una REQUESTED sin justificante da 409, no NPE. */
    @Test
    void refund_of_a_requested_return_without_receipt_is_an_invalid_transition() {
        ReturnRequest requested = inStatus(ReturnStatus.REQUESTED);

        assertThatThrownBy(() -> requested.refund(null)).isInstanceOf(InvalidReturnTransitionException.class);
    }

    /** §9: un importe de 0,00 se reembolsa normal; no hay regla nueva. */
    @Test
    void refund_of_a_zero_amount_is_allowed() {
        ReturnRequest approved = new ReturnRequest(ID, ORDER_ID, LINES, ReturnStatus.APPROVED,
                Money.euros("0.00"), null, null, REQUESTED_AT, 1L);

        assertThat(approved.refund(RECEIPT).status()).isEqualTo(ReturnStatus.REFUNDED);
    }

    // --- invariante de refund ---

    @Test
    void refunded_return_without_receipt_is_not_allowed() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnRequest(
                ID, ORDER_ID, LINES, ReturnStatus.REFUNDED, AMOUNT, null, null, REQUESTED_AT, 0L));
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "APPROVED", "REJECTED"})
    void only_a_refunded_return_can_have_a_receipt(ReturnStatus status) {
        String reason = status == ReturnStatus.REJECTED ? "Producto usado" : null;

        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnRequest(
                ID, ORDER_ID, LINES, status, AMOUNT, reason, RECEIPT, REQUESTED_AT, 0L));
    }

    @Test
    void refunded_return_with_receipt_can_be_built() {
        ReturnRequest refunded = new ReturnRequest(
                ID, ORDER_ID, LINES, ReturnStatus.REFUNDED, AMOUNT, null, RECEIPT, REQUESTED_AT, 0L);

        assertThat(refunded.refund()).isEqualTo(RECEIPT);
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "APPROVED", "REJECTED"})
    void return_not_refunded_has_no_receipt(ReturnStatus status) {
        assertThat(inStatus(status).refund()).isNull();
    }
}
