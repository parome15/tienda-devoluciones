package com.shop.returns.infrastructure.payment;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.port.PaymentProviderPort;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Patrón Decorator: capa de fuera del cliente de pagos. Implementa {@link PaymentProviderPort},
 * envuelve otra y le añade métricas y logs <b>sin cambiarla</b>: el resultado o el error pasan
 * tal cual.
 *
 * <p>Mide <b>la llamada entera</b> (reintentos incluidos) con el timer de Micrometer
 * {@value #TIMER_NAME}, con la etiqueta {@code outcome} = {@code success} o {@code failure}.
 * El log lleva el id de la devolución, el resultado y lo que ha tardado; ni datos personales ni importes.
 */
@Slf4j
public class PaymentProviderMetricsDecorator implements PaymentProviderPort {

    public static final String TIMER_NAME = "payments.refund";
    public static final String OUTCOME_TAG = "outcome";
    public static final String SUCCESS = "success";
    public static final String FAILURE = "failure";

    private final PaymentProviderPort delegate;
    private final MeterRegistry meterRegistry;

    public PaymentProviderMetricsDecorator(PaymentProviderPort delegate, MeterRegistry meterRegistry) {
        this.delegate = Objects.requireNonNull(delegate, "El cliente de pagos es obligatorio");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "El registro de métricas es obligatorio");
    }

    @Override
    public Mono<String> refund(ReturnId idempotencyKey, OrderId orderId, Money amount) {
        return Mono.defer(() -> {
            Timer.Sample sample = Timer.start(meterRegistry);
            return delegate.refund(idempotencyKey, orderId, amount)
                    .doOnSuccess(reference -> record(sample, idempotencyKey, SUCCESS))
                    .doOnError(error -> record(sample, idempotencyKey, FAILURE));
        });
    }

    private void record(Timer.Sample sample, ReturnId returnId, String outcome) {
        long nanos = sample.stop(Timer.builder(TIMER_NAME)
                .description("Llamadas al proveedor de pagos para reembolsar, reintentos incluidos")
                .tag(OUTCOME_TAG, outcome)
                .register(meterRegistry));
        long millis = Duration.ofNanos(nanos).toMillis();
        if (SUCCESS.equals(outcome)) {
            log.info("Reembolso de la devolución {} en el proveedor de pagos: {} en {} ms", returnId, outcome, millis);
        } else {
            log.warn("Reembolso de la devolución {} en el proveedor de pagos: {} en {} ms", returnId, outcome, millis);
        }
    }
}
