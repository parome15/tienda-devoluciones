package com.shop.returns.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * Value object de dinero: un importe con exactamente dos decimales y su moneda.
 *
 * <p>Se usa {@link BigDecimal} y nunca {@code double}: 3 × 9,99 tiene que dar 29,97
 * exactos, sin errores de redondeo. La escala se normaliza a 2 en el constructor, así que
 * {@code 59.9} y {@code 59.90} son el mismo {@code Money} (y {@code equals} funciona).
 */
public record Money(BigDecimal amount, Currency currency) {

    /** En esta etapa todo se cobra y se reembolsa en euros. */
    public static final Currency EUR = Currency.getInstance("EUR");

    private static final int SCALE = 2;

    public Money {
        Objects.requireNonNull(amount, "El importe es obligatorio");
        Objects.requireNonNull(currency, "La moneda es obligatoria");
        if (amount.signum() < 0) {
            throw new IllegalArgumentException("El importe no puede ser negativo: " + amount);
        }
        try {
            amount = amount.setScale(SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("El importe no puede tener más de 2 decimales: " + amount, e);
        }
    }

    public static Money of(BigDecimal amount, Currency currency) {
        return new Money(amount, currency);
    }

    /** Atajo para euros: {@code Money.euros("59.90")}. */
    public static Money euros(String amount) {
        return new Money(new BigDecimal(amount), EUR);
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    public Money add(Money other) {
        Objects.requireNonNull(other, "No se puede sumar un importe nulo");
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException(
                    "No se pueden sumar importes en monedas distintas: " + currency + " y " + other.currency);
        }
        return new Money(amount.add(other.amount), currency);
    }

    public Money multiply(int factor) {
        if (factor < 0) {
            throw new IllegalArgumentException("El factor no puede ser negativo: " + factor);
        }
        return new Money(amount.multiply(BigDecimal.valueOf(factor)), currency);
    }
}
