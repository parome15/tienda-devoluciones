package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Spec §2.2: el justificante del reembolso. La referencia viene de fuera y no nos fiamos de ella. */
class RefundReceiptTest {

    private static final Instant NOW = Instant.parse("2026-12-27T10:15:30Z");

    @Test
    void keeps_method_reference_and_date() {
        RefundReceipt receipt = new RefundReceipt(PaymentMethod.WALLET, "WALLET-abc", NOW);

        assertThat(receipt.method()).isEqualTo(PaymentMethod.WALLET);
        assertThat(receipt.reference()).isEqualTo("WALLET-abc");
        assertThat(receipt.refundedAt()).isEqualTo(NOW);
    }

    @Test
    void reference_of_one_character_is_allowed() {
        assertThat(new RefundReceipt(PaymentMethod.CARD, "x", NOW).reference()).isEqualTo("x");
    }

    @Test
    void reference_of_100_characters_is_allowed() {
        String reference = "r".repeat(100);

        assertThat(new RefundReceipt(PaymentMethod.CARD, reference, NOW).reference()).hasSize(100);
    }

    @Test
    void reference_of_101_characters_is_not_allowed() {
        String reference = "r".repeat(101);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new RefundReceipt(PaymentMethod.CARD, reference, NOW))
                .withMessageContaining("100");
    }

    /** §9: un proveedor que devuelve 5 000 caracteres. */
    @Test
    void reference_of_5000_characters_is_not_allowed() {
        String reference = "r".repeat(5000);

        assertThatIllegalArgumentException().isThrownBy(() -> new RefundReceipt(PaymentMethod.CARD, reference, NOW));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t\n"})
    void blank_reference_is_not_allowed(String reference) {
        assertThatIllegalArgumentException().isThrownBy(() -> new RefundReceipt(PaymentMethod.CARD, reference, NOW));
    }

    @Test
    void null_fields_are_not_allowed() {
        assertThatNullPointerException().isThrownBy(() -> new RefundReceipt(null, "rf_1", NOW));
        assertThatNullPointerException().isThrownBy(() -> new RefundReceipt(PaymentMethod.CARD, null, NOW));
        assertThatNullPointerException().isThrownBy(() -> new RefundReceipt(PaymentMethod.CARD, "rf_1", null));
    }

    @Test
    void max_reference_length_is_100() {
        assertThat(RefundReceipt.MAX_REFERENCE_LENGTH).isEqualTo(100);
    }
}
