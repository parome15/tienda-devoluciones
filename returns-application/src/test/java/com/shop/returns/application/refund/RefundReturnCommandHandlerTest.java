package com.shop.returns.application.refund;

import static com.shop.returns.application.refund.RefundTestData.orderPaidWith;
import static com.shop.returns.application.request.TestData.CLOCK;
import static com.shop.returns.application.request.TestData.NOW;
import static com.shop.returns.application.request.TestData.withNextVersion;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import com.shop.returns.application.event.ReturnEventPublisher;
import com.shop.returns.application.refund.step.CheckApprovedStep;
import com.shop.returns.application.refund.step.ExecuteRefundStep;
import com.shop.returns.application.refund.step.MarkRefundedStep;
import com.shop.returns.application.refund.step.PublishReturnRefundedStep;
import com.shop.returns.application.refund.strategy.CardRefundStrategy;
import com.shop.returns.application.refund.strategy.GiftCardRefundStrategy;
import com.shop.returns.application.refund.strategy.RefundStrategyFactory;
import com.shop.returns.application.refund.strategy.WalletRefundStrategy;
import com.shop.returns.domain.event.ReturnRefunded;
import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.OrderRepositoryPort;
import com.shop.returns.domain.port.PaymentProviderPort;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Caso de uso "reembolsar una devolución" (spec §3 y §4) con el pipeline, las estrategias y la
 * fábrica reales. Solo son mocks los ports (repositorios y proveedor de pagos) y el publicador
 * de eventos de Spring.
 */
@ExtendWith(MockitoExtension.class)
class RefundReturnCommandHandlerTest {

    private static final Money AMOUNT = Money.euros("19.98");

    @Mock
    ReturnRepositoryPort returnRepository;
    @Mock
    OrderRepositoryPort orderRepository;
    @Mock
    PaymentProviderPort paymentProvider;
    @Mock
    ApplicationEventPublisher eventPublisher;

    @Captor
    ArgumentCaptor<ReturnRequest> savedCaptor;
    @Captor
    ArgumentCaptor<ReturnRefunded> eventCaptor;

    RefundReturnCommandHandler handler;

    @BeforeEach
    void setUp() {
        RefundStrategyFactory factory = new RefundStrategyFactory(List.of(
                new CardRefundStrategy(paymentProvider, CLOCK),
                new GiftCardRefundStrategy(CLOCK),
                new WalletRefundStrategy(CLOCK)));
        handler = new RefundReturnCommandHandler(returnRepository, orderRepository,
                new CheckApprovedStep(),
                new ExecuteRefundStep(factory),
                new MarkRefundedStep(returnRepository),
                new PublishReturnRefundedStep(new ReturnEventPublisher(eventPublisher), CLOCK));
    }

    private ReturnRequest givenStored(ReturnStatus status, Money amount) {
        ReturnRequest stored = RefundTestData.storedReturn(status, amount);
        given(returnRepository.findById(stored.id())).willReturn(Mono.just(stored));
        return stored;
    }

    private ReturnRequest givenStoredWithOrder(ReturnStatus status, PaymentMethod method) {
        ReturnRequest stored = givenStored(status, AMOUNT);
        given(orderRepository.findById(stored.orderId())).willReturn(Mono.just(orderPaidWith(method)));
        return stored;
    }

    private void givenSaveWorks() {
        given(returnRepository.save(any()))
                .willAnswer(invocation -> Mono.just(withNextVersion(invocation.getArgument(0))));
    }

    private Mono<?> refund(ReturnRequest stored) {
        return handler.handle(new RefundReturnCommand(stored.id()));
    }

    // --- caso feliz ---

