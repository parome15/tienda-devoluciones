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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Spec §5.2: el Observer hacia Kafka. El mensaje de cada evento, la clave (= id de la devolución)
 * y que un fallo al enviar no se propague y quede en el log.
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(ReturnEventMessage message) {
        JsonMapper mapper = JsonMapper.builder().build();
        return mapper.readValue(mapper.writeValueAsString(message), Map.class);
    }

    // --- el mensaje de cada evento ---

    @Test
    void return_requested_message_has_only_the_amount() {
        ReturnEventMessage message = ReturnEventMessage.from(new ReturnRequested(RETURN_ID, ORDER_ID, AMOUNT, AT));

        assertThat(json(message)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnRequested",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "refundAmount", "59.90",
                "currency", "EUR",
                "occurredAt", "2026-12-27T10:15:30Z"));
    }

    @Test
    void return_approved_message_has_only_the_amount() {
        ReturnEventMessage message = ReturnEventMessage.from(new ReturnApproved(RETURN_ID, ORDER_ID, AMOUNT, AT));

        assertThat(json(message)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnApproved",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "refundAmount", "59.90",
                "currency", "EUR",
                "occurredAt", "2026-12-27T10:15:30Z"));
    }

    @Test
    void return_rejected_message_has_the_reason_instead_of_the_refund_fields() {
        ReturnEventMessage message =
                ReturnEventMessage.from(new ReturnRejected(RETURN_ID, ORDER_ID, "Producto usado", AT));

        assertThat(json(message)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnRejected",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "rejectionReason", "Producto usado",
                "occurredAt", "2026-12-27T10:15:30Z"));
    }

    @Test
    void return_refunded_message_is_the_one_of_the_spec() {
        ReturnEventMessage message = ReturnEventMessage.from(
                new ReturnRefunded(RETURN_ID, ORDER_ID, AMOUNT, PaymentMethod.CARD, "rf_abc", AT));

        assertThat(json(message)).containsExactlyInAnyOrderEntriesOf(Map.of(
                "eventType", "ReturnRefunded",
                "returnId", RETURN_ID.toString(),
                "orderId", "order-1001",
                "refundAmount", "59.90",
                "currency", "EUR",
                "paymentMethod", "CARD",
                "refundReference", "rf_abc",
                "occurredAt", "2026-12-27T10:15:30Z"));
    }

    @Test
    void amount_keeps_two_decimals() {
        ReturnEventMessage message =
                ReturnEventMessage.from(new ReturnApproved(RETURN_ID, ORDER_ID, Money.euros("10"), AT));

        assertThat(message.refundAmount()).isEqualTo("10.00");
    }

    // --- envío ---

    @SuppressWarnings("unchecked")
    private Message<ReturnEventMessage> sentMessage() {
        ArgumentCaptor<Message<ReturnEventMessage>> captor = ArgumentCaptor.forClass(Message.class);
        then(streamBridge).should().send(eq(ReturnEventKafkaListener.BINDING), captor.capture());
        return captor.getValue();
    }

    @Test
    void sends_to_the_return_events_binding_with_the_return_id_as_key() {
        given(streamBridge.send(any(), any(Object.class))).willReturn(true);
        ReturnEvent event = new ReturnRefunded(RETURN_ID, ORDER_ID, AMOUNT, PaymentMethod.WALLET, "WALLET-x", AT);

        new ReturnEventKafkaListener(streamBridge).on(event);

        Message<ReturnEventMessage> sent = sentMessage();
        assertThat(ReturnEventKafkaListener.BINDING).isEqualTo("returnEvents");
        assertThat((byte[]) sent.getHeaders().get(KafkaHeaders.KEY))
                .isEqualTo(RETURN_ID.toString().getBytes(StandardCharsets.UTF_8));
        assertThat(sent.getPayload()).isEqualTo(ReturnEventMessage.from(event));
        assertThat(logs.list).noneMatch(log -> log.getLevel() == Level.ERROR);
    }

    @Test
    void every_event_of_the_same_return_has_the_same_key() {
        given(streamBridge.send(any(), any(Object.class))).willReturn(true);
        ReturnEventKafkaListener listener = new ReturnEventKafkaListener(streamBridge);

        listener.on(new ReturnRequested(RETURN_ID, ORDER_ID, AMOUNT, AT));
        listener.on(new ReturnRejected(RETURN_ID, ORDER_ID, "motivo", AT));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Message<ReturnEventMessage>> captor = ArgumentCaptor.forClass(Message.class);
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
