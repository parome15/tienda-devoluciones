package com.shop.returns.application.request.validation;

import static com.shop.returns.application.request.TestData.ORDER_ID;
import static com.shop.returns.application.request.TestData.SHOES;
import static com.shop.returns.application.request.TestData.TSHIRT;
import static com.shop.returns.application.request.TestData.UNKNOWN;
import static com.shop.returns.application.request.TestData.command;
import static com.shop.returns.application.request.TestData.deliveredOrder;
import static com.shop.returns.application.request.TestData.line;
import static com.shop.returns.application.request.TestData.previousReturn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/**
 * R5 (el producto está en el pedido) y R6 (no se devuelven más unidades de las compradas).
 * El pedido tiene zapatillas ×1 y camisetas ×3.
 */
@ExtendWith(MockitoExtension.class)
class ReturnableQuantityValidatorTest {

    @Mock
    ReturnRepositoryPort returnRepository;

    ReturnableQuantityValidator validator;

    @BeforeEach
    void setUp() {
        validator = new ReturnableQuantityValidator(returnRepository);
    }

    // --- R5 ---

    @Test
    void rejects_product_not_in_order_without_reading_previous_returns() {
        StepVerifier.create(validator.validate(deliveredOrder(), command(line(SHOES, 1), line(UNKNOWN, 1))))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnRuleViolationException.class,
                                ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.PRODUCT_NOT_IN_ORDER))
                        .hasMessageContaining("sku-no-existe"))
                .verify();

        then(returnRepository).shouldHaveNoInteractions();
    }

    // --- R6 sin devoluciones anteriores ---

    @Test
    void accepts_all_purchased_units_when_there_are_no_previous_returns() {
        given(returnRepository.findByOrderId(ORDER_ID)).willReturn(Flux.empty());

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, 3), line(SHOES, 1))))
                .verifyComplete();
    }

    @Test
    void rejects_more_units_than_purchased() {
        given(returnRepository.findByOrderId(ORDER_ID)).willReturn(Flux.empty());

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, 4))))
                .expectErrorSatisfies(ReturnableQuantityValidatorTest::isQuantityExceeded)
                .verify();
    }

    // --- R6 con devoluciones anteriores ---

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "APPROVED", "REFUNDED"})
    void previous_active_return_counts(ReturnStatus status) {
        given(returnRepository.findByOrderId(ORDER_ID)).willReturn(Flux.just(previousReturn(status, line(TSHIRT, 2))));

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, 2))))
                .expectErrorSatisfies(ReturnableQuantityValidatorTest::isQuantityExceeded)
                .verify();
    }

    @Test
    void accepts_remaining_units_after_a_previous_requested_return() {
        given(returnRepository.findByOrderId(ORDER_ID))
                .willReturn(Flux.just(previousReturn(ReturnStatus.REQUESTED, line(TSHIRT, 2))));

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, 1))))
                .verifyComplete();
    }

    @Test
    void previous_rejected_return_does_not_count() {
        given(returnRepository.findByOrderId(ORDER_ID))
                .willReturn(Flux.just(previousReturn(ReturnStatus.REJECTED, line(TSHIRT, 3))));

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, 3))))
                .verifyComplete();
    }

    @Test
    void two_previous_returns_of_the_same_product_are_added_up() {
        given(returnRepository.findByOrderId(ORDER_ID)).willReturn(Flux.just(
                previousReturn(ReturnStatus.REQUESTED, line(TSHIRT, 1)),
                previousReturn(ReturnStatus.APPROVED, line(TSHIRT, 1))));

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, 2))))
                .expectErrorSatisfies(ReturnableQuantityValidatorTest::isQuantityExceeded)
                .verify();
    }

    @Test
    void previous_returns_of_other_products_do_not_count() {
        given(returnRepository.findByOrderId(ORDER_ID))
                .willReturn(Flux.just(previousReturn(ReturnStatus.REQUESTED, line(SHOES, 1))));

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, 3))))
                .verifyComplete();
    }

    @Test
    void huge_quantity_does_not_overflow_and_is_rejected() {
        // 1 + Integer.MAX_VALUE se desborda a -2147483648 si se suma: R6 tiene que comparar sin sumar
        given(returnRepository.findByOrderId(ORDER_ID))
                .willReturn(Flux.just(previousReturn(ReturnStatus.REQUESTED, line(TSHIRT, 1))));

        StepVerifier.create(validator.validate(deliveredOrder(), command(line(TSHIRT, Integer.MAX_VALUE))))
                .expectErrorSatisfies(ReturnableQuantityValidatorTest::isQuantityExceeded)
                .verify();
    }

    private static void isQuantityExceeded(Throwable error) {
        assertThat(error).isInstanceOfSatisfying(ReturnRuleViolationException.class,
                ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.QUANTITY_EXCEEDED));
    }
}
