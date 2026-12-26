package com.shop.returns.application.request.validation;

import static com.shop.returns.application.request.TestData.CLOCK;
import static com.shop.returns.application.request.TestData.NOW;
import static com.shop.returns.application.request.TestData.SHOES;
import static com.shop.returns.application.request.TestData.command;
import static com.shop.returns.application.request.TestData.deliveredAt;
import static com.shop.returns.application.request.TestData.line;
import static com.shop.returns.application.request.TestData.notDeliveredOrder;
import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

/** R3: como mucho 30 días desde la entrega; el día 30 exacto todavía vale. */
class ReturnWindowValidatorTest {

    private static final Duration THIRTY_DAYS = Duration.ofDays(30);

    private final ReturnWindowValidator validator = new ReturnWindowValidator(CLOCK);

    @Test
    void accepts_return_5_days_after_delivery() {
        StepVerifier.create(validator.validate(deliveredAt(NOW.minus(Duration.ofDays(5))), command(line(SHOES, 1))))
                .verifyComplete();
    }

    @Test
    void accepts_return_exactly_30_days_after_delivery() {
        StepVerifier.create(validator.validate(deliveredAt(NOW.minus(THIRTY_DAYS)), command(line(SHOES, 1))))
                .verifyComplete();
    }

    @Test
    void rejects_return_30_days_and_one_second_after_delivery() {
        StepVerifier.create(validator.validate(
                        deliveredAt(NOW.minus(THIRTY_DAYS).minusSeconds(1)), command(line(SHOES, 1))))
                .expectErrorSatisfies(ReturnWindowValidatorTest::isWindowExpired)
                .verify();
    }

    @Test
    void rejects_return_31_days_after_delivery() {
        StepVerifier.create(validator.validate(deliveredAt(NOW.minus(Duration.ofDays(31))), command(line(SHOES, 1))))
                .expectErrorSatisfies(ReturnWindowValidatorTest::isWindowExpired)
                .verify();
    }

    @Test
    void skips_orders_not_delivered_because_r2_rejects_them() {
        StepVerifier.create(validator.validate(notDeliveredOrder(), command(line(SHOES, 1))))
                .verifyComplete();
    }

    private static void isWindowExpired(Throwable error) {
        assertThat(error).isInstanceOfSatisfying(ReturnRuleViolationException.class,
                ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.RETURN_WINDOW_EXPIRED));
    }
}