    @Test
    void card_refund_calls_the_provider_with_the_return_id_as_idempotency_key() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.CARD);
        given(paymentProvider.refund(stored.id(), stored.orderId(), AMOUNT)).willReturn(Mono.just("rf_abc"));
        givenSaveWorks();

        StepVerifier.create(handler.handle(new RefundReturnCommand(stored.id())))
                .assertNext(view -> {
                    assertThat(view.id()).isEqualTo(stored.id());
                    assertThat(view.status()).isEqualTo(ReturnStatus.REFUNDED);
                    assertThat(view.refund().method()).isEqualTo(PaymentMethod.CARD);
                    assertThat(view.refund().reference()).isEqualTo("rf_abc");
                    assertThat(view.refund().refundedAt()).isEqualTo(NOW);
                })
                .verifyComplete();

        then(paymentProvider).should().refund(stored.id(), stored.orderId(), AMOUNT);
    }

    @Test
    void refund_saves_the_refunded_return_with_the_version_read() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.CARD);
        given(paymentProvider.refund(any(), any(), any())).willReturn(Mono.just("rf_abc"));
        givenSaveWorks();

        StepVerifier.create(refund(stored)).expectNextCount(1).verifyComplete();

        then(returnRepository).should().save(savedCaptor.capture());
        ReturnRequest saved = savedCaptor.getValue();
        assertThat(saved.status()).isEqualTo(ReturnStatus.REFUNDED);
        assertThat(saved.version()).isEqualTo(3L);
        assertThat(saved.refund().reference()).isEqualTo("rf_abc");
    }

    @Test
    void gift_card_refund_does_not_call_the_provider() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.GIFT_CARD);
        givenSaveWorks();

        StepVerifier.create(handler.handle(new RefundReturnCommand(stored.id())))
                .assertNext(view -> {
                    assertThat(view.status()).isEqualTo(ReturnStatus.REFUNDED);
                    assertThat(view.refund().method()).isEqualTo(PaymentMethod.GIFT_CARD);
                    assertThat(view.refund().reference()).isEqualTo("GIFT_CARD-" + stored.id());
                })
                .verifyComplete();

        then(paymentProvider).shouldHaveNoInteractions();
    }

    @Test
    void wallet_refund_does_not_call_the_provider() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.WALLET);
        givenSaveWorks();

        StepVerifier.create(handler.handle(new RefundReturnCommand(stored.id())))
                .assertNext(view -> {
                    assertThat(view.status()).isEqualTo(ReturnStatus.REFUNDED);
                    assertThat(view.refund().method()).isEqualTo(PaymentMethod.WALLET);
                    assertThat(view.refund().reference()).isEqualTo("WALLET-" + stored.id());
                })
                .verifyComplete();

        then(paymentProvider).shouldHaveNoInteractions();
    }

    /** Orden del pipeline: primero el dinero, luego guardar y por último publicar. */
    @Test
    void refund_pays_then_saves_then_publishes_return_refunded() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.CARD);
        given(paymentProvider.refund(any(), any(), any())).willReturn(Mono.just("rf_abc"));
        givenSaveWorks();

        StepVerifier.create(refund(stored)).expectNextCount(1).verifyComplete();

        InOrder inOrder = inOrder(paymentProvider, returnRepository, eventPublisher);
        inOrder.verify(paymentProvider).refund(any(), any(), any());
        inOrder.verify(returnRepository).save(any());
        inOrder.verify(eventPublisher).publishEvent(eventCaptor.capture());
        ReturnRefunded event = eventCaptor.getValue();
        assertThat(event.returnId()).isEqualTo(stored.id());
        assertThat(event.orderId()).isEqualTo(stored.orderId());
        assertThat(event.refundAmount()).isEqualTo(AMOUNT);
        assertThat(event.paymentMethod()).isEqualTo(PaymentMethod.CARD);
        assertThat(event.refundReference()).isEqualTo("rf_abc");
        assertThat(event.occurredAt()).isEqualTo(NOW);
    }

    /** §9: un importe de 0,00 se reembolsa normal. */
    @Test
    void zero_amount_is_refunded_normally() {
        ReturnRequest stored = givenStored(ReturnStatus.APPROVED, Money.euros("0.00"));
        given(orderRepository.findById(stored.orderId())).willReturn(Mono.just(orderPaidWith(PaymentMethod.CARD)));
        given(paymentProvider.refund(stored.id(), stored.orderId(), Money.euros("0.00"))).willReturn(Mono.just("rf_0"));
        givenSaveWorks();

        StepVerifier.create(handler.handle(new RefundReturnCommand(stored.id())))
                .assertNext(view -> assertThat(view.status()).isEqualTo(ReturnStatus.REFUNDED))
                .verifyComplete();
    }

    // --- errores ---

    @Test
    void missing_return_is_return_not_found_without_touching_anything() {
        ReturnId id = ReturnId.newId();
        given(returnRepository.findById(id)).willReturn(Mono.empty());

        StepVerifier.create(handler.handle(new RefundReturnCommand(id)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnNotFoundException.class,
                                ex -> assertThat(ex.returnId()).isEqualTo(id)))
                .verify();

        then(orderRepository).shouldHaveNoInteractions();
        then(paymentProvider).shouldHaveNoInteractions();
        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    /** §3: el pedido tenía que existir; si no está, es un fallo interno (500), no del cliente. */
    @Test
    void missing_order_is_an_illegal_state_without_paying() {
        ReturnRequest stored = givenStored(ReturnStatus.APPROVED, AMOUNT);
        given(orderRepository.findById(stored.orderId())).willReturn(Mono.empty());

        StepVerifier.create(refund(stored))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining(stored.orderId().toString())
                        .hasMessageContaining(stored.id().toString()))
                .verify();

        then(paymentProvider).shouldHaveNoInteractions();
        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    /** F2 y §9: sin APPROVED no se llama al proveedor, no se guarda ni se publica. */
    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "REJECTED", "REFUNDED"})
    void return_not_approved_is_an_invalid_transition_and_the_provider_is_not_called(ReturnStatus current) {
        ReturnRequest stored = givenStoredWithOrder(current, PaymentMethod.CARD);

        StepVerifier.create(refund(stored))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(InvalidReturnTransitionException.class, ex -> {
                            assertThat(ex.returnId()).isEqualTo(stored.id());
                            assertThat(ex.currentStatus()).isEqualTo(current);
                            assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.REFUNDED);
                        }))
                .verify();

        then(paymentProvider).shouldHaveNoInteractions();
        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    /** F6: proveedor no disponible → el error sale tal cual, la devolución no se guarda ni se publica. */
    @Test
    void provider_unavailable_neither_saves_nor_publishes() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.CARD);
        PaymentProviderUnavailableException unavailable =
                new PaymentProviderUnavailableException(stored.id(), new RuntimeException("500"));
        given(paymentProvider.refund(any(), any(), any())).willReturn(Mono.error(unavailable));

        StepVerifier.create(refund(stored))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(unavailable))
                .verify();

        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    /** §9: el proveedor responde 200 con una referencia vacía o de 5 000 caracteres → 503, sin guardar. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 101, 5000})
    void invalid_reference_from_the_provider_is_provider_unavailable_without_saving(int length) {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.CARD);
        String reference = length == 1 ? " " : "r".repeat(length);
        given(paymentProvider.refund(any(), any(), any())).willReturn(Mono.just(reference));

        StepVerifier.create(refund(stored))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(PaymentProviderUnavailableException.class, ex -> {
                            assertThat(ex.returnId()).isEqualTo(stored.id());
                            assertThat(ex.getCause()).isInstanceOf(IllegalArgumentException.class);
                        }))
                .verify();

        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    /** F3: el conflicto de versión sale tal cual y no se publica. */
    @Test
    void version_conflict_on_save_does_not_publish() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.CARD);
        given(paymentProvider.refund(any(), any(), any())).willReturn(Mono.just("rf_abc"));
        ConcurrentReturnUpdateException conflict =
                new ConcurrentReturnUpdateException(stored.id(), new RuntimeException("versión"));
        given(returnRepository.save(any())).willReturn(Mono.error(conflict));

        StepVerifier.create(refund(stored))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(conflict))
                .verify();

        then(eventPublisher).shouldHaveNoInteractions();
    }

    /** Si falla el envío del evento, el error sale (el listener de Kafka es quien lo traga, no el handler). */
    @Test
    void error_publishing_the_event_is_propagated() {
        ReturnRequest stored = givenStoredWithOrder(ReturnStatus.APPROVED, PaymentMethod.WALLET);
        givenSaveWorks();
        IllegalStateException listenerError = new IllegalStateException("listener roto");
        org.mockito.BDDMockito.willThrow(listenerError).given(eventPublisher).publishEvent(any(Object.class));

        StepVerifier.create(refund(stored))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(listenerError))
                .verify();
    }
}
