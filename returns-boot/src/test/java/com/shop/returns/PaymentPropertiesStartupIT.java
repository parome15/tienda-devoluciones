package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.port.PaymentProviderPort;
import com.shop.returns.infrastructure.payment.PaymentProviderConfiguration;
import com.shop.returns.infrastructure.payment.PaymentProviderMetricsDecorator;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;

/**
 * Spec §5.1 y §9 "configuración absurda": con {@code payments.*} a cero o negativo, el contexto
 * no arranca y el error dice qué propiedad está mal. Con {@link ApplicationContextRunner}: solo
 * se monta la configuración del cliente de pagos (sin Docker).
 */
class PaymentPropertiesStartupIT {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PaymentProviderConfiguration.class)
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new);

    @Test
    void with_the_default_values_there_is_one_payment_provider_with_metrics_outside() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(PaymentProviderPort.class);
            assertThat(context.getBean(PaymentProviderPort.class)).isInstanceOf(PaymentProviderMetricsDecorator.class);
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "payments.retry.max-attempts=0             | payments.retry.max-attempts",
            "payments.timeout=-1s                      | payments.timeout",
            "payments.timeout=0s                       | payments.timeout",
            "payments.retry.wait-duration=0ms          | payments.retry.wait-duration",
            "payments.circuit-breaker.sliding-window-size=0 | payments.circuit-breaker.sliding-window-size",
            "payments.circuit-breaker.failure-rate-threshold=0 | payments.circuit-breaker.failure-rate-threshold",
            "payments.circuit-breaker.wait-duration-in-open-state=-5s | payments.circuit-breaker.wait-duration-in-open-state"})
    void absurd_configuration_does_not_start_and_says_which_property(String property, String name) {
        runner.withPropertyValues(property.strip()).run(context -> {
            assertThat(context).hasFailed();
            Throwable root = NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure());
            assertThat(root).isInstanceOf(IllegalArgumentException.class);
            assertThat(root.getMessage()).contains(name.strip());
        });
    }
}
