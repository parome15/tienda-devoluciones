package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Etapa 2: transiciones {@code REQUESTED → APPROVED | REJECTED} de {@link ReturnRequest} y la
 * invariante de {@code rejectionReason}. Java puro, sin mocks.
 */
class ReturnRequestTransitionsTest {

    private static final Instant REQUESTED_AT = Instant.parse("2026-12-20T10:00:00Z");
    private static final ReturnId ID = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final OrderId ORDER_ID = new OrderId("order-1");
    private static final List<ReturnLine> LINES =
            List.of(new ReturnLine(new ProductId("sku-tshirt-m"), 2, ReturnReason.DAMAGED));
    private static final Money AMOUNT = Money.euros("19.98");

    private static ReturnRequest inStatus(ReturnStatus status) {
        String reason = status == ReturnStatus.REJECTED ? "Producto usado" : null;
        RefundReceipt receipt = status == ReturnStatus.REFUNDED
                ? new RefundReceipt(PaymentMethod.CARD, "rf_test", REQUESTED_AT.plusSeconds(60))
                : null;
        return new ReturnRequest(ID, ORDER_ID, LINES, status, AMOUNT, reason, receipt, REQUESTED_AT, 3L);
    }

    private static ReturnRequest requested() {
        return inStatus(ReturnStatus.REQUESTED);
    }

    // --- approve ---

    @Test
    void approve_moves_requested_to_approved_keeping_the_data_and_version() {
        ReturnRequest approved = requested().approve();

        assertThat(approved.status()).isEqualTo(ReturnStatus.APPROVED);
        assertThat(approved.id()).isEqualTo(ID);
        assertThat(approved.orderId()).isEqualTo(ORDER_ID);
        assertThat(approved.lines()).isEqualTo(LINES);
        assertThat(approved.refundAmount()).isEqualTo(AMOUNT);
        assertThat(approved.requestedAt()).isEqualTo(REQUESTED_AT);
        assertThat(approved.version()).isEqualTo(3L);
        assertThat(approved.rejectionReason()).isNull();
    }

