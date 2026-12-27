package com.shop.returns.application.request;

import static com.shop.returns.application.request.TestData.CLOCK;
import static com.shop.returns.application.request.TestData.NOW;
import static com.shop.returns.application.request.TestData.ORDER_ID;
import static com.shop.returns.application.request.TestData.SHOES;
import static com.shop.returns.application.request.TestData.TSHIRT;
import static com.shop.returns.application.request.TestData.command;
import static com.shop.returns.application.request.TestData.deliveredOrder;
import static com.shop.returns.application.request.TestData.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import com.shop.returns.application.request.validation.ReturnRequestValidator;
import com.shop.returns.domain.event.ReturnRequested;
import com.shop.returns.domain.exception.OrderNotFoundException;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.OrderRepositoryPort;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.shop.returns.application.event.ReturnEventPublisher;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Caso de uso "solicitar una devolución": carga, valida, guarda, publica y devuelve la vista. */
@ExtendWith(MockitoExtension.class)
class RequestReturnCommandHandlerTest {

    @Mock
    OrderRepositoryPort orderRepository;
    @Mock
    ReturnRepositoryPort returnRepository;
    @Mock
    ReturnRequestValidator firstValidator;
    @Mock
    ReturnRequestValidator secondValidator;
    @Mock
    ApplicationEventPublisher eventPublisher;

    @Captor
    ArgumentCaptor<ReturnRequest> savedCaptor;
    @Captor
    ArgumentCaptor<ReturnRequested> eventCaptor;

    RequestReturnCommandHandler handler;

    private final Order order = deliveredOrder();

    @BeforeEach
    void setUp() {
        handler = new RequestReturnCommandHandler(
                orderRepository, returnRepository, List.of(firstValidator, secondValidator),
                new ReturnEventPublisher(eventPublisher), CLOCK);
    }

    private void givenOrderExistsAndRulesPass(RequestReturnCommand command) {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order));
        given(firstValidator.validate(order, command)).willReturn(Mono.empty());
        given(secondValidator.validate(order, command)).willReturn(Mono.empty());
        // El repositorio devuelve lo guardado con la versión que pone MongoDB
        given(returnRepository.save(any())).willAnswer(invocation -> {
            ReturnRequest toSave = invocation.getArgument(0);
            return Mono.just(new ReturnRequest(toSave.id(), toSave.orderId(), toSave.lines(), toSave.status(),
                    toSave.refundAmount(), toSave.rejectionReason(), toSave.refund(), toSave.requestedAt(), 0L));
        });
    }

    @Test
    void saves_return_in_requested_with_refund_and_clock_time() {
        RequestReturnCommand command = command(line(SHOES, 1), line(TSHIRT, 2));
        givenOrderExistsAndRulesPass(command);

        StepVerifier.create(handler.handle(command))
                .assertNext(view -> {
                    assertThat(view.orderId()).isEqualTo(ORDER_ID);
                    assertThat(view.status()).isEqualTo(ReturnStatus.REQUESTED);
                    assertThat(view.refundAmount()).isEqualTo(Money.euros("79.88"));
                    assertThat(view.requestedAt()).isEqualTo(NOW);
                    assertThat(view.lines()).isEqualTo(command.lines());
                })
                .verifyComplete();

        then(returnRepository).should().save(savedCaptor.capture());
        ReturnRequest saved = savedCaptor.getValue();
        assertThat(saved.status()).isEqualTo(ReturnStatus.REQUESTED);
        assertThat(saved.refundAmount()).isEqualTo(Money.euros("79.88"));
        assertThat(saved.requestedAt()).isEqualTo(NOW);
        assertThat(saved.version()).isNull();
    }

    @Test
    void refund_with_decimals_is_exact() {
        RequestReturnCommand command = command(line(TSHIRT, 3));
        givenOrderExistsAndRulesPass(command);

        StepVerifier.create(handler.handle(command))
                .assertNext(view -> assertThat(view.refundAmount()).isEqualTo(Money.euros("29.97")))
                .verifyComplete();
    }

    @Test
    void publishes_return_requested_with_saved_data() {
        RequestReturnCommand command = command(line(TSHIRT, 1));
        givenOrderExistsAndRulesPass(command);

        StepVerifier.create(handler.handle(command))
                .assertNext(view -> {
                    then(eventPublisher).should().publishEvent(eventCaptor.capture());
                    ReturnRequested event = eventCaptor.getValue();
                    assertThat(event.returnId()).isEqualTo(view.id());
                    assertThat(event.orderId()).isEqualTo(ORDER_ID);
                    assertThat(event.refundAmount()).isEqualTo(Money.euros("9.99"));
                    assertThat(event.occurredAt()).isEqualTo(NOW);
                })
                .verifyComplete();
    }

    @Test
    void publishes_event_only_after_saving() {
        RequestReturnCommand command = command(line(TSHIRT, 1));
        givenOrderExistsAndRulesPass(command);

        StepVerifier.create(handler.handle(command)).expectNextCount(1).verifyComplete();

        InOrder inOrder = inOrder(firstValidator, secondValidator, returnRepository, eventPublisher);
        inOrder.verify(firstValidator).validate(order, command);
        inOrder.verify(secondValidator).validate(order, command);
        inOrder.verify(returnRepository).save(any());
        inOrder.verify(eventPublisher).publishEvent(any(ReturnRequested.class));
    }

    @Test
    void fails_with_order_not_found_when_order_does_not_exist() {
        RequestReturnCommand command = command(line(SHOES, 1));
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.empty());

        StepVerifier.create(handler.handle(command))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(OrderNotFoundException.class,
                                ex -> assertThat(ex.orderId()).isEqualTo(ORDER_ID)))
                .verify();

        then(firstValidator).shouldHaveNoInteractions();
        then(secondValidator).shouldHaveNoInteractions();
        then(returnRepository).shouldHaveNoInteractions();
        then(eventPublisher).shouldHaveNoInteractions();
    }

    @Test
    void does_not_save_nor_publish_when_a_rule_fails() {
        RequestReturnCommand command = command(line(SHOES, 1));
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order));
        given(firstValidator.validate(order, command)).willReturn(Mono.empty());
        given(secondValidator.validate(order, command)).willReturn(Mono.error(
                new ReturnRuleViolationException(ReturnRule.QUANTITY_EXCEEDED, "demasiadas")));

        StepVerifier.create(handler.handle(command))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnRuleViolationException.class,
                                ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.QUANTITY_EXCEEDED)))
                .verify();

        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    @Test
    void chain_stops_at_the_first_failing_rule() {
        RequestReturnCommand command = command(line(SHOES, 1));
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order));
        given(firstValidator.validate(order, command)).willReturn(Mono.error(
                new ReturnRuleViolationException(ReturnRule.ORDER_NOT_DELIVERED, "sin entregar")));

        StepVerifier.create(handler.handle(command))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnRuleViolationException.class,
                                ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.ORDER_NOT_DELIVERED)))
                .verify();

        then(secondValidator).shouldHaveNoInteractions();
        then(returnRepository).shouldHaveNoInteractions();
        then(eventPublisher).shouldHaveNoInteractions();
    }
}
