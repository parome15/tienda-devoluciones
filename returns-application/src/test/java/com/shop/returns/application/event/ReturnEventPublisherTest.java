package com.shop.returns.application.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willAnswer;
import static org.mockito.BDDMockito.willThrow;

import com.shop.returns.domain.event.ReturnApproved;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import reactor.test.StepVerifier;

/** Spec §4.3: publicar eventos sin bloquear el hilo que atiende la petición. */
@ExtendWith(MockitoExtension.class)
class ReturnEventPublisherTest {

    private static final ReturnApproved EVENT = new ReturnApproved(
            ReturnId.newId(), new OrderId("order-1"), Money.euros("9.99"), Instant.parse("2026-12-27T10:00:00Z"));

    @Mock
    ApplicationEventPublisher applicationEventPublisher;

    @Test
    void publishes_the_event_when_subscribed() {
        StepVerifier.create(new ReturnEventPublisher(applicationEventPublisher).publish(EVENT)).verifyComplete();

        then(applicationEventPublisher).should().publishEvent(EVENT);
    }

    @Test
    void nothing_is_published_until_someone_subscribes() {
        new ReturnEventPublisher(applicationEventPublisher).publish(EVENT);

        then(applicationEventPublisher).shouldHaveNoInteractions();
    }

    @Test
    void publishes_on_a_bounded_elastic_thread() {
        AtomicReference<String> thread = new AtomicReference<>();
        willAnswer(invocation -> {
            thread.set(Thread.currentThread().getName());
            return null;
        }).given(applicationEventPublisher).publishEvent(any(Object.class));

        StepVerifier.create(new ReturnEventPublisher(applicationEventPublisher).publish(EVENT)).verifyComplete();

        assertThat(thread.get()).startsWith("boundedElastic-");
    }

    @Test
    void listener_error_comes_out_as_an_error_signal() {
        IllegalStateException failure = new IllegalStateException("listener");
        willThrow(failure).given(applicationEventPublisher).publishEvent(any(Object.class));

        StepVerifier.create(new ReturnEventPublisher(applicationEventPublisher).publish(EVENT))
                .expectErrorSatisfies(error -> assertThat(error).isSameAs(failure))
                .verify();
    }
}
