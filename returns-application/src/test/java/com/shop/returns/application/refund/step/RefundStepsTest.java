package com.shop.returns.application.refund.step;

import static com.shop.returns.application.refund.RefundTestData.orderPaidWith;
import static com.shop.returns.application.refund.RefundTestData.storedReturn;
import static com.shop.returns.application.request.TestData.CLOCK;
import static com.shop.returns.application.request.TestData.NOW;
import static com.shop.returns.application.request.TestData.withNextVersion;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

import com.shop.returns.application.event.ReturnEventPublisher;
import com.shop.returns.application.refund.RefundContext;
import com.shop.returns.application.refund.strategy.RefundStrategy;
import com.shop.returns.application.refund.strategy.RefundStrategyFactory;
import com.shop.returns.domain.event.ReturnRefunded;
import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Spec §4.1: cada paso del pipeline de reembolso por separado. */
class RefundStepsTest {

    private static final Money AMOUNT = Money.euros("19.98");
    private static final RefundReceipt RECEIPT = new RefundReceipt(PaymentMethod.CARD, "rf_1", NOW);

    private static RefundContext context(ReturnStatus status) {
        return RefundContext.start(storedReturn(status, AMOUNT), orderPaidWith(PaymentMethod.CARD));
    }

    @Nested
    class CheckApproved {

        private final CheckApprovedStep step = new CheckApprovedStep();

        @Test
        void approved_return_passes_the_same_context() {
            RefundContext context = context(ReturnStatus.APPROVED);

            StepVerifier.create(step.apply(context)).expectNext(context).verifyComplete();
        }

