package com.shop.returns.api.async;

import com.shop.returns.application.order.RecordDeliveredOrderCommand;
import com.shop.returns.application.order.RecordDeliveredOrderCommandHandler;
import com.shop.returns.domain.model.Order;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Function;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.support.KafkaNull;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;
import reactor.core.Exceptions;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.retry.Retry;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumidor del topic {@code orders.delivered}: cada pedido entregado que anuncia el servicio de
 * pedidos se guarda (o se actualiza) con {@link RecordDeliveredOrderCommandHandler}.
 *
 * <p>Es una <b>función reactiva</b> de Spring Cloud Stream ({@code Flux} de mensajes de entrada,
 * {@code Mono<Void>} de salida, sin binding de salida). El binding es {@code orderDelivered-in-0}.
 * Spring Cloud Stream llama a {@link #apply} <b>una sola vez</b> al arrancar, con un {@code Flux}
 * que no termina nunca, y se suscribe al {@code Mono} que devolvemos.
 *
 * <p><b>Lo más delicado:</b> si un error llegara al {@code Flux} principal, Reactor lo daría por
 * terminado y el consumidor dejaría de leer para siempre (sin que la aplicación se caiga). Por
 * eso cada mensaje se procesa en su propia cadena ({@link #process}) que <b>nunca</b> termina en
 * error: todo acaba en la DLQ o, como mucho, en un {@code log.error}.
 *
 * <p><b>Reintentos y DLQ, a mano.</b> Con funciones reactivas el binder no puede reintentar ni
 * mandar a su DLQ: para él, el mensaje está entregado en cuanto entra en el {@code Flux}. Así que:
 * <ul>
 *   <li><b>Mensaje inválido</b> (un payload que no es {@code byte[]}, como un tombstone; JSON que
 *       no se puede leer, o un dato que el mapper o el dominio rechazan con
 *       {@link IllegalArgumentException}/{@link NullPointerException}): no se reintenta, va a la
 *       DLQ con motivo {@code INVALID_MESSAGE}.</li>
 *   <li><b>Cualquier otro error</b> se trata como temporal (MongoDB caído un momento, conflicto
 *       de versión...): se reintenta con {@code Retry.backoff} y, si se agotan los intentos, va a
 *       la DLQ con motivo {@code RETRIES_EXHAUSTED}.</li>
 * </ul>
 * A la DLQ ({@code orders.delivered.dlq}) va el <b>cuerpo original</b> (los mismos bytes), la
 * misma clave y tres cabeceras: {@code x-dlq-reason}, {@code x-dlq-exception} y
 * {@code x-dlq-message}. Si el propio envío a la DLQ falla, se registra y se sigue: ese mensaje
 * se pierde, pero el consumidor no se para por uno.
 *
 * <p><b>Límite conocido:</b> el offset se confirma cuando el mensaje entra en el {@code Flux}, no
 * cuando termina de procesarse. Si la aplicación se cae justo entre medias, ese mensaje no se
 * vuelve a leer (<i>at-most-once</i> en ese caso).
 */
@Slf4j
@Component(OrderDeliveredConsumer.FUNCTION_NAME)
public class OrderDeliveredConsumer implements Function<Flux<Message<byte[]>>, Mono<Void>> {

    /** Nombre del bean y de la función ({@code spring.cloud.function.definition}). */
    public static final String FUNCTION_NAME = "orderDelivered";
    /** Binding de salida de la DLQ; su destino es el topic {@code orders.delivered.dlq}. */
    public static final String DLQ_BINDING = "orderDeliveredDlq";

    public static final String HEADER_REASON = "x-dlq-reason";
    public static final String HEADER_EXCEPTION = "x-dlq-exception";
    public static final String HEADER_MESSAGE = "x-dlq-message";
    /** Largo máximo del mensaje de error que viaja en {@code x-dlq-message}. */
    public static final int MAX_DLQ_MESSAGE_LENGTH = 500;
    /** Largo máximo de la clave en los logs (la clave la pone otro servicio: no nos fiamos). */
    private static final int MAX_LOGGED_KEY_LENGTH = 100;
    /** Caracteres de control que no pueden llegar a un log (ver {@link #forLog}). */
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("[\\p{Cntrl}\\u0080-\\u009F\\u2028\\u2029]");
    /** Profundidad máxima al recorrer la cadena de causas de un error. */
    private static final int MAX_CAUSE_DEPTH = 20;

    /** Por qué un mensaje acaba en la DLQ (valor de la cabecera {@code x-dlq-reason}). */
    public enum DlqReason {
        INVALID_MESSAGE,
        RETRIES_EXHAUSTED
    }

    private final RecordDeliveredOrderCommandHandler recordDeliveredOrder;
    private final OrderDeliveredMapper mapper;
    private final StreamBridge streamBridge;
    private final JsonMapper jsonMapper;
    private final Duration attemptTimeout;
    private final Retry retry;

    /**
     * @param jsonMapper el {@code JsonMapper} de Spring (Jackson 3), con su configuración normal
     */
    public OrderDeliveredConsumer(
            RecordDeliveredOrderCommandHandler recordDeliveredOrder,
            OrderDeliveredMapper mapper,
            StreamBridge streamBridge,
            JsonMapper jsonMapper,
            OrderConsumerProperties properties) {
        this.recordDeliveredOrder = recordDeliveredOrder;
        this.mapper = mapper;
        this.streamBridge = streamBridge;
        this.jsonMapper = jsonMapper;
        this.attemptTimeout = properties.attemptTimeout();
        // Espera inicial y crece al doble en cada reintento; solo para errores temporales
        this.retry = Retry.backoff(properties.maxRetries(), properties.initialBackoff())
                .filter(OrderDeliveredConsumer::isTemporary);
    }

    /**
     * Los mensajes se procesan <b>uno detrás de otro</b> ({@code concatMap}) para respetar el
     * orden de cada partición. El {@code prefetch} de 1 hace que el binder solo adelante un
     * mensaje mientras se procesa otro: menos mensajes con el offset ya confirmado y sin procesar
     * si la aplicación se cae.
     */
    @Override
    public Mono<Void> apply(Flux<Message<byte[]>> messages) {
        return messages.concatMap(this::process, 1).then();
    }

    /**
     * La cadena de un mensaje. Nunca termina en error: va entera dentro de {@code Mono.defer}, así
     * ni siquiera lo que se hace antes de montarla (leer la clave) puede lanzar al Flux principal.
     *
     * <p>Recibe un {@code Message<?>} y no un {@code Message<byte[]>}: el tipo genérico no existe en
     * ejecución y el binder puede entregar otra cosa. Un <i>tombstone</i> (valor {@code null} en
     * Kafka) llega con {@code KafkaNull} como payload; tratarlo como {@code byte[]} daría un
     * {@code ClassCastException} y el mensaje no llegaría nunca a la DLQ.
     */
    Mono<Void> process(Message<?> message) {
        return Mono.defer(() -> processMessage(message))
                // Red de seguridad: nada que pase aquí puede llegar al Flux principal. Se registra
                // la traza, pero sin los mensajes de los errores (pueden llevar datos del mensaje).
                .onErrorResume(error -> {
                    log.error("Error inesperado con un mensaje de orders.delivered: {}",
                            error.getClass().getName(), withoutMessages(error));
                    return Mono.empty();
                });
    }

    private Mono<Void> processMessage(Message<?> message) {
        String key = keyOf(message);
        return Mono.fromCallable(() -> toOrder(message.getPayload()))
                .doOnNext(order -> warnIfKeyDoesNotMatch(key, order))
                // Cada intento tiene un tiempo máximo: si se pasa (TimeoutException), es un error
                // temporal más y se reintenta
                .flatMap(order -> recordDeliveredOrder.handle(new RecordDeliveredOrderCommand(order))
                        .timeout(attemptTimeout))
                // Mono.fromCallable vuelve a ejecutarse en cada reintento: se relee y se vuelve a guardar
                .retryWhen(retry)
                .onErrorResume(error -> sendToDlq(message, key, error));
    }

    /**
     * Bytes → JSON → pedido. Cualquier fallo de estos pasos hace el mensaje inválido, también un
     * payload que no sea {@code byte[]} (un tombstone, o lo que sea que entregue el binder).
     */
    private Order toOrder(Object payload) {
        if (!(payload instanceof byte[] bytes)) {
            throw new InvalidMessageException(new IllegalArgumentException(
                    "El mensaje no trae un cuerpo en bytes, sino " + payloadDescription(payload)));
        }
        try {
            // readValue devuelve null si el JSON es "null": el mapper lo rechaza con NullPointerException
            return mapper.toOrder(jsonMapper.readValue(bytes, OrderDeliveredMessage.class));
        } catch (JacksonException | IllegalArgumentException | NullPointerException invalid) {
            throw new InvalidMessageException(invalid);
        }
    }

    private static String payloadDescription(Object payload) {
        return payload instanceof KafkaNull ? "un tombstone (valor null)" : payload.getClass().getName();
    }

    private static boolean isTemporary(Throwable error) {
        return !(error instanceof InvalidMessageException);
    }

    private Mono<Void> sendToDlq(Message<?> original, String key, Throwable error) {
        DlqReason reason;
        Throwable cause;
        if (error instanceof InvalidMessageException invalid) {
            reason = DlqReason.INVALID_MESSAGE;
            cause = invalid.getCause();
        } else {
            // Retry.backoff envuelve el último error en un RetryExhaustedException
            reason = DlqReason.RETRIES_EXHAUSTED;
            cause = Exceptions.isRetryExhausted(error) && error.getCause() != null ? error.getCause() : error;
        }
        // Sin el cuerpo ni el mensaje del error: pueden llevar trozos del JSON (datos del cliente)
        log.error("El mensaje de orders.delivered con clave {} va a la DLQ: motivo {}, error {}",
                forLog(key), reason, cause.getClass().getName());
        // StreamBridge bloquea por dentro (espera la confirmación de Kafka): fuera del hilo del
        // consumidor. El mensaje de la DLQ se construye dentro, así cualquier fallo al hacerlo
        // acaba en el log de "no se ha podido enviar" de abajo, con la clave.
        return Mono.fromCallable(() -> streamBridge.send(DLQ_BINDING, toDlqMessage(original, reason, cause)))
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(sent -> {
                    if (!sent) {
                        log.error("No se ha podido enviar a la DLQ el mensaje de orders.delivered con clave {}: se pierde",
                                forLog(key));
                    }
                })
                .onErrorResume(sendError -> {
                    // Sin la traza: una MessagingException lleva el failedMessage con sus cabeceras,
                    // y entre ellas x-dlq-message (el mensaje del error, que puede llevar datos)
                    log.error("No se ha podido enviar a la DLQ el mensaje de orders.delivered con clave {}: se pierde"
                                    + " (error {}, causa raíz {})",
                            forLog(key), sendError.getClass().getName(), rootCause(sendError).getClass().getName());
                    return Mono.empty();
                })
                .then();
    }

    /**
     * El mensaje para la DLQ con el <b>mismo payload</b> que llegó, sea del tipo que sea. Es
     * genérico a propósito: con {@code T} no hay ningún cast, así un payload que no sea
     * {@code byte[]} no rompe aquí. Un tombstone sale como tombstone: StreamBridge deja pasar un
     * payload {@code KafkaNull} sin convertirlo y el productor del binder lo envía con valor null.
     */
    static <T> Message<T> toDlqMessage(Message<T> original, DlqReason reason, Throwable cause) {
        MessageBuilder<T> builder = MessageBuilder.withPayload(original.getPayload())
                .setHeader(HEADER_REASON, reason.name())
                .setHeader(HEADER_EXCEPTION, cause.getClass().getName())
                .setHeader(HEADER_MESSAGE, truncate(cause.getMessage()));
        byte[] key = rawKeyOf(original);
        if (key != null) {
            builder.setHeader(KafkaHeaders.KEY, key);
        }
        return builder.build();
    }

    /** La clave tal y como llegó, en bytes (el productor del binder serializa la clave con ByteArraySerializer). */
    private static byte[] rawKeyOf(Message<?> message) {
        Object key = message.getHeaders().get(KafkaHeaders.RECEIVED_KEY);
        return switch (key) {
            case byte[] bytes -> bytes;
            case String text -> text.getBytes(StandardCharsets.UTF_8);
            case null, default -> null;
        };
    }

    private static String keyOf(Message<?> message) {
        byte[] key = rawKeyOf(message);
        return key == null ? null : new String(key, StandardCharsets.UTF_8);
    }

    private static void warnIfKeyDoesNotMatch(String key, Order order) {
        String orderId = order.id().value();
        if (key == null) {
            log.warn("El mensaje de orders.delivered del pedido {} llega sin clave: se procesa igual", forLog(orderId));
        } else if (!key.equals(orderId)) {
            log.warn("El mensaje de orders.delivered del pedido {} llega con otra clave ({}): manda el orderId del cuerpo",
                    forLog(orderId), forLog(key));
        }
    }

    /** Recorta a {@link #MAX_DLQ_MESSAGE_LENGTH} caracteres sin partir un carácter de dos {@code char}. */
    static String truncate(String text) {
        if (text == null) {
            return "";
        }
        if (text.length() <= MAX_DLQ_MESSAGE_LENGTH) {
            return text;
        }
        int end = MAX_DLQ_MESSAGE_LENGTH;
        if (Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    /**
     * Un texto que viene de fuera (la clave o el orderId), listo para un log: recortado a
     * {@link #MAX_LOGGED_KEY_LENGTH} caracteres (sin partir un carácter de dos {@code char}) y con
     * los caracteres de control cambiados por {@code _}: los de siempre ({@code \p{Cntrl}}, que
     * incluye el retorno de carro, el salto de línea y el tabulador), los C1 (de U+0080 a U+009F,
     * entre ellos U+0085) y los separadores de línea y de párrafo (U+2028 y U+2029).
     * Así un texto de fuera no puede inventarse líneas de log.
     */
    static String forLog(String text) {
        if (text == null) {
            return "(sin clave)";
        }
        String shortText = text;
        if (text.length() > MAX_LOGGED_KEY_LENGTH) {
            int end = MAX_LOGGED_KEY_LENGTH;
            if (Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            shortText = text.substring(0, end) + "...";
        }
        return CONTROL_CHARACTERS.matcher(shortText).replaceAll("_");
    }

    /** La causa más profunda de un error (con un tope, por si alguna cadena de causas tiene un ciclo). */
    static Throwable rootCause(Throwable error) {
        Throwable root = error;
        for (int depth = 0; root.getCause() != null && root.getCause() != root && depth < MAX_CAUSE_DEPTH; depth++) {
            root = root.getCause();
        }
        return root;
    }

    /**
     * Una copia del error para el log: las mismas clases y la misma traza, pero <b>sin los
     * mensajes</b> (ni el suyo ni el de sus causas), que pueden llevar datos del mensaje de Kafka.
     */
    static Throwable withoutMessages(Throwable error) {
        return withoutMessages(error, 0);
    }

    private static Throwable withoutMessages(Throwable error, int depth) {
        Throwable cause = error.getCause();
        Throwable copiedCause = cause == null || cause == error || depth >= MAX_CAUSE_DEPTH
                ? null
                : withoutMessages(cause, depth + 1);
        LoggedError copy = new LoggedError(error.getClass().getName(), copiedCause);
        copy.setStackTrace(error.getStackTrace());
        return copy;
    }

    /** Error que solo lleva el nombre de la clase original como mensaje (ver {@link #withoutMessages}). */
    static final class LoggedError extends RuntimeException {

        LoggedError(String originalClassName, Throwable cause) {
            super(originalClassName, cause, false, true);
        }
    }

    /** Un mensaje que no se puede convertir en pedido: no tiene sentido reintentarlo. */
    static final class InvalidMessageException extends RuntimeException {

        InvalidMessageException(Throwable cause) {
            super("Mensaje de orders.delivered inválido", cause);
        }
    }
}
