package com.shop.returns.api.async;

import java.time.Duration;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Propiedades {@code orders.consumer.*} de los reintentos del consumidor de
 * {@code orders.delivered}. Se validan <b>al arrancar</b> (en el constructor compacto): con un
 * valor cero, negativo o nulo la aplicación no arranca y el error dice qué propiedad está mal.
 *
 * <p><b>Cuidado con {@code max.poll.interval.ms}:</b> mientras un mensaje se procesa y se
 * reintenta, el consumidor de Kafka no pide más mensajes al broker. Si eso tarda más que
 * {@code max.poll.interval.ms} (5 minutos por defecto), Kafka lo da por muerto y reparte sus
 * particiones a otro (un rebalanceo). Lo peor que puede tardar un mensaje es, más o menos,
 * {@code maxAttempts × attemptTimeout} más las esperas entre intentos
 * ({@code initialBackoff × (1 + 2 + 4 + ...)}, con hasta un 50 % más por el <i>jitter</i>).
 * Con los valores por defecto (3 intentos, 10 s y 500 ms) son unos 32 s. No hay topes por arriba
 * (decisión de Pau): quien cambie estos valores tiene que hacer esta cuenta.
 *
 * @param maxAttempts    intentos en total por mensaje, contando el primero (1 = sin reintentos)
 * @param initialBackoff espera antes del primer reintento; cada reintento espera el doble
 * @param attemptTimeout tiempo máximo de <b>cada intento</b>; si se pasa, cuenta como error
 *                       temporal (así un MongoDB colgado no para la partición para siempre)
 */
@ConfigurationProperties(prefix = "orders.consumer")
public record OrderConsumerProperties(
        @DefaultValue("3") int maxAttempts,
        @DefaultValue("500ms") Duration initialBackoff,
        @DefaultValue("10s") Duration attemptTimeout) {

    public OrderConsumerProperties {
        if (maxAttempts <= 0) {
            throw new IllegalArgumentException(
                    "orders.consumer.max-attempts debe ser mayor que cero, y es " + maxAttempts);
        }
        requirePositive(initialBackoff, "orders.consumer.initial-backoff");
        requirePositive(attemptTimeout, "orders.consumer.attempt-timeout");
    }

    /** Reintentos después del primer intento (lo que espera {@code Retry.backoff}). */
    public long maxRetries() {
        return maxAttempts - 1L;
    }

    private static void requirePositive(Duration value, String property) {
        Objects.requireNonNull(value, property + " es obligatoria");
        if (value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(property + " debe ser mayor que cero, y es " + value);
        }
    }
}
