package com.shop.returns.infrastructure.messaging;

import com.shop.returns.domain.event.ReturnEvent;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.stream.function.StreamBridge;
import org.springframework.context.event.EventListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/**
 * Patrón Observer hacia Kafka: escucha los eventos de dominio que publica la aplicación y los
 * envía, con Spring Cloud Stream ({@link StreamBridge}), al topic {@code returns.events} en
 * <b>Avro</b> (etapa 5).
 *
 * <p><b>Avro y schema registry.</b> El evento se convierte en un {@link ReturnEventRecord} con
 * {@link ReturnEventAvroMapper}. El binding {@code returnEvents} usa <i>codificación nativa</i>
 * ({@code use-native-encoding: true} en {@code application.yml}): el binder no convierte nada y el
 * {@code KafkaAvroSerializer} de Confluent escribe los bytes (byte mágico, id del esquema y datos)
 * y, la primera vez, registra el esquema en el registro.
 *
 * <p><b>Clave del mensaje: el id de la devolución.</b> Kafka manda los mensajes con la misma
 * clave a la misma partición, así que todos los eventos de una devolución se leen en orden.
 * La clave va en bytes (UTF-8) porque el binder de Kafka serializa la clave con
 * {@code ByteArraySerializer} si no se le dice otra cosa.
 *
 * <p><b>Si el envío falla</b> (Kafka caído, o el registro caído y el serializador sin el id del
 * esquema en caché), la operación ya está guardada en MongoDB: se registra con {@code log.error}
 * (tipo de evento e id de la devolución) y <b>no se propaga</b>, así el cliente recibe su
 * respuesta igualmente. El evento se pierde: es el límite conocido del diseño, que resolvería un
 * Transactional Outbox.
 *
 * <p>Se llama dentro de {@code ReturnEventPublisher}, en {@code Schedulers.boundedElastic()}:
 * aunque el envío bloquee (el productor espera la confirmación, y el cliente del registro su
 * respuesta, los dos con tiempos máximos acotados), no bloquea el hilo de Netty.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReturnEventKafkaListener {

    /** Nombre del binding de Spring Cloud Stream; su destino es el topic {@code returns.events}. */
    public static final String BINDING = "returnEvents";

    private final StreamBridge streamBridge;

    @EventListener
    public void on(ReturnEvent event) {
        ReturnEventRecord message = ReturnEventAvroMapper.toRecord(event);
        try {
            boolean sent = streamBridge.send(BINDING, toKafkaMessage(message));
            if (!sent) {
                log.error("No se ha podido enviar a Kafka el evento {} de la devolución {}",
                        message.getEventType(), message.getReturnId());
            }
        } catch (RuntimeException sendError) {
            log.error("No se ha podido enviar a Kafka el evento {} de la devolución {}",
                    message.getEventType(), message.getReturnId(), sendError);
        }
    }

    static Message<ReturnEventRecord> toKafkaMessage(ReturnEventRecord message) {
        return MessageBuilder.withPayload(message)
                .setHeader(KafkaHeaders.KEY, message.getReturnId().getBytes(StandardCharsets.UTF_8))
                .build();
    }
}
