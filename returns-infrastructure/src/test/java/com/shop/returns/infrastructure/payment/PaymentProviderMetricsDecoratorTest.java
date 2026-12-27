package com.shop.returns.infrastructure.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.port.PaymentProviderPort;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Spec §5.1 (capa 1): el Decorator de métricas y logs, con un {@link SimpleMeterRegistry}. */
class PaymentProviderMetricsDecoratorTest {

    private static final ReturnId RETURN_ID = ReturnId.newId();
    private static final OrderId ORDER_ID = new OrderId("order-1001");
    private static final Money AMOUNT = Money.euros("59.90");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private Timer timer(String outcome) {
        return registry.find("payments.refund").tag("outcome", outcome).timer();
    }

    @Test
    void success_passes_the_reference_unchanged_and_records_a_success_timer() {
        PaymentProviderPort delegate = (key, order, amount) -> Mono.just("rf_123");

        StepVerifier.create(new PaymentProviderMetricsDecorator(delegate, registry).refund(RETURN_ID, ORDER_ID, AMOUNT))
                .expectNext("rf_123")
                .verifyComplete();

        assertThat(timer("success")).isNotNull();
        assertThat(timer("success").count()).isEqualTo(1);
        assertThat(timer("failure")).isNull();
    }

    @Test
    void failure_passes_the_same_error_and_records_a_failure_timer() {
        PaymentProviderUnavailableException unavailable =
                new PaymentProviderUnavailableException(RETURN_ID, new RuntimeException("500"));
        PaymentProviderPort delegate = (key, order, amount) -> Mono.error(unavailable);

        StepVerifier.create(new PaymentProviderMetricsDecorator(delegate, registry).refund(RETURN_ID, ORDER_ID, AMOUNT))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(unavailable))
                .verify();

        assertThat(timer("failure")).isNotNull();
        assertThat(timer("failure").count()).isEqualTo(1);
        assertThat(timer("success")).isNull();
    }

    @Test
    void passes_the_arguments_to_the_delegate_unchanged() {
        PaymentProviderPort delegate = (key, order, amount) ->
                Mono.just(key + "|" + order.value() + "|" + amount.amount());

        StepVerifier.create(new PaymentProviderMetricsDecorator(delegate, registry).refund(RETURN_ID, ORDER_ID, AMOUNT))
                .expectNext(RETURN_ID + "|order-1001|59.90")
                .verifyComplete();
    }

    /** Mide la llamada entera (con los reintentos de dentro): aquí, al menos lo que tarda el delegado. */
    @Test
    void measures_the_whole_call() {
        PaymentProviderPort delegate = (key, order, amount) -> Mono.delay(Duration.ofMillis(150)).thenReturn("rf_1");

        StepVerifier.create(new PaymentProviderMetricsDecorator(delegate, registry).refund(RETURN_ID, ORDER_ID, AMOUNT))
                .expectNext("rf_1")
                .verifyComplete();

        assertThat(timer("success").totalTime(TimeUnit.MILLISECONDS)).isGreaterThanOrEqualTo(150);
    }

    @Test
    void each_call_is_measured_once() {
        PaymentProviderMetricsDecorator decorator =
                new PaymentProviderMetricsDecorator((key, order, amount) -> Mono.just("rf"), registry);

        StepVerifier.create(decorator.refund(RETURN_ID, ORDER_ID, AMOUNT)).expectNextCount(1).verifyComplete();
        StepVerifier.create(decorator.refund(RETURN_ID, ORDER_ID, AMOUNT)).expectNextCount(1).verifyComplete();

        assertThat(timer("success").count()).isEqualTo(2);
    }

    @Test
    void nothing_is_called_or_measured_until_someone_subscribes() {
        AtomicInteger calls = new AtomicInteger();
        PaymentProviderPort delegate = (key, order, amount) -> {
            calls.incrementAndGet();
            return Mono.just("rf");
        };

        new PaymentProviderMetricsDecorator(delegate, registry).refund(RETURN_ID, ORDER_ID, AMOUNT);

        assertThat(calls).hasValue(0);
        assertThat(registry.find("payments.refund").timers()).isEmpty();
    }
}
