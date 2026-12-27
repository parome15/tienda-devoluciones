package com.shop.returns.infrastructure.payment;

import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.port.PaymentProviderPort;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.github.resilience4j.reactor.retry.RetryOperator;
import io.github.resilience4j.reactor.timelimiter.TimeLimiterOperator;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import java.util.Objects;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

/**
 * Capa del medio del cliente de pagos: la resiliencia, con los operadores de Reactor de
 * Resilience4j. Envuelve otra {@link PaymentProviderPort} (la del {@code WebClient}) sin tocarla.
 *
 * <p>El orden importa. De fuera a dentro:
 * <ol>
 *   <li><b>reintento</b> ({@link Retry}): repite la llamada si el fallo es de los que se pueden
 *       arreglar solos (ver {@link #isRetryable(Throwable)});</li>
 *   <li><b>circuit breaker</b> ({@link CircuitBreaker}): cuenta <b>cada intento</b>. Si hay
 *       demasiados fallos se abre y las llamadas fallan al momento con
 *       {@link CallNotPermittedException}, que no se reintenta: no tiene sentido insistir;</li>
 *   <li><b>timeout por intento</b> ({@link TimeLimiter}): cada intento tiene su propio límite.</li>
 * </ol>
 *
 * <p>Todo lo que no sale bien al final (también el circuito abierto y un 4xx) se traduce a
 * {@link PaymentProviderUnavailableException}, con el error original como causa.
 *
 * <p>El estado del circuito vive en el objeto {@link CircuitBreaker}: es estado compartido a
 * propósito (todas las peticiones tienen que ver el mismo circuito), y Resilience4j lo gestiona
 * de forma segura entre hilos.
 */
@Slf4j
public class PaymentProviderResilienceDecorator implements PaymentProviderPort {

    static final String NAME = "payments";

    private final PaymentProviderPort delegate;
    private final TimeLimiter timeLimiter;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;

    public PaymentProviderResilienceDecorator(PaymentProviderPort delegate, PaymentProviderProperties properties) {
        this.delegate = Objects.requireNonNull(delegate, "El cliente de pagos es obligatorio");
        Objects.requireNonNull(properties, "Las propiedades de pagos son obligatorias");
        this.timeLimiter = TimeLimiter.of(NAME, TimeLimiterConfig.custom()
                .timeoutDuration(properties.timeout())
                .build());
        PaymentProviderProperties.CircuitBreaker circuit = properties.circuitBreaker();
        this.circuitBreaker = CircuitBreaker.of(NAME, CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(circuit.slidingWindowSize())
                .minimumNumberOfCalls(circuit.minimumNumberOfCalls())
                .failureRateThreshold(circuit.failureRateThreshold())
                .waitDurationInOpenState(circuit.waitDurationInOpenState())
                .build());
        this.retry = Retry.of(NAME, RetryConfig.custom()
                .maxAttempts(properties.retry().maxAttempts())
                .waitDuration(properties.retry().waitDuration())
                .retryOnException(PaymentProviderResilienceDecorator::isRetryable)
                .build());
        this.circuitBreaker.getEventPublisher().onStateTransition(event -> log.warn(
                "Circuito del proveedor de pagos: {} -> {}",
                event.getStateTransition().getFromState(), event.getStateTransition().getToState()));
    }

    @Override
    public Mono<String> refund(ReturnId idempotencyKey, OrderId orderId, Money amount) {
        return Mono.defer(() -> delegate.refund(idempotencyKey, orderId, amount))
                .transformDeferred(TimeLimiterOperator.of(timeLimiter))
                .transformDeferred(CircuitBreakerOperator.of(circuitBreaker))
                .transformDeferred(RetryOperator.of(retry))
                .onErrorMap(error -> !(error instanceof PaymentProviderUnavailableException),
                        error -> new PaymentProviderUnavailableException(idempotencyKey, error));
    }

    /**
     * Se reintenta lo que puede arreglarse solo: un timeout, un error de conexión y una respuesta
     * 5xx. <b>No</b> se reintenta un 4xx (repetir la misma petición mala no la arregla), una
     * respuesta que no se entiende, ni {@link CallNotPermittedException} (el circuito está abierto).
     */
    static boolean isRetryable(Throwable error) {
        if (error instanceof WebClientResponseException response) {
            return response.getStatusCode().is5xxServerError();
        }
        return error instanceof TimeoutException || error instanceof WebClientRequestException;
    }

    /** El circuito, para poder consultar su estado (por ejemplo, en los tests). */
    CircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }
}
