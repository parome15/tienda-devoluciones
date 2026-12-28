package com.shop.returns.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.shop.returns.domain.event.ReturnApproved;
import com.shop.returns.domain.event.ReturnEvent;
import com.shop.returns.domain.event.ReturnRefunded;
import com.shop.returns.domain.event.ReturnRejected;
import com.shop.returns.domain.event.ReturnRequested;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.Message;

/**
 * Spec §5.2 (etapa 3) y §2.3 (etapa 5): el Observer hacia Kafka. Envía el record Avro del evento,
 * con la clave = id de la devolución, y un fallo al enviar no se propaga y queda en el log.
 */
@ExtendWith(MockitoExtension.class)
class ReturnEventKafkaListenerTest {

    private static final ReturnId RETURN_ID = ReturnId.of("3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final OrderId ORDER_ID = new OrderId("order-1001");
    private static final Instant AT = Instant.parse("2026-12-27T10:15:30Z");
    private static final Money AMOUNT = Money.euros("59.90");

    @Mock
    StreamBridge streamBridge;

    ListAppender<ILoggingEvent> logs;
    Logger logger;

    @BeforeEach
    void captureLogs() {
        logger = (Logger) LoggerFactory.getLogger(ReturnEventKafkaListener.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(logs);
    }

    /** El mensaje de cada evento lo prueba {@link ReturnEventAvroMapperTest}; aquí, que se envía ese. */
    @Test
    void the_payload_is_the_avro_record_of_the_mapper() {
        given(streamBridge.send(any(), any(Object.class))).willReturn(true);
        ReturnEvent event = new ReturnApproved(RETURN_ID, ORDER_ID, AMOUNT, AT);

        new ReturnEventKafkaListener(streamBridge).on(event);

        assertThat(sentMessage().getPayload())
                .isInstanceOf(ReturnEventRecord.class)
                .isEqualTo(ReturnEventAvroMapper.toRecord(event));
    }

    // --- envío ---

    @SuppressWarnings("unchecked")
    private Message<ReturnEventRecord> sentMessage() {
        ArgumentCaptor<Message<ReturnEventRecord>> captor = ArgumentCaptor.forClass(Message.class);
        then(streamBridge).should().send(eq(ReturnEventKafkaListener.BINDING), captor.capture());
        return captor.getValue();
    }

    @Test
    void sends_to_the_return_events_binding_with_the_return_id_as_key() {
        given(streamBridge.send(any(), any(Object.class))).willReturn(true);
        ReturnEvent event = new ReturnRefunded(RETURN_ID, ORDER_ID, AMOUNT, PaymentMethod.WALLET, "WALLET-x", AT);

        new ReturnEventKafkaListener(streamBridge).on(event);

        Message<ReturnEventRecord> sent = sentMessage();
        assertThat(ReturnEventKafkaListener.BINDING).isEqualTo("returnEvents");
        assertThat((byte[]) sent.getHeaders().get(KafkaHeaders.KEY))
                .isEqualTo(RETURN_ID.toString().getBytes(StandardCharsets.UTF_8));
        assertThat(sent.getPayload()).isEqualTo(ReturnEventAvroMapper.toRecord(event));
        assertThat(logs.list).noneMatch(log -> log.getLevel() == Level.ERROR);
    }

    @Test
    void every_event_of_the_same_return_has_the_same_key() {
        given(streamBridge.send(any(), any(Object.class))).willReturn(true);
        ReturnEventKafkaListener listener = new ReturnEventKafkaListener(streamBridge);

        listener.on(new ReturnRequested(RETURN_ID, ORDER_ID, AMOUNT, AT));
        listener.on(new ReturnRejected(RETURN_ID, ORDER_ID, "motivo", AT));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Message<ReturnEventRecord>> captor = ArgumentCaptor.forClass(Message.class);
        then(streamBridge).should(org.mockito.Mockito.times(2)).send(eq("returnEvents"), captor.capture());
        assertThat(captor.getAllValues())
                .extracting(message -> new String((byte[]) message.getHeaders().get(KafkaHeaders.KEY), StandardCharsets.UTF_8))
                .containsOnly(RETURN_ID.toString());
    }

    /** §5.2 y §9: Kafka no acepta el envío → no se propaga y queda un log.error con el tipo y el id. */
    @Test
    void send_returning_false_is_not_propagated_and_is_logged_as_error() {
        given(streamBridge.send(any(), any(Object.class))).willReturn(false);
        ReturnEventKafkaListener listener = new ReturnEventKafkaListener(streamBridge);

        assertThatCode(() -> listener.on(new ReturnApproved(RETURN_ID, ORDER_ID, AMOUNT, AT)))
                .doesNotThrowAnyException();

        assertThat(logs.list).singleElement().satisfies(log -> {
            assertThat(log.getLevel()).isEqualTo(Level.ERROR);
            assertThat(log.getFormattedMessage()).contains("ReturnApproved").contains(RETURN_ID.toString());
        });
    }

    @Test
    void send_throwing_is_not_propagated_and_is_logged_as_error_with_the_cause() {
        given(streamBridge.send(any(), any(Object.class))).willThrow(new IllegalStateException("broker caído"));
        ReturnEventKafkaListener listener = new ReturnEventKafkaListener(streamBridge);

        assertThatCode(() -> listener.on(new ReturnRejected(RETURN_ID, ORDER_ID, "motivo", AT)))
                .doesNotThrowAnyException();

        assertThat(logs.list).singleElement().satisfies(log -> {
            assertThat(log.getLevel()).isEqualTo(Level.ERROR);
            assertThat(log.getFormattedMessage()).contains("ReturnRejected").contains(RETURN_ID.toString());
            assertThat(log.getThrowableProxy().getMessage()).isEqualTo("broker caído");
        });
    }
}
