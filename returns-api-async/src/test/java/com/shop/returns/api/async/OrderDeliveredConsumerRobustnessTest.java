package com.shop.returns.api.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.times;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import com.shop.returns.application.order.RecordDeliveredOrderCommandHandler;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.support.MessageBuilder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spec etapa 4 §4, §6 y §8, tras la revisión: tiempo máximo por intento ({@code attempt-timeout}),
 * nada de lo que pase al leer un mensaje corta el {@code Flux}, y los logs no llevan datos del
 * mensaje (ni el cuerpo, ni los mensajes de los errores, ni las cabeceras de la DLQ).
 */
@ExtendWith(MockitoExtension.class)
class OrderDeliveredConsumerRobustnessTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String KEY = "order-2001";
    /** Un dato del mensaje que nunca debe acabar en un log. */
    private static final String SECRET = "dato-secreto-del-cliente";

    @Mock
    RecordDeliveredOrderCommandHandler handler;
    @Mock
    StreamBridge streamBridge;
    @Captor
    ArgumentCaptor<Message<byte[]>> dlqCaptor;

    LogCapture logs;

    @BeforeEach
    void captureLogs() {
        logs = new LogCapture(OrderDeliveredConsumer.class);
    }

    @AfterEach
    void stopCapturingLogs() {
        logs.close();
    }

    private OrderDeliveredConsumer consumer(int maxAttempts, Duration initialBackoff, Duration attemptTimeout) {
        return new OrderDeliveredConsumer(handler, new OrderDeliveredMapper(), streamBridge, JsonMapper.builder().build(),
                new OrderConsumerProperties(maxAttempts, initialBackoff, attemptTimeout));
    }

    private OrderDeliveredConsumer consumer() {
        return consumer(3, Duration.ofMillis(1), Duration.ofSeconds(5));
    }

    private static Message<byte[]> message(String body, String key) {
        MessageBuilder<byte[]> builder = MessageBuilder.withPayload(body.getBytes(StandardCharsets.UTF_8));
        if (key != null) {
            builder.setHeader(KafkaHeaders.RECEIVED_KEY, key.getBytes(StandardCharsets.UTF_8));
        }
        return builder.build();
    }

    private static Message<byte[]> valid(String orderId, String key) {
        return message(OrderDeliveredConsumerTest.json(orderId), key);
    }

    @SafeVarargs
    private void consume(OrderDeliveredConsumer theConsumer, Message<byte[]>... messages) {
        StepVerifier.create(theConsumer.apply(Flux.just(messages))).expectComplete().verify(TIMEOUT);
    }

    private static String header(Message<?> message, String name) {
        return (String) message.getHeaders().get(name);
    }

    private List<String> allLogText() {
        return logs.events().stream().map(LogCapture::fullText).toList();
    }

    // --- attempt-timeout (§6) ---

    @Test
    void a_handler_that_never_answers_times_out_in_each_attempt_and_ends_in_the_dlq() {
        given(handler.handle(any())).willReturn(Mono.never());
        given(streamBridge.send(eq(OrderDeliveredConsumer.DLQ_BINDING), any())).willReturn(true);

        // Tiempo virtual: 3 intentos de 10 s más las esperas (500 ms y 1 s, con jitter) sin esperar de verdad
        StepVerifier.withVirtualTime(() -> consumer(3, Duration.ofMillis(500), Duration.ofSeconds(10))
                        .apply(Flux.just(valid(KEY, KEY))))
                .expectSubscription()
                // A los 29 s aún no ha terminado: ya han empezado los 3 intentos, pero el tercero no ha agotado sus 10 s
                .expectNoEvent(Duration.ofSeconds(29))
                .then(() -> then(handler).should(times(3)).handle(any()))
                .thenAwait(Duration.ofMinutes(1))
                .expectComplete()
                .verify(TIMEOUT);

        then(handler).should(times(3)).handle(any());
        then(streamBridge).should().send(eq(OrderDeliveredConsumer.DLQ_BINDING), dlqCaptor.capture());
        assertThat(header(dlqCaptor.getValue(), OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("RETRIES_EXHAUSTED");
        assertThat(header(dlqCaptor.getValue(), OrderDeliveredConsumer.HEADER_EXCEPTION))
                .isEqualTo(TimeoutException.class.getName());
    }

    @Test
    void the_timeout_is_per_attempt_so_a_retry_that_answers_saves_the_order() {
        given(handler.handle(any())).willReturn(Mono.never(), Mono.empty());

        StepVerifier.withVirtualTime(() -> consumer(3, Duration.ofMillis(500), Duration.ofSeconds(10))
                        .apply(Flux.just(valid(KEY, KEY))))
                .expectSubscription()
                .thenAwait(Duration.ofSeconds(12))
                .expectComplete()
                .verify(TIMEOUT);

        then(handler).should(times(2)).handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    @Test
    void an_attempt_that_answers_before_the_timeout_is_not_retried() {
        // willAnswer: el delay se crea al llamar, ya con el tiempo virtual (si no, esperaría 9 s de verdad)
        given(handler.handle(any())).willAnswer(invocation -> Mono.delay(Duration.ofSeconds(9)).then());

        StepVerifier.withVirtualTime(() -> consumer(3, Duration.ofMillis(500), Duration.ofSeconds(10))
                        .apply(Flux.just(valid(KEY, KEY))))
                .expectSubscription()
                .thenAwait(Duration.ofSeconds(9))
                .expectComplete()
                .verify(TIMEOUT);

        then(handler).should(times(1)).handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    // --- nada corta el Flux, ni un fallo al leer la clave ---

    /** Un mensaje cuyas cabeceras fallan al leerlas (lo que haga falta para que falle {@code keyOf}). */
    private static Message<byte[]> withBrokenHeaders() {
        MessageHeaders broken = new MessageHeaders(Map.of()) {
            @Override
            public Object get(Object key) {
                throw new IllegalStateException("cabecera rota: " + SECRET);
            }
        };
        byte[] payload = OrderDeliveredConsumerTest.json("order-broken").getBytes(StandardCharsets.UTF_8);
        return new Message<>() {
            @Override
            public byte[] getPayload() {
                return payload;
            }

            @Override
            public MessageHeaders getHeaders() {
                return broken;
            }
        };
    }

    @Test
    void an_error_reading_the_key_does_not_stop_the_flux() {
        given(handler.handle(any())).willReturn(Mono.empty());

        consume(consumer(), withBrokenHeaders(), valid("order-next", "order-next"));

        then(handler).should().handle(Mockito.argThat(c -> c.order().id().value().equals("order-next")));
    }

    @Test
    void the_safety_net_logs_the_classes_and_the_stack_trace_but_not_the_error_messages() {
        consume(consumer(), withBrokenHeaders());

        List<ILoggingEvent> errors = logs.at(Level.ERROR);
        assertThat(errors).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains(IllegalStateException.class.getName());
            assertThat(event.getThrowableProxy()).as("lleva la traza").isNotNull();
            assertThat(event.getThrowableProxy().getClassName()).isEqualTo(OrderDeliveredConsumer.LoggedError.class.getName());
            assertThat(event.getThrowableProxy().getMessage()).isEqualTo(IllegalStateException.class.getName());
            assertThat(event.getThrowableProxy().getStackTraceElementProxyArray()).isNotEmpty();
        });
        assertThat(allLogText()).noneMatch(text -> text.contains(SECRET));
    }

    @Test
    void without_messages_keeps_the_classes_of_the_whole_chain_and_drops_every_message() {
        Throwable error = new IllegalStateException("arriba " + SECRET,
                new IllegalArgumentException("abajo " + SECRET));

        Throwable copy = OrderDeliveredConsumer.withoutMessages(error);

        assertThat(copy).hasMessage(IllegalStateException.class.getName());
        assertThat(copy.getStackTrace()).isEqualTo(error.getStackTrace());
        assertThat(copy.getCause()).hasMessage(IllegalArgumentException.class.getName()).hasNoCause();
    }

    @Test
    void without_messages_and_root_cause_end_even_with_a_cycle_of_causes() {
        IllegalStateException first = new IllegalStateException("1");
        IllegalArgumentException second = new IllegalArgumentException("2", first);
        first.initCause(second);

        assertThat(OrderDeliveredConsumer.withoutMessages(first)).isNotNull();
        assertThat(OrderDeliveredConsumer.rootCause(first)).isNotNull();
    }

    // --- logs de la DLQ sin datos ---

    @Test
    void the_dlq_failure_log_has_no_stack_trace_no_error_message_and_no_headers() {
        // StreamBridge falla con una MessagingException que lleva el mensaje de la DLQ entero
        given(streamBridge.send(eq(OrderDeliveredConsumer.DLQ_BINDING), any())).willAnswer(invocation -> {
            Message<?> dlq = invocation.getArgument(1);
            throw new MessagingException(dlq, "fallo al enviar " + SECRET, new IllegalStateException("Kafka " + SECRET));
        });
        // El orderId va en el mensaje de error del dominio ("El pedido ... no tiene líneas")
        String body = OrderDeliveredConsumerTest.json(SECRET).replaceAll("(?s)\\[.*]", "[]");

        consume(consumer(), message(body, "k-1"));

        List<ILoggingEvent> failures = logs.at(Level.ERROR).stream()
                .filter(event -> event.getFormattedMessage().contains("No se ha podido enviar")).toList();
        assertThat(failures).singleElement().satisfies(event -> {
            assertThat(event.getThrowableProxy()).as("sin traza").isNull();
            assertThat(event.getFormattedMessage())
                    .contains("k-1", MessagingException.class.getName(), IllegalStateException.class.getName())
                    .doesNotContain(OrderDeliveredConsumer.HEADER_MESSAGE, OrderDeliveredConsumer.HEADER_REASON);
        });
        assertThat(allLogText()).noneMatch(text -> text.contains(SECRET));
    }

    @Test
    void the_log_of_a_message_going_to_the_dlq_has_the_key_and_reason_but_not_the_body_or_error_message() {
        given(streamBridge.send(eq(OrderDeliveredConsumer.DLQ_BINDING), any())).willReturn(true);
        String body = OrderDeliveredConsumerTest.json(SECRET).replaceAll("(?s)\\[.*]", "[]");

        consume(consumer(), message(body, "k-2"));

        assertThat(logs.at(Level.ERROR)).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("k-2", "INVALID_MESSAGE", IllegalArgumentException.class.getName());
            assertThat(event.getThrowableProxy()).isNull();
        });
        assertThat(allLogText()).noneMatch(text -> text.contains(SECRET) || text.contains("customer-010"));
    }

    // --- log.warn de §8: sin clave o con otra clave ---

    @Test
    void warns_when_the_message_has_no_key() {
        given(handler.handle(any())).willReturn(Mono.empty());

        consume(consumer(), valid(KEY, null));

        assertThat(logs.at(Level.WARN)).singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains(KEY, "sin clave"));
    }

    @Test
    void warns_when_the_key_is_not_the_order_id() {
        given(handler.handle(any())).willReturn(Mono.empty());

        consume(consumer(), valid(KEY, "otra-clave"));

        assertThat(logs.at(Level.WARN)).singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains(KEY, "otra-clave", "otra clave"));
    }

    @Test
    void does_not_warn_when_the_key_is_the_order_id() {
        given(handler.handle(any())).willReturn(Mono.empty());

        consume(consumer(), valid(KEY, KEY));

        assertThat(logs.at(Level.WARN)).isEmpty();
    }

    @Test
    void the_key_in_the_warning_is_cleaned_of_control_characters() {
        given(handler.handle(any())).willReturn(Mono.empty());

        consume(consumer(), valid(KEY, "mala\nINFO falsa"));

        assertThat(logs.at(Level.WARN)).singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains("mala_INFO falsa").doesNotContain("\n"));
    }

    // --- forLog ---

    @Test
    void for_log_replaces_control_characters_c1_and_line_separators() {
        assertThat(OrderDeliveredConsumer.forLog("a\u001Bb")).isEqualTo("a_b");          // ESC
        assertThat(OrderDeliveredConsumer.forLog("a\u0085b")).isEqualTo("a_b");          // NEL (C1)
        assertThat(OrderDeliveredConsumer.forLog("a\u0080b\u009Fc")).isEqualTo("a_b_c"); // bordes de C1
        assertThat(OrderDeliveredConsumer.forLog("a\u2028b\u2029c")).isEqualTo("a_b_c"); // separadores
        assertThat(OrderDeliveredConsumer.forLog("a\r\n\tb\u0000c\u007Fd")).isEqualTo("a___b_c_d");
    }

    @Test
    void for_log_keeps_normal_text_accents_and_emojis() {
        assertThat(OrderDeliveredConsumer.forLog("pedido-ñ-é-😀")).isEqualTo("pedido-ñ-é-😀");
    }

    @Test
    void for_log_without_key() {
        assertThat(OrderDeliveredConsumer.forLog(null)).isEqualTo("(sin clave)");
    }

    @Test
    void for_log_keeps_a_text_of_exactly_100_characters() {
        String text = "x".repeat(100);

        assertThat(OrderDeliveredConsumer.forLog(text)).isEqualTo(text);
    }

    @Test
    void for_log_cuts_at_100_characters() {
        assertThat(OrderDeliveredConsumer.forLog("x".repeat(101))).isEqualTo("x".repeat(100) + "...");
    }

    @Test
    void for_log_does_not_split_an_emoji_right_at_the_cut() {
        // El emoji ocupa los char 99 y 100 (índices 99 y 100): cortar a 100 lo partiría
        String text = "x".repeat(99) + "😀" + "y";

        assertThat(OrderDeliveredConsumer.forLog(text)).isEqualTo("x".repeat(99) + "...");
    }

    @Test
    void for_log_keeps_an_emoji_that_ends_right_at_the_cut() {
        String text = "x".repeat(98) + "😀" + "y";

        assertThat(OrderDeliveredConsumer.forLog(text)).isEqualTo("x".repeat(98) + "😀" + "...");
    }
}
