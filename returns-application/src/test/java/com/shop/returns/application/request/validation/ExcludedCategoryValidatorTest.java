package com.shop.returns.application.request.validation;

import static com.shop.returns.application.request.TestData.NOW;
import static com.shop.returns.application.request.TestData.SHOES;
import static com.shop.returns.application.request.TestData.TOOTHBRUSH;
import static com.shop.returns.application.request.TestData.UNKNOWN;
import static com.shop.returns.application.request.TestData.command;
import static com.shop.returns.application.request.TestData.deliveredAt;
import static com.shop.returns.application.request.TestData.line;
import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.application.policy.ReturnPolicy;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderLine;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import reactor.test.StepVerifier;

/** R4: ningún producto es de una categoría excluida. */
class ExcludedCategoryValidatorTest {

    private static final Order ORDER = deliveredAt(NOW.minusSeconds(3600), List.of(
            new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90")),
            new OrderLine(TOOTHBRUSH, "Cepillo", "HYGIENE", 1, Money.euros("39.95"))));

    private final ExcludedCategoryValidator validator =
            new ExcludedCategoryValidator(new ReturnPolicy(Set.of("HYGIENE", "DIGITAL")));

    @Test
    void accepts_products_of_allowed_categories() {
        StepVerifier.create(validator.validate(ORDER, command(line(SHOES, 1))))
                .verifyComplete();
    }

    @Test
    void rejects_product_of_excluded_category() {
        StepVerifier.create(validator.validate(ORDER, command(line(TOOTHBRUSH, 1))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnRuleViolationException.class,
                                ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.EXCLUDED_CATEGORY))
                        .hasMessageContaining("HYGIENE"))
                .verify();
    }

    @Test
    void rejects_whole_request_if_one_of_several_products_is_excluded() {
        StepVerifier.create(validator.validate(ORDER, command(line(SHOES, 1), line(TOOTHBRUSH, 1))))
                .expectError(ReturnRuleViolationException.class)
                .verify();
    }

    @Test
    void accepts_everything_when_no_category_is_excluded() {
        ExcludedCategoryValidator permissive = new ExcludedCategoryValidator(new ReturnPolicy(Set.of()));

        StepVerifier.create(permissive.validate(ORDER, command(line(TOOTHBRUSH, 1))))
                .verifyComplete();
    }

    @Test
    void skips_products_not_in_order_because_r5_rejects_them() {
        StepVerifier.create(validator.validate(ORDER, command(line(UNKNOWN, 1))))
                .verifyComplete();
    }
}
