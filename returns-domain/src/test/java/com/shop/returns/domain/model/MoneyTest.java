package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.math.BigDecimal;
import java.util.Currency;
import org.junit.jupiter.api.Test;

/** Value object {@link Money}: dos decimales exactos, sin negativos y sin mezclar monedas. */
class MoneyTest {

    private static final Currency USD = Currency.getInstance("USD");

    @Test
    void normalizes_amount_to_two_decimals() {
        Money money = Money.euros("59.9");

        assertThat(money.amount()).isEqualByComparingTo("59.90");
        assertThat(money.amount().scale()).isEqualTo(2);
        assertThat(money.amount().toPlainString()).isEqualTo("59.90");
    }

    @Test
    void same_amount_with_different_scale_is_equal() {
        assertThat(Money.euros("59.9")).isEqualTo(Money.euros("59.90"));
    }

    @Test
    void rejects_more_than_two_decimals() {
        assertThatIllegalArgumentException().isThrownBy(() -> Money.euros("9.999"));
    }

    @Test
    void accepts_zero() {
        assertThat(Money.euros("0").amount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(Money.zero(Money.EUR)).isEqualTo(Money.euros("0.00"));
    }

    @Test
    void rejects_negative_amount() {
        assertThatIllegalArgumentException().isThrownBy(() -> Money.euros("-0.01"));
    }

    @Test
    void rejects_null_amount() {
        assertThatNullPointerException().isThrownBy(() -> Money.of(null, Money.EUR));
    }

    @Test
    void rejects_null_currency() {
        assertThatNullPointerException().isThrownBy(() -> Money.of(BigDecimal.ONE, null));
    }

    @Test
    void multiplies_with_decimals_without_rounding_errors() {
        // 3 × 9,99 con double da 29.969999999999995; con BigDecimal, 29.97 exactos
        assertThat(Money.euros("9.99").multiply(3)).isEqualTo(Money.euros("29.97"));
    }

    @Test
    void multiply_by_zero_is_zero() {
        assertThat(Money.euros("9.99").multiply(0)).isEqualTo(Money.zero(Money.EUR));
    }

    @Test
    void rejects_negative_factor() {
        assertThatIllegalArgumentException().isThrownBy(() -> Money.euros("9.99").multiply(-1));
    }

    @Test
    void adds_amounts_of_same_currency() {
        assertThat(Money.euros("59.90").add(Money.euros("29.97"))).isEqualTo(Money.euros("89.87"));
    }

    @Test
    void rejects_adding_different_currencies() {
        Money dollars = Money.of(new BigDecimal("1.00"), USD);

        assertThatIllegalArgumentException().isThrownBy(() -> Money.euros("1.00").add(dollars));
    }

    @Test
    void rejects_adding_null() {
        assertThatNullPointerException().isThrownBy(() -> Money.euros("1.00").add(null));
    }
}
