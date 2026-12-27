package com.shop.returns.application.refund.strategy;

import static com.shop.returns.application.refund.RefundTestData.orderPaidWith;
import static com.shop.returns.application.refund.RefundTestData.storedReturn;
import static com.shop.returns.application.request.TestData.CLOCK;
import static com.shop.returns.application.request.TestData.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.PaymentProviderPort;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Spec §4.2: Strategy (una por método de pago) y Factory. */
class RefundStrategiesTest {

    private static final Money AMOUNT = Money.euros("19.98");

    private static ReturnRequest approved() {
        return storedReturn(ReturnStatus.APPROVED, AMOUNT);
    }

    @Nested
    @ExtendWith(MockitoExtension.class)
    class Card {

        @Mock
        PaymentProviderPort paymentProvider;

        @Test
        void calls_the_provider_with_return_id_order_and_amount_and_builds_the_receipt() {
            ReturnRequest returnRequest = approved();
            Order order = orderPaidWith(PaymentMethod.CARD);
            given(paymentProvider.refund(returnRequest.id(), order.id(), AMOUNT)).willReturn(Mono.just("rf_xyz"));

            StepVerifier.create(new CardRefundStrategy(paymentProvider, CLOCK).refund(returnRequest, order))
                    .expectNext(new RefundReceipt(PaymentMethod.CARD, "rf_xyz", NOW))
                    .verifyComplete();
        }

        @Test
        void handles_card() {
            assertThat(new CardRefundStrategy(paymentProvider, CLOCK).method()).isEqualTo(PaymentMethod.CARD);
        }

        @Test
        void provider_error_is_propagated_unchanged() {
            ReturnRequest returnRequest = approved();
            PaymentProviderUnavailableException unavailable =
                    new PaymentProviderUnavailableException(returnRequest.id(), new RuntimeException());
            given(paymentProvider.refund(any(), any(), any())).willReturn(Mono.error(unavailable));

            StepVerifier.create(new CardRefundStrategy(paymentProvider, CLOCK)
                            .refund(returnRequest, orderPaidWith(PaymentMethod.CARD)))
                    .expectErrorSatisfies(error -> assertThat(error).isSameAs(unavailable))
                    .verify();
        }

        @Test
        void reference_too_long_is_provider_unavailable_with_the_cause() {
            ReturnRequest returnRequest = approved();
            given(paymentProvider.refund(any(), any(), any())).willReturn(Mono.just("r".repeat(5000)));

            StepVerifier.create(new CardRefundStrategy(paymentProvider, CLOCK)
                            .refund(returnRequest, orderPaidWith(PaymentMethod.CARD)))
                    .expectErrorSatisfies(error -> assertThat(error)
                            .isInstanceOf(PaymentProviderUnavailableException.class)
                            .hasCauseInstanceOf(IllegalArgumentException.class))
                    .verify();
        }

        @Test
        void the_provider_is_not_called_until_someone_subscribes() {
            new CardRefundStrategy(paymentProvider, CLOCK).refund(approved(), orderPaidWith(PaymentMethod.CARD));

            then(paymentProvider).shouldHaveNoInteractions();
        }
    }

    @Nested
    class GiftCardAndWallet {

        @Test
        void gift_card_receipt_is_gift_card_dash_return_id() {
            ReturnRequest returnRequest = approved();

            StepVerifier.create(new GiftCardRefundStrategy(CLOCK).refund(returnRequest, orderPaidWith(PaymentMethod.GIFT_CARD)))
                    .expectNext(new RefundReceipt(PaymentMethod.GIFT_CARD, "GIFT_CARD-" + returnRequest.id(), NOW))
                    .verifyComplete();
        }

        @Test
        void wallet_receipt_is_wallet_dash_return_id() {
            ReturnRequest returnRequest = approved();

            StepVerifier.create(new WalletRefundStrategy(CLOCK).refund(returnRequest, orderPaidWith(PaymentMethod.WALLET)))
                    .expectNext(new RefundReceipt(PaymentMethod.WALLET, "WALLET-" + returnRequest.id(), NOW))
                    .verifyComplete();
        }

        @Test
        void they_handle_their_own_method() {
            assertThat(new GiftCardRefundStrategy(CLOCK).method()).isEqualTo(PaymentMethod.GIFT_CARD);
            assertThat(new WalletRefundStrategy(CLOCK).method()).isEqualTo(PaymentMethod.WALLET);
        }

        /** "GIFT_CARD-" + un UUID son 46 caracteres: cabe en los 100 de RefundReceipt. */
        @Test
        void gift_card_reference_fits_the_receipt_limit() {
            assertThat(("GIFT_CARD-" + approved().id()).length()).isLessThanOrEqualTo(RefundReceipt.MAX_REFERENCE_LENGTH);
        }
    }

    @Nested
    @ExtendWith(MockitoExtension.class)
    class Factory {

        @Mock
        PaymentProviderPort paymentProvider;

        private List<RefundStrategy> allStrategies() {
            return List.of(new CardRefundStrategy(paymentProvider, CLOCK),
                    new GiftCardRefundStrategy(CLOCK), new WalletRefundStrategy(CLOCK));
        }

        @ParameterizedTest
        @EnumSource(PaymentMethod.class)
        void picks_the_strategy_of_each_method(PaymentMethod method) {
            RefundStrategyFactory factory = new RefundStrategyFactory(allStrategies());

            assertThat(factory.strategyFor(method).method()).isEqualTo(method);
        }

        @Test
        void the_order_of_the_list_does_not_matter() {
            RefundStrategyFactory factory = new RefundStrategyFactory(allStrategies().reversed());

            assertThat(factory.strategyFor(PaymentMethod.CARD)).isInstanceOf(CardRefundStrategy.class);
            assertThat(factory.strategyFor(PaymentMethod.WALLET)).isInstanceOf(WalletRefundStrategy.class);
        }

        @Test
        void fails_when_created_if_a_method_is_missing() {
            List<RefundStrategy> withoutWallet = List.of(
                    new CardRefundStrategy(paymentProvider, CLOCK), new GiftCardRefundStrategy(CLOCK));

            assertThatIllegalStateException().isThrownBy(() -> new RefundStrategyFactory(withoutWallet))
                    .withMessageContaining("WALLET");
        }

        @Test
        void fails_when_created_without_strategies() {
            assertThatIllegalStateException().isThrownBy(() -> new RefundStrategyFactory(List.of()))
                    .withMessageContaining("CARD")
                    .withMessageContaining("GIFT_CARD")
                    .withMessageContaining("WALLET");
        }

        @Test
        void fails_when_created_if_a_method_is_repeated() {
            List<RefundStrategy> twoGiftCards = List.of(new CardRefundStrategy(paymentProvider, CLOCK),
                    new GiftCardRefundStrategy(CLOCK), new GiftCardRefundStrategy(CLOCK), new WalletRefundStrategy(CLOCK));

            assertThatIllegalStateException().isThrownBy(() -> new RefundStrategyFactory(twoGiftCards))
                    .withMessageContaining("GIFT_CARD");
        }

        @Test
        void null_method_is_not_allowed() {
            RefundStrategyFactory factory = new RefundStrategyFactory(allStrategies());

            assertThatNullPointerException().isThrownBy(() -> factory.strategyFor(null));
        }
    }
}