        @ParameterizedTest
        @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "REJECTED", "REFUNDED"})
        void return_not_approved_fails_with_invalid_transition_to_refunded(ReturnStatus current) {
            RefundContext context = context(current);

            StepVerifier.create(step.apply(context))
                    .expectErrorSatisfies(error -> assertThat(error)
                            .isInstanceOfSatisfying(InvalidReturnTransitionException.class, ex -> {
                                assertThat(ex.currentStatus()).isEqualTo(current);
                                assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.REFUNDED);
                            }))
                    .verify();
        }
    }

    @Nested
    @ExtendWith(MockitoExtension.class)
    class ExecuteRefund {

        @Mock
        RefundStrategyFactory factory;
        @Mock
        RefundStrategy strategy;

        @ParameterizedTest
        @EnumSource(PaymentMethod.class)
        void uses_the_strategy_of_the_order_payment_method_and_stores_the_receipt(PaymentMethod method) {
            RefundContext context = RefundContext.start(storedReturn(ReturnStatus.APPROVED, AMOUNT), orderPaidWith(method));
            RefundReceipt receipt = new RefundReceipt(method, "ref", NOW);
            given(factory.strategyFor(method)).willReturn(strategy);
            given(strategy.refund(context.returnRequest(), context.order())).willReturn(Mono.just(receipt));

            StepVerifier.create(new ExecuteRefundStep(factory).apply(context))
                    .assertNext(next -> {
                        assertThat(next.receipt()).isEqualTo(receipt);
                        assertThat(next.returnRequest()).isEqualTo(context.returnRequest());
                        assertThat(next.order()).isEqualTo(context.order());
                    })
                    .verifyComplete();

            assertThat(context.receipt()).as("el contexto original no cambia").isNull();
        }

        @Test
        void strategy_error_is_propagated() {
            RefundContext context = context(ReturnStatus.APPROVED);
            IllegalStateException failure = new IllegalStateException("proveedor");
            given(factory.strategyFor(PaymentMethod.CARD)).willReturn(strategy);
            given(strategy.refund(any(), any())).willReturn(Mono.error(failure));

            StepVerifier.create(new ExecuteRefundStep(factory).apply(context))
                    .expectErrorSatisfies(error -> assertThat(error).isSameAs(failure))
                    .verify();
        }

        @Test
        void nothing_happens_until_someone_subscribes() {
            RefundContext context = context(ReturnStatus.APPROVED);

            new ExecuteRefundStep(factory).apply(context);

            then(factory).shouldHaveNoInteractions();
        }
    }

    @Nested
    @ExtendWith(MockitoExtension.class)
    class MarkRefunded {

        @Mock
        ReturnRepositoryPort returnRepository;

        @Test
        void saves_the_refunded_return_with_the_receipt_and_version_read() {
            RefundContext context = context(ReturnStatus.APPROVED).withReceipt(RECEIPT);
            given(returnRepository.save(any()))
                    .willAnswer(invocation -> Mono.just(withNextVersion(invocation.getArgument(0))));

            StepVerifier.create(new MarkRefundedStep(returnRepository).apply(context))
                    .assertNext(next -> {
                        assertThat(next.returnRequest().status()).isEqualTo(ReturnStatus.REFUNDED);
                        assertThat(next.returnRequest().refund()).isEqualTo(RECEIPT);
                        assertThat(next.returnRequest().version()).isEqualTo(4L);
                        assertThat(next.receipt()).isEqualTo(RECEIPT);
                    })
                    .verifyComplete();

            ArgumentCaptor<ReturnRequest> saved = ArgumentCaptor.forClass(ReturnRequest.class);
            then(returnRepository).should().save(saved.capture());
            assertThat(saved.getValue().version()).isEqualTo(3L);
        }

        @Test
        void version_conflict_is_propagated() {
            RefundContext context = context(ReturnStatus.APPROVED).withReceipt(RECEIPT);
            ConcurrentReturnUpdateException conflict =
                    new ConcurrentReturnUpdateException(context.returnRequest().id(), new RuntimeException());
            given(returnRepository.save(any())).willReturn(Mono.error(conflict));

            StepVerifier.create(new MarkRefundedStep(returnRepository).apply(context))
                    .expectErrorSatisfies(error -> assertThat(error).isSameAs(conflict))
                    .verify();
        }

        /** Defensa en profundidad: aunque se saltara CheckApprovedStep, el dominio no deja reembolsar. */
        @Test
        void return_not_approved_is_not_saved() {
            RefundContext context = context(ReturnStatus.REFUNDED).withReceipt(RECEIPT);

            StepVerifier.create(new MarkRefundedStep(returnRepository).apply(context))
                    .expectError(InvalidReturnTransitionException.class)
                    .verify();

            then(returnRepository).should(never()).save(any());
        }
    }

    @Nested
    @ExtendWith(MockitoExtension.class)
    class PublishReturnRefunded {

        @Mock
        ApplicationEventPublisher eventPublisher;

        @Test
        void publishes_return_refunded_of_the_saved_return_and_returns_the_context() {
            ReturnRequest refunded = storedReturn(ReturnStatus.APPROVED, AMOUNT).refund(RECEIPT);
            RefundContext context = context(ReturnStatus.APPROVED).withReceipt(RECEIPT).withReturnRequest(refunded);
            PublishReturnRefundedStep step = new PublishReturnRefundedStep(new ReturnEventPublisher(eventPublisher), CLOCK);

            StepVerifier.create(step.apply(context)).expectNext(context).verifyComplete();

            ArgumentCaptor<ReturnRefunded> event = ArgumentCaptor.forClass(ReturnRefunded.class);
            then(eventPublisher).should().publishEvent(event.capture());
            assertThat(event.getValue().returnId()).isEqualTo(refunded.id());
            assertThat(event.getValue().refundReference()).isEqualTo("rf_1");
            assertThat(event.getValue().paymentMethod()).isEqualTo(PaymentMethod.CARD);
            assertThat(event.getValue().refundAmount()).isEqualTo(AMOUNT);
            assertThat(event.getValue().occurredAt()).isEqualTo(NOW);
        }

        /** Si la devolución del contexto no está reembolsada, no se publica nada. */
        @Test
        void return_not_refunded_is_not_published() {
            RefundContext context = context(ReturnStatus.APPROVED).withReceipt(RECEIPT);
            PublishReturnRefundedStep step = new PublishReturnRefundedStep(new ReturnEventPublisher(eventPublisher), CLOCK);

            StepVerifier.create(step.apply(context)).expectError(IllegalArgumentException.class).verify();

            then(eventPublisher).shouldHaveNoInteractions();
        }
    }
}
