package com.shop.returns.api.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Spec etapa 4 §6: {@code orders.consumer.*} solo rechaza ceros, negativos y nulos. Sin topes por
 * arriba (decisión de Pau; límite conocido de §8).
 */
class OrderConsumerPropertiesTest {

    private static final Duration HALF_SECOND = Duration.ofMillis(500);
    private static final Duration TEN_SECONDS = Duration.ofSeconds(10);

    @Test
    void accepts_the_values_of_the_spec() {
        OrderConsumerProperties properties = new OrderConsumerProperties(3, HALF_SECOND, TEN_SECONDS);

        assertThat(properties.maxAttempts()).isEqualTo(3);
        assertThat(properties.maxRetries()).isEqualTo(2);
        assertThat(properties.initialBackoff()).isEqualTo(HALF_SECOND);
        assertThat(properties.attemptTimeout()).isEqualTo(TEN_SECONDS);
    }

    @Test
    void accepts_one_attempt_meaning_no_retries() {
        assertThat(new OrderConsumerProperties(1, HALF_SECOND, TEN_SECONDS).maxRetries()).isZero();
    }

    @Test
    void accepts_the_smallest_positive_durations() {
        OrderConsumerProperties properties = new OrderConsumerProperties(1, Duration.ofNanos(1), Duration.ofNanos(1));

        assertThat(properties.initialBackoff()).isEqualTo(Duration.ofNanos(1));
        assertThat(properties.attemptTimeout()).isEqualTo(Duration.ofNanos(1));
    }

    @Test
    void has_no_upper_limits() {
        // Límite conocido de §8: una configuración así puede pasar de max.poll.interval.ms
        OrderConsumerProperties properties = new OrderConsumerProperties(Integer.MAX_VALUE, Duration.ofHours(1),
                Duration.ofDays(1));

        assertThat(properties.maxRetries()).isEqualTo(Integer.MAX_VALUE - 1L);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MIN_VALUE})
    void rejects_max_attempts_of_zero_or_negative(int maxAttempts) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OrderConsumerProperties(maxAttempts, HALF_SECOND, TEN_SECONDS))
                .withMessageContaining("orders.consumer.max-attempts");
    }

    @ParameterizedTest
    @CsvSource({"PT0S", "-PT0.5S", "-PT0.000000001S"})
    void rejects_an_initial_backoff_of_zero_or_negative(Duration initialBackoff) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OrderConsumerProperties(3, initialBackoff, TEN_SECONDS))
                .withMessageContaining("orders.consumer.initial-backoff");
    }

    @Test
    void rejects_a_null_initial_backoff() {
        assertThatNullPointerException()
                .isThrownBy(() -> new OrderConsumerProperties(3, null, TEN_SECONDS))
                .withMessageContaining("orders.consumer.initial-backoff");
    }

    @ParameterizedTest
    @CsvSource({"PT0S", "-PT10S", "-PT0.000000001S"})
    void rejects_an_attempt_timeout_of_zero_or_negative(Duration attemptTimeout) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new OrderConsumerProperties(3, HALF_SECOND, attemptTimeout))
                .withMessageContaining("orders.consumer.attempt-timeout");
    }

    @Test
    void rejects_a_null_attempt_timeout() {
        assertThatNullPointerException()
                .isThrownBy(() -> new OrderConsumerProperties(3, HALF_SECOND, null))
                .withMessageContaining("orders.consumer.attempt-timeout");
    }
}
