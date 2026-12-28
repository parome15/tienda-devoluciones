package com.shop.returns.api.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import com.shop.returns.api.async.OrderDeliveredConsumer.DlqReason;
import com.shop.returns.application.order.RecordDeliveredOrderCommand;
import com.shop.returns.application.order.RecordDeliveredOrderCommandHandler;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.port.OrderRepositoryPort;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.support.KafkaNull;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spec etapa 4 §4 y §7: el consumidor reactivo de {@code orders.delivered}. Los reintentos usan
 * una espera inicial de 1 ms para que los tests sean rápidos (la lógica es la misma).
 */
@ExtendWith(MockitoExtension.class)
class OrderDeliveredConsumerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String KEY = "order-2001";

    @Mock
    RecordDeliveredOrderCommandHandler handler;
    @Mock
    StreamBridge streamBridge;
    @Captor
    ArgumentCaptor<Message<byte[]>> dlqCaptor;
    @Captor
    ArgumentCaptor<RecordDeliveredOrderCommand> commandCaptor;

    OrderDeliveredMapper mapper;
    OrderDeliveredConsumer consumer;

    @BeforeEach
    void setUp() {
        mapper = Mockito.spy(new OrderDeliveredMapper());
        consumer = newConsumer(handler);
    }

    private OrderDeliveredConsumer newConsumer(RecordDeliveredOrderCommandHandler theHandler) {
        return new OrderDeliveredConsumer(theHandler, mapper, streamBridge, JsonMapper.builder().build(),
                new OrderConsumerProperties(3, Duration.ofMillis(1), Duration.ofSeconds(5)));
    }

    // --- datos ---

    static String json(String orderId) {
        return """
                {
                  "orderId": "%s",
                  "customerId": "customer-010",
                  "lines": [
                    { "productId": "sku-shoes-42", "name": "Zapatillas de running", "category": "FOOTWEAR",
                      "quantity": 1, "unitPrice": { "amount": "59.90", "currency": "EUR" } }
                  ],
                  "paymentMethod": "CARD",
                  "deliveredAt": "2026-12-27T10:15:30Z"
                }
                """.formatted(orderId);
    }

    private static Message<byte[]> message(String body, String key) {
        MessageBuilder<byte[]> builder = MessageBuilder.withPayload(body.getBytes(StandardCharsets.UTF_8));
        if (key != null) {
            builder.setHeader(KafkaHeaders.RECEIVED_KEY, key.getBytes(StandardCharsets.UTF_8));
        }
        return builder.build();
    }

    private static Message<byte[]> valid(String orderId) {
        return message(json(orderId), orderId);
    }

    private void givenHandlerSucceeds() {
        given(handler.handle(any())).willReturn(Mono.empty());
    }

    private void givenDlqAccepts() {
        given(streamBridge.send(eq(OrderDeliveredConsumer.DLQ_BINDING), any())).willReturn(true);
    }

    @SafeVarargs
    private void consume(Message<byte[]>... messages) {
        StepVerifier.create(consumer.apply(Flux.just(messages))).expectComplete().verify(TIMEOUT);
    }

    private Message<byte[]> theOnlyDlqMessage() {
        then(streamBridge).should(times(1)).send(eq(OrderDeliveredConsumer.DLQ_BINDING), dlqCaptor.capture());
        return dlqCaptor.getValue();
    }

    private static String header(Message<?> message, String name) {
        return (String) message.getHeaders().get(name);
    }

    // --- mensaje válido ---

    @Test
    void a_valid_message_is_recorded_as_a_delivered_order() {
        givenHandlerSucceeds();

        consume(valid(KEY));

        then(handler).should().handle(commandCaptor.capture());
        Order order = commandCaptor.getValue().order();
        assertThat(order.id()).isEqualTo(new OrderId(KEY));
        assertThat(order.isDelivered()).isTrue();
        assertThat(order.version()).isNull();
        then(streamBridge).shouldHaveNoInteractions();
    }

    @Test
    void a_message_without_key_is_processed_anyway() {
        givenHandlerSucceeds();

        consume(message(json(KEY), null));

        then(handler).should().handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    @Test
    void a_message_with_another_key_is_processed_with_the_order_id_of_the_body() {
        givenHandlerSucceeds();

        consume(message(json(KEY), "otra-clave"));

        then(handler).should().handle(commandCaptor.capture());
        assertThat(commandCaptor.getValue().order().id()).isEqualTo(new OrderId(KEY));
    }

    @Test
    void a_string_key_also_travels_to_the_dlq_as_bytes() {
        givenDlqAccepts();
        Message<byte[]> withStringKey = MessageBuilder.withPayload("{".getBytes(StandardCharsets.UTF_8))
                .setHeader(KafkaHeaders.RECEIVED_KEY, KEY).build();

        consume(withStringKey);

        assertThat((byte[]) theOnlyDlqMessage().getHeaders().get(KafkaHeaders.KEY))
                .isEqualTo(KEY.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void delivered_at_with_microseconds_reaches_the_handler_truncated_to_milliseconds() {
        givenHandlerSucceeds();

        consume(message(json(KEY).replace("10:15:30Z", "10:15:30.123456Z"), KEY));

        then(handler).should().handle(commandCaptor.capture());
        assertThat(commandCaptor.getValue().order().deliveredAt()).isEqualTo(Instant.parse("2026-12-27T10:15:30.123Z"));
    }

    @Test
    void unknown_fields_are_ignored() {
        givenHandlerSucceeds();
        String body = json(KEY)
                .replace("\"customerId\"", "\"newField\": {\"x\": [1, 2]}, \"customerId\"")
                .replace("\"quantity\"", "\"color\": \"rojo\", \"quantity\"")
                .replace("\"currency\"", "\"fx\": 1.1, \"currency\"");

        consume(message(body, KEY));

        then(handler).should().handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    // --- mensajes inválidos: a la DLQ enseguida, sin reintentos ---

    @Test
    void corrupt_json_goes_to_the_dlq_with_the_original_body_key_and_headers() {
        givenDlqAccepts();
        Message<byte[]> corrupt = message("{ \"orderId\": \"order-2001\", ", KEY);

        consume(corrupt);

        Message<byte[]> dlq = theOnlyDlqMessage();
        assertThat(dlq.getPayload()).isEqualTo(corrupt.getPayload());
        assertThat((byte[]) dlq.getHeaders().get(KafkaHeaders.KEY)).isEqualTo(KEY.getBytes(StandardCharsets.UTF_8));
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_EXCEPTION)).satisfies(className ->
                assertThat(JacksonException.class.isAssignableFrom(Class.forName(className))).isTrue());
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).isNotBlank();
        then(handler).shouldHaveNoInteractions();
    }

    @Test
    void an_order_without_lines_goes_to_the_dlq_without_retries() {
        givenDlqAccepts();
        Message<byte[]> noLines = message(json(KEY).replaceAll("(?s)\\[.*]", "[]"), KEY);

        consume(noLines);

        // El mapper solo se llama una vez: no se ha reintentado
        then(mapper).should(times(1)).toOrder(any());
        Message<byte[]> dlq = theOnlyDlqMessage();
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_EXCEPTION)).isEqualTo(IllegalArgumentException.class.getName());
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).contains("no tiene líneas");
        assertThat(dlq.getPayload()).isEqualTo(noLines.getPayload());
        then(handler).shouldHaveNoInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"quantity\": 0",
            "\"quantity\": -1",
            "\"quantity\": 2147483648",
            "\"quantity\": 99999999999999999999",
            "\"quantity\": null",
            "\"quantity\": \"uno\""})
    void an_impossible_quantity_is_invalid(String quantity) {
        givenDlqAccepts();

        consume(message(json(KEY).replace("\"quantity\": 1", quantity), KEY));

        assertThat(header(theOnlyDlqMessage(), OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        then(handler).shouldHaveNoInteractions();
    }

    /**
     * Límite conocido de §8 (Jackson no estricto): una cantidad decimal se trunca sin avisar.
     * {@code 1.5} se guarda como {@code 1} y {@code 2.9} como {@code 2}.
     */
    @ParameterizedTest
    @CsvSource({"1.5, 1", "2.9, 2", "1.0, 1"})
    void known_limit_a_decimal_quantity_is_truncated_without_warning(String quantity, int stored) {
        givenHandlerSucceeds();

        consume(message(json(KEY).replace("\"quantity\": 1", "\"quantity\": " + quantity), KEY));

        then(handler).should().handle(commandCaptor.capture());
        assertThat(commandCaptor.getValue().order().lines().getFirst().quantity()).isEqualTo(stored);
        then(streamBridge).shouldHaveNoInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-59.90", "59.901", "", "abc"})
    void an_impossible_amount_is_invalid(String amount) {
        givenDlqAccepts();

        consume(message(json(KEY).replace("\"59.90\"", "\"" + amount + "\""), KEY));

        assertThat(header(theOnlyDlqMessage(), OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        then(handler).shouldHaveNoInteractions();
    }

    /** Sin límites extra (§2): estos importes llegan al handler (no se prueba "1E999999999", límite conocido). */
    @ParameterizedTest
    @ValueSource(strings = {"\"1e400\"", "\"123456789012345678901234567890\"", "1e400", "59.90"})
    void a_huge_amount_or_one_sent_as_a_json_number_reaches_the_handler(String amount) {
        givenHandlerSucceeds();

        consume(message(json(KEY).replace("\"59.90\"", amount), KEY));

        then(handler).should().handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "null",
            "",
            "   ",
            "[]",
            "\"texto\"",
            "42",
            "{}",
            "no es json"})
    void a_body_that_is_not_an_order_is_invalid(String body) {
        givenDlqAccepts();

        consume(message(body, KEY));

        Message<byte[]> dlq = theOnlyDlqMessage();
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        assertThat(dlq.getPayload()).isEqualTo(body.getBytes(StandardCharsets.UTF_8));
        then(handler).shouldHaveNoInteractions();
    }

    @Test
    void json_with_garbage_after_the_object_is_invalid_with_the_default_jackson_3_configuration() {
        givenDlqAccepts();

        consume(message(json(KEY) + " {\"orderId\": \"otro\"}", KEY));

        assertThat(header(theOnlyDlqMessage(), OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        then(handler).shouldHaveNoInteractions();
    }

    @Test
    void an_unreadable_delivered_at_is_invalid() {
        givenDlqAccepts();

        consume(message(json(KEY).replace("2026-12-27T10:15:30Z", "ayer"), KEY));

        assertThat(header(theOnlyDlqMessage(), OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
    }

    @Test
    void a_missing_mandatory_field_is_invalid_with_its_original_exception() {
        givenDlqAccepts();

        consume(message(json(KEY).replace("\"paymentMethod\": \"CARD\",", ""), KEY));

        Message<byte[]> dlq = theOnlyDlqMessage();
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_EXCEPTION)).isEqualTo(NullPointerException.class.getName());
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).contains("método de pago");
    }

    @Test
    void an_invalid_message_without_key_goes_to_the_dlq_without_key() {
        givenDlqAccepts();

        consume(message("{", null));

        assertThat(theOnlyDlqMessage().getHeaders()).doesNotContainKey(KafkaHeaders.KEY);
    }

    // --- errores temporales: se reintentan ---

    @Test
    void a_temporary_error_that_goes_away_is_retried_and_the_order_is_recorded() {
        given(handler.handle(any())).willReturn(
                Mono.error(new IllegalStateException("Mongo caído")), Mono.empty());

        consume(valid(KEY));

        then(handler).should(times(2)).handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    @Test
    void a_version_conflict_is_retried() {
        given(handler.handle(any())).willReturn(
                Mono.error(new OptimisticLockingFailureException("conflicto")), Mono.empty());

        consume(valid(KEY));

        then(handler).should(times(2)).handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    @Test
    void a_duplicate_key_from_a_concurrent_creation_is_retried_and_ends_well() {
        given(handler.handle(any())).willReturn(
                Mono.error(new DuplicateKeyException("E11000 duplicate key")), Mono.empty());

        consume(valid(KEY));

        then(handler).should(times(2)).handle(any());
        then(streamBridge).shouldHaveNoInteractions();
    }

    @Test
    void a_concurrent_creation_with_the_real_handler_rereads_and_does_not_save_again() {
        // Repositorio en memoria: el primer save encuentra que "otro" ya ha creado el pedido
        InMemoryRacingRepository repository = new InMemoryRacingRepository();
        consumer = newConsumer(new RecordDeliveredOrderCommandHandler(repository));

        consume(valid(KEY));

        assertThat(repository.saves).hasValue(1);
        assertThat(repository.orders).containsKey(new OrderId(KEY));
        then(streamBridge).shouldHaveNoInteractions();
    }

    @Test
    void the_message_is_parsed_again_on_each_retry() {
        given(handler.handle(any())).willReturn(Mono.error(new IllegalStateException("1")),
                Mono.error(new IllegalStateException("2")), Mono.empty());

        consume(valid(KEY));

        then(mapper).should(times(3)).toOrder(any());
        then(handler).should(times(3)).handle(any());
    }

    @Test
    void a_temporary_error_that_never_goes_away_uses_three_attempts_and_goes_to_the_dlq() {
        givenDlqAccepts();
        given(handler.handle(any())).willAnswer(invocation -> Mono.error(new IllegalStateException("Mongo caído")));
        Message<byte[]> original = valid(KEY);

        consume(original);

        then(handler).should(times(3)).handle(any());
        Message<byte[]> dlq = theOnlyDlqMessage();
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("RETRIES_EXHAUSTED");
        // La clase del error original, no la de Reactor (RetryExhaustedException)
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_EXCEPTION)).isEqualTo(IllegalStateException.class.getName());
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).isEqualTo("Mongo caído");
        assertThat(dlq.getPayload()).isEqualTo(original.getPayload());
        assertThat((byte[]) dlq.getHeaders().get(KafkaHeaders.KEY)).isEqualTo(KEY.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void the_number_of_attempts_comes_from_the_properties() {
        consumer = new OrderDeliveredConsumer(handler, mapper, streamBridge, JsonMapper.builder().build(),
                new OrderConsumerProperties(1, Duration.ofMillis(1), Duration.ofSeconds(5)));
        givenDlqAccepts();
        given(handler.handle(any())).willAnswer(invocation -> Mono.error(new IllegalStateException("Mongo caído")));

        consume(valid(KEY));

        then(handler).should(times(1)).handle(any());
        assertThat(header(theOnlyDlqMessage(), OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("RETRIES_EXHAUSTED");
    }

    @Test
    void a_handler_that_throws_instead_of_returning_an_error_is_also_temporary() {
        givenDlqAccepts();
        willThrow(new IllegalStateException("explota")).given(handler).handle(any());

        consume(valid(KEY), valid("order-2002"));

        // Una IllegalStateException del handler NO es "mensaje inválido": se reintenta
        then(handler).should(times(6)).handle(any());
        then(streamBridge).should(times(2)).send(eq(OrderDeliveredConsumer.DLQ_BINDING), dlqCaptor.capture());
        assertThat(dlqCaptor.getAllValues()).extracting(m -> header(m, OrderDeliveredConsumer.HEADER_REASON))
                .containsOnly("RETRIES_EXHAUSTED");
    }

    // --- el Flux principal nunca se corta ---

    @Test
    void errors_in_some_messages_do_not_stop_the_following_ones() {
        givenDlqAccepts();
        given(handler.handle(any())).willAnswer(invocation -> {
            RecordDeliveredOrderCommand command = invocation.getArgument(0);
            return command.order().id().value().startsWith("broken")
                    ? Mono.error(new IllegalStateException("Mongo caído"))
                    : Mono.empty();
        });

        consume(message("{", "a"), valid("broken-1"), message("null", "b"), valid("order-1"),
                message("[]", "c"), valid("broken-2"), valid("order-2"));

        then(handler).should(times(1)).handle(Mockito.argThat(c -> c.order().id().value().equals("order-1")));
        then(handler).should(times(1)).handle(Mockito.argThat(c -> c.order().id().value().equals("order-2")));
        then(streamBridge).should(times(5)).send(eq(OrderDeliveredConsumer.DLQ_BINDING), dlqCaptor.capture());
    }

    @Test
    void the_consumer_keeps_listening_after_errors_on_a_source_that_has_not_finished() {
        givenDlqAccepts();
        given(handler.handle(any())).willReturn(Mono.empty());
        Sinks.Many<Message<byte[]>> source = Sinks.many().unicast().onBackpressureBuffer();

        StepVerifier.create(consumer.apply(source.asFlux()))
                .then(() -> source.tryEmitNext(message("{", "a")))
                .then(() -> source.tryEmitNext(message("null", "b")))
                .then(() -> source.tryEmitNext(valid("order-after-errors")))
                // Aún no ha terminado: el Mono de la función no se ha completado ni ha fallado
                .expectNoEvent(Duration.ofMillis(200))
                .then(() -> assertThat(source.currentSubscriberCount()).isEqualTo(1))
                .then(source::tryEmitComplete)
                .expectComplete()
                .verify(TIMEOUT);

        then(handler).should().handle(Mockito.argThat(c -> c.order().id().value().equals("order-after-errors")));
        then(streamBridge).should(times(2)).send(eq(OrderDeliveredConsumer.DLQ_BINDING), any());
    }

    @Test
    void messages_are_processed_one_after_another_in_order() {
        List<String> processed = new java.util.concurrent.CopyOnWriteArrayList<>();
        given(handler.handle(any())).willAnswer(invocation -> {
            String id = ((RecordDeliveredOrderCommand) invocation.getArgument(0)).order().id().value();
            // El primero tarda más: si se procesaran en paralelo, acabaría el último
            return Mono.delay(Duration.ofMillis(id.equals("order-1") ? 100 : 1))
                    .doOnNext(ignored -> processed.add(id)).then();
        });

        consume(valid("order-1"), valid("order-2"), valid("order-3"));

        assertThat(processed).containsExactly("order-1", "order-2", "order-3");
    }

    // --- si falla el envío a la DLQ, se sigue ---

    @Test
    void if_the_dlq_send_throws_the_consumer_goes_on_with_the_next_message() {
        given(streamBridge.send(anyString(), any())).willThrow(new IllegalStateException("Kafka caído"));
        givenHandlerSucceeds();

        consume(message("{", "a"), valid("order-next"));

        then(handler).should().handle(Mockito.argThat(c -> c.order().id().value().equals("order-next")));
    }

    @Test
    void if_the_dlq_does_not_accept_the_message_the_consumer_goes_on() {
        given(streamBridge.send(anyString(), any())).willReturn(false);
        givenHandlerSucceeds();

        consume(message("{", "a"), valid("order-next"));

        then(handler).should().handle(Mockito.argThat(c -> c.order().id().value().equals("order-next")));
    }

    // --- tombstone (valor null en Kafka): el binder lo entrega con KafkaNull como payload ---

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void a_tombstone_does_not_stop_the_consumer() {
        givenHandlerSucceeds();
        Message tombstone = MessageBuilder.withPayload(KafkaNull.INSTANCE)
                .setHeader(KafkaHeaders.RECEIVED_KEY, "order-tomb".getBytes(StandardCharsets.UTF_8)).build();

        consume((Message<byte[]>) tombstone, valid("order-after-tombstone"));

        then(handler).should().handle(Mockito.argThat(c -> c.order().id().value().equals("order-after-tombstone")));
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void a_tombstone_goes_to_the_dlq_as_invalid_without_retries_with_the_same_key_and_payload() {
        givenDlqAccepts();
        Message tombstone = MessageBuilder.withPayload(KafkaNull.INSTANCE)
                .setHeader(KafkaHeaders.RECEIVED_KEY, utf8(KEY)).build();

        consume((Message<byte[]>) tombstone);

        Message<?> dlq = theOnlyDlqMessage();
        assertThat((Object) dlq.getPayload()).isSameAs(KafkaNull.INSTANCE);
        assertThat((byte[]) dlq.getHeaders().get(KafkaHeaders.KEY)).isEqualTo(utf8(KEY));
        // INVALID_MESSAGE y no RETRIES_EXHAUSTED: no ha pasado por los reintentos
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_EXCEPTION)).isEqualTo(IllegalArgumentException.class.getName());
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).contains("tombstone");
        then(mapper).shouldHaveNoInteractions();
        then(handler).shouldHaveNoInteractions();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void a_string_payload_goes_to_the_dlq_as_invalid_without_retries_with_the_same_key_and_payload() {
        givenDlqAccepts();
        String body = json(KEY);
        Message text = MessageBuilder.withPayload(body).setHeader(KafkaHeaders.RECEIVED_KEY, utf8(KEY)).build();

        consume((Message<byte[]>) text);

        Message<?> dlq = theOnlyDlqMessage();
        assertThat((Object) dlq.getPayload()).isEqualTo(body);
        assertThat((byte[]) dlq.getHeaders().get(KafkaHeaders.KEY)).isEqualTo(utf8(KEY));
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_EXCEPTION)).isEqualTo(IllegalArgumentException.class.getName());
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).contains(String.class.getName());
        then(mapper).shouldHaveNoInteractions();
        then(handler).shouldHaveNoInteractions();
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void after_a_tombstone_the_next_valid_message_is_processed() {
        givenDlqAccepts();
        givenHandlerSucceeds();
        Message tombstone = MessageBuilder.withPayload(KafkaNull.INSTANCE)
                .setHeader(KafkaHeaders.RECEIVED_KEY, utf8("order-tomb")).build();

        consume((Message<byte[]>) tombstone, valid("order-after"));

        then(handler).should().handle(Mockito.argThat(c -> c.order().id().value().equals("order-after")));
        assertThat(header(theOnlyDlqMessage(), OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("INVALID_MESSAGE");
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    // --- el mensaje de la DLQ ---

    @Test
    void the_dlq_message_is_truncated_to_500_characters() {
        Message<byte[]> dlq = OrderDeliveredConsumer.toDlqMessage(valid(KEY), DlqReason.INVALID_MESSAGE,
                new IllegalArgumentException("x".repeat(10_000)));

        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).hasSize(500);
    }

    @Test
    void a_dlq_message_of_exactly_500_characters_is_kept() {
        assertThat(OrderDeliveredConsumer.truncate("x".repeat(500))).hasSize(500);
        assertThat(OrderDeliveredConsumer.truncate("x".repeat(501))).hasSize(500);
    }

    @Test
    void truncating_does_not_split_a_two_char_character() {
        String text = "x".repeat(499) + "😀" + "y";

        assertThat(OrderDeliveredConsumer.truncate(text)).isEqualTo("x".repeat(499));
    }

    @Test
    void an_error_without_message_leaves_an_empty_dlq_message() {
        Message<byte[]> dlq = OrderDeliveredConsumer.toDlqMessage(valid(KEY), DlqReason.RETRIES_EXHAUSTED,
                new IllegalStateException());

        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_MESSAGE)).isEmpty();
        assertThat(header(dlq, OrderDeliveredConsumer.HEADER_REASON)).isEqualTo("RETRIES_EXHAUSTED");
    }

    @Test
    void the_dlq_does_not_copy_the_other_kafka_headers_of_the_original() {
        Message<byte[]> original = MessageBuilder.withPayload(json(KEY).getBytes(StandardCharsets.UTF_8))
                .setHeader(KafkaHeaders.RECEIVED_KEY, KEY.getBytes(StandardCharsets.UTF_8))
                .setHeader(KafkaHeaders.RECEIVED_TOPIC, "orders.delivered")
                .build();

        Message<byte[]> dlq = OrderDeliveredConsumer.toDlqMessage(original, DlqReason.INVALID_MESSAGE,
                new IllegalArgumentException("x"));

        // Si copiara RECEIVED_TOPIC/partición, el productor podría enviarlo a otro sitio
        assertThat(dlq.getHeaders()).doesNotContainKey(KafkaHeaders.RECEIVED_TOPIC);
    }

    /**
     * Repositorio en memoria que simula una creación concurrente: el primer {@code save} con
     * versión {@code null} encuentra que otro ya ha guardado el mismo pedido y falla con
     * {@link DuplicateKeyException}, como haría MongoDB.
     */
    static final class InMemoryRacingRepository implements OrderRepositoryPort {

        final ConcurrentHashMap<OrderId, Order> orders = new ConcurrentHashMap<>();
        final AtomicInteger saves = new AtomicInteger();

        @Override
        public Mono<Order> findById(OrderId id) {
            return Mono.justOrEmpty(orders.get(id));
        }

        @Override
        public Mono<Order> save(Order order) {
            return Mono.defer(() -> {
                saves.incrementAndGet();
                if (order.version() == null) {
                    // "Otro" lo ha creado justo antes con los mismos datos
                    orders.putIfAbsent(order.id(), order.withVersion(0L));
                    return Mono.error(new DuplicateKeyException("E11000 duplicate key " + order.id()));
                }
                orders.put(order.id(), order.withVersion(order.version() + 1));
                return Mono.just(order);
            });
        }
    }
}
