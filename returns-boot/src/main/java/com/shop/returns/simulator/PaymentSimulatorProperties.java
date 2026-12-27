package com.shop.returns.simulator;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades {@code payments.simulator.*} del simulador del proveedor de pagos.
 *
 * @param enabled     si el simulador existe (solo en el perfil {@code local})
 * @param failureMode modo de fallo con el que arranca
 * @param slowDelay   lo que tarda en modo {@code SLOW}; tiene que ser más que {@code payments.timeout}
 */
@ConfigurationProperties(prefix = "payments.simulator")
public record PaymentSimulatorProperties(
        boolean enabled,
        @DefaultValue("NONE") FailureMode failureMode,
        @DefaultValue("5s") Duration slowDelay) {

    public PaymentSimulatorProperties {
        Objects.requireNonNull(failureMode, "payments.simulator.failure-mode es obligatoria");
        Objects.requireNonNull(slowDelay, "payments.simulator.slow-delay es obligatoria");
        if (slowDelay.isZero() || slowDelay.isNegative()) {
            throw new IllegalArgumentException(
                    "payments.simulator.slow-delay debe ser mayor que cero, y es " + slowDelay);
        }
    }
}
