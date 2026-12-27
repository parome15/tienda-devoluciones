package com.shop.returns.infrastructure.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Spec §5.1 y §9 "configuración absurda": las propiedades {@code payments.*} se validan al crearse. */
class PaymentProviderPropertiesTest {

    private static final PaymentProviderProperties.Retry RETRY =
            new PaymentProviderProperties.Retry(3, Duration.ofMillis(200));
    private static final PaymentProviderProperties.CircuitBreaker CIRCUIT =
            new PaymentProviderProperties.CircuitBreaker(10, 5, 50, Duration.ofSeconds(10));

    @Test
    void valid_values_are_kept() {
        PaymentProviderProperties properties =
                new PaymentProviderProperties("http://localhost:8080", Duration.ofSeconds(2), RETRY, CIRCUIT);

        assertThat(properties.baseUrl()).isEqualTo("http://localhost:8080");
        assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(properties.retry().maxAttempts()).isEqualTo(3);
        assertThat(properties.circuitBreaker().failureRateThreshold()).isEqualTo(50);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT-1S", "PT-0.001S"})
    void timeout_zero_or_negative_is_not_allowed(String value) {
        Duration timeout = Duration.parse(value);

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties("http://x", timeout, RETRY, CIRCUIT))
                .withMessageContaining("payments.timeout");
    }

    @Test
    void missing_timeout_is_not_allowed() {
        assertThatNullPointerException()
                .isThrownBy(() -> new PaymentProviderProperties("http://x", null, RETRY, CIRCUIT))
                .withMessageContaining("payments.timeout");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blank_base_url_is_not_allowed(String baseUrl) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties(baseUrl, Duration.ofSeconds(1), RETRY, CIRCUIT))
                .withMessageContaining("payments.base-url");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void max_attempts_zero_or_negative_is_not_allowed(int maxAttempts) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties.Retry(maxAttempts, Duration.ofMillis(200)))
                .withMessageContaining("payments.retry.max-attempts");
    }

    @Test
    void one_attempt_means_no_retries_and_is_allowed() {
        assertThat(new PaymentProviderProperties.Retry(1, Duration.ofMillis(1)).maxAttempts()).isEqualTo(1);
    }

    @Test
    void retry_wait_zero_is_not_allowed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties.Retry(3, Duration.ZERO))
                .withMessageContaining("payments.retry.wait-duration");
    }

    @Test
    void sliding_window_zero_is_not_allowed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties.CircuitBreaker(0, 5, 50, Duration.ofSeconds(1)))
                .withMessageContaining("sliding-window-size");
    }

    @Test
    void minimum_calls_zero_is_not_allowed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties.CircuitBreaker(10, 0, 50, Duration.ofSeconds(1)))
                .withMessageContaining("minimum-number-of-calls");
    }

    @ParameterizedTest
    @ValueSource(floats = {0f, -5f, 100.5f})
    void failure_rate_outside_1_to_100_is_not_allowed(float threshold) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties.CircuitBreaker(10, 5, threshold, Duration.ofSeconds(1)))
                .withMessageContaining("failure-rate-threshold");
    }

    @Test
    void failure_rate_of_100_is_allowed() {
        assertThat(new PaymentProviderProperties.CircuitBreaker(10, 5, 100, Duration.ofSeconds(1))
                .failureRateThreshold()).isEqualTo(100);
    }

    @Test
    void open_wait_negative_is_not_allowed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentProviderProperties.CircuitBreaker(10, 5, 50, Duration.ofSeconds(-1)))
                .withMessageContaining("wait-duration-in-open-state");
    }
}
