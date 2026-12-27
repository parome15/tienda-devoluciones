package com.shop.returns.application.reject;

import static com.shop.returns.application.request.TestData.CLOCK;
import static com.shop.returns.application.request.TestData.NOW;
import static com.shop.returns.application.request.TestData.storedReturn;
import static com.shop.returns.application.request.TestData.withNextVersion;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;

import com.shop.returns.domain.event.ReturnRejected;
import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import com.shop.returns.application.event.ReturnEventPublisher;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Caso de uso "rechazar una devolución": carga, transición con motivo, guarda con la versión leída, publica. */
@ExtendWith(MockitoExtension.class)
class RejectReturnCommandHandlerTest {

    private static final String REASON = "El producto se ha usado";

    @Mock
    ReturnRepositoryPort returnRepository;
    @Mock
    ApplicationEventPublisher eventPublisher;

    @Captor
    ArgumentCaptor<ReturnRequest> savedCaptor;
    @Captor
    ArgumentCaptor<ReturnRejected> eventCaptor;

    RejectReturnCommandHandler handler;

    @BeforeEach
    void setUp() {
        handler = new RejectReturnCommandHandler(returnRepository, new ReturnEventPublisher(eventPublisher), CLOCK);
    }

    private ReturnRequest givenStored(ReturnStatus status) {
        ReturnRequest stored = storedReturn(status);
        given(returnRepository.findById(stored.id())).willReturn(Mono.just(stored));
        return stored;
    }

    private void givenSaveWorks() {
        given(returnRepository.save(any())).willAnswer(invocation -> Mono.just(withNextVersion(invocation.getArgument(0))));
    }

    @Test
    void rejects_a_requested_return_and_saves_it_with_the_reason_and_the_version_read() {
        ReturnRequest stored = givenStored(ReturnStatus.REQUESTED);
        givenSaveWorks();

        StepVerifier.create(handler.handle(new RejectReturnCommand(stored.id(), REASON)))
                .assertNext(view -> {
                    assertThat(view.id()).isEqualTo(stored.id());
                    assertThat(view.status()).isEqualTo(ReturnStatus.REJECTED);
                    assertThat(view.rejectionReason()).isEqualTo(REASON);
                })
                .verifyComplete();

        then(returnRepository).should().save(savedCaptor.capture());
        assertThat(savedCaptor.getValue().status()).isEqualTo(ReturnStatus.REJECTED);
        assertThat(savedCaptor.getValue().rejectionReason()).isEqualTo(REASON);
        assertThat(savedCaptor.getValue().version()).isEqualTo(3L);
    }

    @Test
    void saves_the_reason_without_surrounding_spaces() {
        ReturnRequest stored = givenStored(ReturnStatus.REQUESTED);
        givenSaveWorks();

        StepVerifier.create(handler.handle(new RejectReturnCommand(stored.id(), "  " + REASON + "\n")))
                .assertNext(view -> assertThat(view.rejectionReason()).isEqualTo(REASON))
                .verifyComplete();
    }

    @Test
    void publishes_return_rejected_after_saving() {
        ReturnRequest stored = givenStored(ReturnStatus.REQUESTED);
        givenSaveWorks();

        StepVerifier.create(handler.handle(new RejectReturnCommand(stored.id(), REASON))).expectNextCount(1).verifyComplete();

        InOrder inOrder = inOrder(returnRepository, eventPublisher);
        inOrder.verify(returnRepository).save(any());
        inOrder.verify(eventPublisher).publishEvent(eventCaptor.capture());
        ReturnRejected event = eventCaptor.getValue();
        assertThat(event.returnId()).isEqualTo(stored.id());
        assertThat(event.orderId()).isEqualTo(stored.orderId());
        assertThat(event.rejectionReason()).isEqualTo(REASON);
        assertThat(event.occurredAt()).isEqualTo(NOW);
    }

    @Test
    void fails_with_return_not_found_when_it_does_not_exist() {
        ReturnId id = ReturnId.newId();
        given(returnRepository.findById(id)).willReturn(Mono.empty());

        StepVerifier.create(handler.handle(new RejectReturnCommand(id, REASON)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnNotFoundException.class,
                                ex -> assertThat(ex.returnId()).isEqualTo(id)))
                .verify();

        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"APPROVED", "REJECTED", "REFUNDED"})
    void transition_not_allowed_neither_saves_nor_publishes(ReturnStatus current) {
        ReturnRequest stored = givenStored(current);

        StepVerifier.create(handler.handle(new RejectReturnCommand(stored.id(), REASON)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(InvalidReturnTransitionException.class, ex -> {
                            assertThat(ex.currentStatus()).isEqualTo(current);
                            assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.REJECTED);
                        }))
                .verify();

        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    /** Si el motivo llegara en blanco (la API ya lo para con un 400), el dominio lo rechaza y no se guarda nada. */
    @Test
    void blank_reason_neither_saves_nor_publishes() {
        ReturnRequest stored = givenStored(ReturnStatus.REQUESTED);

        StepVerifier.create(handler.handle(new RejectReturnCommand(stored.id(), "\u2003")))
                .expectError(IllegalArgumentException.class)
                .verify();

        then(returnRepository).should(never()).save(any());
        then(eventPublisher).shouldHaveNoInteractions();
    }

    @Test
    void version_conflict_on_save_does_not_publish() {
        ReturnRequest stored = givenStored(ReturnStatus.REQUESTED);
        ConcurrentReturnUpdateException conflict =
                new ConcurrentReturnUpdateException(stored.id(), new RuntimeException("versión"));
        given(returnRepository.save(any())).willReturn(Mono.error(conflict));

        StepVerifier.create(handler.handle(new RejectReturnCommand(stored.id(), REASON)))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(conflict))
                .verify();

        then(eventPublisher).shouldHaveNoInteractions();
    }
}
