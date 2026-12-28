package com.shop.returns;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.api.async.OrderConsumerConfiguration;
import com.shop.returns.api.async.OrderConsumerProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;

/**
 * Spec etapa 4 §6: con {@code orders.consumer.*} a cero, negativo o vacío el contexto no arranca y
 * el error dice qué propiedad está mal. Sin topes por arriba (decisión de Pau). Como
 * {@code PaymentPropertiesStartupIT}: solo se monta la configuración de las propiedades (sin Docker).
 */
class OrderConsumerPropertiesStartupIT {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(OrderConsumerConfiguration.class);

    @Test
    void without_properties_it_uses_3_attempts_500_ms_and_10_s_per_attempt() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            OrderConsumerProperties properties = context.getBean(OrderConsumerProperties.class);
            assertThat(properties.maxAttempts()).isEqualTo(3);
            assertThat(properties.initialBackoff()).isEqualTo(Duration.ofMillis(500));
            assertThat(properties.attemptTimeout()).isEqualTo(Duration.ofSeconds(10));
        });
    }

    @Test
    void reads_valid_values_from_the_configuration() {
        runner.withPropertyValues("orders.consumer.max-attempts=5", "orders.consumer.initial-backoff=1s",
                "orders.consumer.attempt-timeout=250ms").run(context -> {
            assertThat(context).hasNotFailed();
            OrderConsumerProperties properties = context.getBean(OrderConsumerProperties.class);
            assertThat(properties.maxAttempts()).isEqualTo(5);
            assertThat(properties.initialBackoff()).isEqualTo(Duration.ofSeconds(1));
            assertThat(properties.attemptTimeout()).isEqualTo(Duration.ofMillis(250));
        });
    }

    @Test
    void big_values_start_because_there_are_no_upper_limits() {
        // Límite conocido de §8: esto puede pasar de max.poll.interval.ms, pero arranca
        runner.withPropertyValues("orders.consumer.max-attempts=50", "orders.consumer.initial-backoff=1h",
                "orders.consumer.attempt-timeout=1d").run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "orders.consumer.max-attempts=0            | orders.consumer.max-attempts",
            "orders.consumer.max-attempts=-3           | orders.consumer.max-attempts",
            "orders.consumer.initial-backoff=0ms       | orders.consumer.initial-backoff",
            "orders.consumer.initial-backoff=-500ms    | orders.consumer.initial-backoff",
            "orders.consumer.attempt-timeout=0s        | orders.consumer.attempt-timeout",
            "orders.consumer.attempt-timeout=-1s       | orders.consumer.attempt-timeout"})
    void absurd_configuration_does_not_start_and_says_which_property(String property, String name) {
        runner.withPropertyValues(property.strip()).run(context -> {
            assertThat(context).hasFailed();
            Throwable root = NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure());
            assertThat(root).isInstanceOf(IllegalArgumentException.class);
            assertThat(root.getMessage()).contains(name.strip());
        });
    }

    /**
     * Una propiedad vacía ({@code orders.consumer.attempt-timeout=}) no llega como {@code null}:
     * Spring la trata como ausente y usa el {@code @DefaultValue}. El {@code null} solo puede
     * llegar construyendo el record a mano (lo prueba {@code OrderConsumerPropertiesTest}).
     */
    @Test
    void an_empty_duration_uses_the_default_value() {
        runner.withPropertyValues("orders.consumer.attempt-timeout=", "orders.consumer.initial-backoff=").run(context -> {
            assertThat(context).hasNotFailed();
            OrderConsumerProperties properties = context.getBean(OrderConsumerProperties.class);
            assertThat(properties.attemptTimeout()).isEqualTo(Duration.ofSeconds(10));
            assertThat(properties.initialBackoff()).isEqualTo(Duration.ofMillis(500));
        });
    }

    @Test
    void a_value_that_is_not_a_number_does_not_start() {
        runner.withPropertyValues("orders.consumer.max-attempts=tres").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("orders.consumer.attempt-timeout=pronto").run(context -> assertThat(context).hasFailed());
    }
}
