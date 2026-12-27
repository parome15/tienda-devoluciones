package com.shop.returns.infrastructure.payment;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades {@code payments.*} del cliente del proveedor de pagos. Se validan <b>al arrancar</b>
 * (en los constructores compactos): con un valor cero o negativo la aplicación no arranca y el
 * error dice qué propiedad está mal. Mejor eso que descubrirlo con el primer reembolso.
 *
 * @param baseUrl        dirección del proveedor de pagos
 * @param timeout        tiempo máximo de <b>cada intento</b>
 * @param retry          reintentos
 * @param circuitBreaker circuit breaker
 */
@ConfigurationProperties(prefix = "payments")
public record PaymentProviderProperties(
        @DefaultValue("http://localhost:8080") String baseUrl,
        @DefaultValue("2s") Duration timeout,
        @DefaultValue Retry retry,
        @DefaultValue CircuitBreaker circuitBreaker) {

    public PaymentProviderProperties {
        Objects.requireNonNull(baseUrl, "payments.base-url es obligatoria");
        if (baseUrl.isBlank()) {
            throw new IllegalArgumentException("payments.base-url no puede estar vacía");
        }
        requirePositive(timeout, "payments.timeout");
        Objects.requireNonNull(retry, "payments.retry es obligatoria");
        Objects.requireNonNull(circuitBreaker, "payments.circuit-breaker es obligatoria");
    }

    /**
     * @param maxAttempts intentos en total, contando el primero (1 = sin reintentos)
     * @param waitDuration espera entre un intento y el siguiente
     */
    public record Retry(@DefaultValue("3") int maxAttempts, @DefaultValue("200ms") Duration waitDuration) {

        public Retry {
            requirePositive(maxAttempts, "payments.retry.max-attempts");
            requirePositive(waitDuration, "payments.retry.wait-duration");
        }
    }

    /**
     * @param slidingWindowSize       cuántas llamadas recientes se miran para calcular el porcentaje de fallos
     * @param minimumNumberOfCalls    llamadas mínimas antes de poder abrir el circuito
     * @param failureRateThreshold    porcentaje de fallos (de 1 a 100) a partir del cual se abre
     * @param waitDurationInOpenState cuánto tiempo se queda abierto antes de probar otra vez (HALF_OPEN)
     */
    public record CircuitBreaker(
            @DefaultValue("10") int slidingWindowSize,
            @DefaultValue("5") int minimumNumberOfCalls,
            @DefaultValue("50") float failureRateThreshold,
            @DefaultValue("10s") Duration waitDurationInOpenState) {

        public CircuitBreaker {
            requirePositive(slidingWindowSize, "payments.circuit-breaker.sliding-window-size");
            requirePositive(minimumNumberOfCalls, "payments.circuit-breaker.minimum-number-of-calls");
            if (failureRateThreshold <= 0 || failureRateThreshold > 100) {
                throw new IllegalArgumentException(
                        "payments.circuit-breaker.failure-rate-threshold debe estar entre 1 y 100, y es "
                                + failureRateThreshold);
            }
            requirePositive(waitDurationInOpenState, "payments.circuit-breaker.wait-duration-in-open-state");
        }
    }

    private static void requirePositive(int value, String property) {
        if (value <= 0) {
            throw new IllegalArgumentException(property + " debe ser mayor que cero, y es " + value);
        }
    }

    private static void requirePositive(Duration value, String property) {
        Objects.requireNonNull(value, property + " es obligatoria");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(property + " debe ser mayor que cero, y es " + value);
        }
    }
}
