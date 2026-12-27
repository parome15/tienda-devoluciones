package com.shop.returns.application.approve;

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

import com.shop.returns.domain.event.ReturnApproved;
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

/** Caso de uso "aprobar una devolución": carga, transición, guarda con la versión leída, publica. */
@ExtendWith(MockitoExtension.class)
class ApproveReturnCommandHandlerTest {

    @Mock
    ReturnRepositoryPort returnRepository;
    @Mock
    ApplicationEventPublisher eventPublisher;

    @Captor
    ArgumentCaptor<ReturnRequest> savedCaptor;
    @Captor
    ArgumentCaptor<ReturnApproved> eventCaptor;

    ApproveReturnCommandHandler handler;

    @BeforeEach
    void setUp() {
        handler = new ApproveReturnCommandHandler(returnRepository, new ReturnEventPublisher(eventPublisher), CLOCK);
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
    void approves_a_requested_return_and_saves_it_with_the_version_read() {
        ReturnRequest stored = givenStored(ReturnStatus.REQUESTED);
        givenSaveWorks();

        StepVerifier.create(handler.handle(new ApproveReturnCommand(stored.id())))
                .assertNext(view -> {
                    assertThat(view.id()).isEqualTo(stored.id());
                    assertThat(view.status()).isEqualTo(ReturnStatus.APPROVED);
                    assertThat(view.refundAmount()).isEqualTo(stored.refundAmount());
                    assertThat(view.rejectionReason()).isNull();
                })
                .verifyComplete();

        then(returnRepository).should().save(savedCaptor.capture());
        assertThat(savedCaptor.getValue().status()).isEqualTo(ReturnStatus.APPROVED);
        assertThat(savedCaptor.getValue().version()).isEqualTo(3L);
    }

    @Test
    void publishes_return_approved_after_saving() {
        ReturnRequest stored = givenStored(ReturnStatus.REQUESTED);
        givenSaveWorks();

        StepVerifier.create(handler.handle(new ApproveReturnCommand(stored.id()))).expectNextCount(1).verifyComplete();

        InOrder inOrder = inOrder(returnRepository, eventPublisher);
        inOrder.verify(returnRepository).save(any());
        inOrder.verify(eventPublisher).publishEvent(eventCaptor.capture());
        ReturnApproved event = eventCaptor.getValue();
        assertThat(event.returnId()).isEqualTo(stored.id());
        assertThat(event.orderId()).isEqualTo(stored.orderId());
        assertThat(event.refundAmount()).isEqualTo(stored.refundAmount());
        assertThat(event.occurredAt()).isEqualTo(NOW);
    }

    @Test
    void fails_with_return_not_found_when_it_does_not_exist() {
        ReturnId id = ReturnId.newId();
        given(returnRepository.findById(id)).willReturn(Mono.empty());

        StepVerifier.create(handler.handle(new ApproveReturnCommand(id)))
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

        StepVerifier.create(handler.handle(new ApproveReturnCommand(stored.id())))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(InvalidReturnTransitionException.class, ex -> {
                            assertThat(ex.currentStatus()).isEqualTo(current);
                            assertThat(ex.targetStatus()).isEqualTo(ReturnStatus.APPROVED);
                        }))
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

        StepVerifier.create(handler.handle(new ApproveReturnCommand(stored.id())))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(conflict))
                .verify();

        then(eventPublisher).shouldHaveNoInteractions();
    }
}