    @Test
    void approve_does_not_change_the_original() {
        ReturnRequest original = requested();

        ReturnRequest approved = original.approve();

        assertThat(approved).isNotSameAs(original);
        assertThat(original).isEqualTo(requested());
        assertThat(original.status()).isEqualTo(ReturnStatus.REQUESTED);
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"APPROVED", "REJECTED", "REFUNDED"})
    void approve_is_not_allowed_outside_requested(ReturnStatus current) {
        ReturnRequest returnRequest = inStatus(current);

        assertThatThrownBy(returnRequest::approve)
                .isInstanceOfSatisfying(InvalidReturnTransitionException.class, ex -> {
                    assertThat(ex.returnId()).isEqualTo(ID);
                    assertThat(ex.currentStatus()).isEqualTo(current);
                    assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.APPROVED);
                    assertThat(ex.getMessage()).isEqualTo(
                            "La devolución " + ID + " está en " + current + " y no se puede pasar a APPROVED");
                });
    }

    // --- reject ---

    @Test
    void reject_moves_requested_to_rejected_with_the_reason_keeping_the_data_and_version() {
        ReturnRequest rejected = requested().reject("El producto se ha usado");

        assertThat(rejected.status()).isEqualTo(ReturnStatus.REJECTED);
        assertThat(rejected.rejectionReason()).isEqualTo("El producto se ha usado");
        assertThat(rejected.id()).isEqualTo(ID);
        assertThat(rejected.orderId()).isEqualTo(ORDER_ID);
        assertThat(rejected.lines()).isEqualTo(LINES);
        assertThat(rejected.refundAmount()).isEqualTo(AMOUNT);
        assertThat(rejected.requestedAt()).isEqualTo(REQUESTED_AT);
        assertThat(rejected.version()).isEqualTo(3L);
    }

    @Test
    void reject_does_not_change_the_original() {
        ReturnRequest original = requested();

        original.reject("El producto se ha usado");

        assertThat(original).isEqualTo(requested());
        assertThat(original.rejectionReason()).isNull();
    }

    @Test
    void reject_stores_the_reason_without_leading_or_trailing_spaces() {
        ReturnRequest rejected = requested().reject("  \t El producto se ha usado \n ");

        assertThat(rejected.rejectionReason()).isEqualTo("El producto se ha usado");
    }

    @Test
    void reject_keeps_line_breaks_inside_the_reason() {
        ReturnRequest rejected = requested().reject("Primera línea\nSegunda línea");

        assertThat(rejected.rejectionReason()).isEqualTo("Primera línea\nSegunda línea");
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"APPROVED", "REJECTED", "REFUNDED"})
    void reject_is_not_allowed_outside_requested(ReturnStatus current) {
        ReturnRequest returnRequest = inStatus(current);

        assertThatThrownBy(() -> returnRequest.reject("El producto se ha usado"))
                .isInstanceOfSatisfying(InvalidReturnTransitionException.class, ex -> {
                    assertThat(ex.returnId()).isEqualTo(ID);
                    assertThat(ex.currentStatus()).isEqualTo(current);
                    assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.REJECTED);
                });
    }

    @Test
    void reject_without_reason_is_not_allowed() {
        ReturnRequest returnRequest = requested();

        assertThatIllegalArgumentException().isThrownBy(() -> returnRequest.reject(null));
    }

    /** "En blanco" con la definición de {@link String#isBlank()}: incluye U+2003 y U+001C–U+001F. */
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t\n\r", "\u2003", "\u001C", "\u001F", " \u2003\u001C "})
    void reject_with_a_blank_reason_is_not_allowed(String reason) {
        ReturnRequest returnRequest = requested();

        assertThatIllegalArgumentException().isThrownBy(() -> returnRequest.reject(reason));
    }

    /**
     * Aclaración §2.1: también cuentan como espacio los no separables (U+00A0, U+202F, U+2007),
     * que {@code isBlank()} no ve, y los de ancho cero (U+200B, U+FEFF).
     */
    @ParameterizedTest
    @ValueSource(strings = {"\u00A0", "\u202F", "\u2007", "\u200B", "\uFEFF",
            "\u00A0\u00A0\u00A0", " \u00A0\u202F\u2007\u200B\uFEFF\t "})
    void reject_with_a_reason_of_only_non_breaking_or_zero_width_spaces_is_not_allowed(String reason) {
        ReturnRequest returnRequest = requested();

        assertThatIllegalArgumentException().isThrownBy(() -> returnRequest.reject(reason));
    }

    /** El strip usa la misma definición de espacio que la comprobación de "en blanco". */
    @Test
    void reject_strips_non_breaking_spaces_from_the_ends_of_the_reason() {
        ReturnRequest rejected = requested().reject("\u00A0 Producto usado \u202F");

        assertThat(rejected.rejectionReason()).isEqualTo("Producto usado");
    }

    /** Los de ancho cero en los extremos también se quitan; los de dentro se quedan. */
    @Test
    void reject_strips_zero_width_spaces_from_the_ends_but_keeps_inner_spaces() {
        ReturnRequest rejected = requested().reject("\u200B\uFEFFProducto\u00A0usado\u2007");

        assertThat(rejected.rejectionReason()).isEqualTo("Producto\u00A0usado");
    }

    @Test
    void rejected_return_built_directly_with_a_non_breaking_space_reason_is_not_allowed() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnRequest(
                ID, ORDER_ID, LINES, ReturnStatus.REJECTED, AMOUNT, "\u00A0\u202F", null, REQUESTED_AT, 0L));
    }

    @Test
    void reject_with_a_reason_of_one_character_is_allowed() {
        assertThat(requested().reject("x").rejectionReason()).isEqualTo("x");
    }

    @Test
    void reject_with_a_reason_of_500_characters_is_allowed() {
        String reason = "a".repeat(ReturnRequest.MAX_REJECTION_REASON_LENGTH);

        assertThat(requested().reject(reason).rejectionReason()).hasSize(500);
    }

    @Test
    void reject_with_a_reason_of_501_characters_is_not_allowed() {
        ReturnRequest returnRequest = requested();
        String reason = "a".repeat(501);

        assertThatIllegalArgumentException().isThrownBy(() -> returnRequest.reject(reason))
                .withMessageContaining("500");
    }

    /** El límite se mide después de quitar los espacios de los extremos. */
    @Test
    void reject_with_500_characters_plus_surrounding_spaces_is_allowed() {
        String reason = "  " + "a".repeat(500) + "  ";

        assertThat(requested().reject(reason).rejectionReason()).isEqualTo("a".repeat(500));
    }

    @Test
    void max_rejection_reason_length_is_500() {
        assertThat(ReturnRequest.MAX_REJECTION_REASON_LENGTH).isEqualTo(500);
    }

    // --- invariante de rejectionReason ---

    @Test
    void rejected_return_without_reason_is_not_allowed() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnRequest(
                ID, ORDER_ID, LINES, ReturnStatus.REJECTED, AMOUNT, null, null, REQUESTED_AT, 0L));
    }

    @Test
    void rejected_return_with_a_blank_reason_is_not_allowed() {
        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnRequest(
                ID, ORDER_ID, LINES, ReturnStatus.REJECTED, AMOUNT, "\u2003", null, REQUESTED_AT, 0L));
    }

    @Test
    void rejected_return_with_a_reason_of_501_characters_is_not_allowed() {
        String reason = "a".repeat(501);

        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnRequest(
                ID, ORDER_ID, LINES, ReturnStatus.REJECTED, AMOUNT, reason, null, REQUESTED_AT, 0L));
    }

    @Test
    void rejected_return_built_directly_strips_its_reason() {
        ReturnRequest rejected = new ReturnRequest(
                ID, ORDER_ID, LINES, ReturnStatus.REJECTED, AMOUNT, " Producto usado ", null, REQUESTED_AT, 0L);

        assertThat(rejected.rejectionReason()).isEqualTo("Producto usado");
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "APPROVED", "REFUNDED"})
    void only_a_rejected_return_can_have_a_reason(ReturnStatus status) {
        assertThatIllegalArgumentException().isThrownBy(() -> new ReturnRequest(
                ID, ORDER_ID, LINES, status, AMOUNT, "Producto usado", null, REQUESTED_AT, 0L));
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "APPROVED", "REFUNDED"})
    void return_not_rejected_has_no_reason(ReturnStatus status) {
        assertThat(inStatus(status).rejectionReason()).isNull();
    }
}
