package com.shop.returns.application.request.validation;

import static com.shop.returns.application.request.TestData.SHOES;
import static com.shop.returns.application.request.TestData.command;
import static com.shop.returns.application.request.TestData.deliveredOrder;
import static com.shop.returns.application.request.TestData.line;
import static com.shop.returns.application.request.TestData.notDeliveredOrder;
import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

/** R2: el pedido está entregado. */
class OrderDeliveredValidatorTest {

    private final OrderDeliveredValidator validator = new OrderDeliveredValidator();

    @Test
    void accepts_delivered_order() {
        StepVerifier.create(validator.validate(deliveredOrder(), command(line(SHOES, 1))))
                .verifyComplete();
    }

    @Test
    void rejects_order_not_delivered() {
        StepVerifier.create(validator.validate(notDeliveredOrder(), command(line(SHOES, 1))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnRuleViolationException.class,
                                ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.ORDER_NOT_DELIVERED))
                        .hasMessageContaining("order-1001"))
                .verify();
    }
}
