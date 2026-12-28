package com.shop.returns.infrastructure.messaging;

import com.shop.returns.domain.event.ReturnApproved;
import com.shop.returns.domain.event.ReturnEvent;
import com.shop.returns.domain.event.ReturnRefunded;
import com.shop.returns.domain.event.ReturnRejected;
import com.shop.returns.domain.event.ReturnRequested;
import com.shop.returns.domain.model.Money;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventRecord;
import com.shop.returns.infrastructure.messaging.avro.ReturnEventType;
import org.apache.avro.util.ClassSecurityValidator;

/**
 * Convierte un evento de dominio en el mensaje Avro de {@code returns.events}
 * ({@link ReturnEventRecord}, la clase que genera el {@code avro-maven-plugin} a partir de
 * {@code src/main/avro/return-event.avsc}). Es el contrato con otros servicios, por eso está
 * separado de los eventos de dominio: el dominio no sabe nada de Avro y puede cambiar sin romper
 * a quien lea el topic.
 *
 * <p>Los campos son los mismos que tenía el JSON de las etapas 3 y 4: el importe como texto
 * ({@code "59.90"}) y la fecha en ISO-8601 ({@code "2026-12-27T10:15:30Z"}). Los campos que no
 * aplican a un evento quedan a {@code null} (su valor por defecto en el esquema).
 */
public final class ReturnEventAvroMapper {

    /** Paquete de las clases que genera el {@code avro-maven-plugin}; el único que añadimos. */
    static final String TRUSTED_AVRO_PACKAGE = ReturnEventRecord.class.getPackageName();

    /*
     * Deserialización segura (Avro 1.12): Avro solo carga por nombre (Class.forName) las clases en
     * las que confía. Así evita que un esquema que llega de fuera, con un nombre de clase elegido por
     * un atacante, le haga instanciar cualquier clase del classpath (los "gadgets" de los ataques de
     * deserialización). El KafkaAvroSerializer de Confluent busca la clase del record por el nombre
     * del esquema, así que sin esto lanza SecurityException y ningún evento llega al topic.
     *
     * En vez de desactivar la validación, o de confiar en todo con la propiedad del sistema
     * org.apache.avro.SERIALIZABLE_PACKAGES (que Avro lee una sola vez, en un static, y por eso
     * dependería del orden de arranque), añadimos al validador global SOLO nuestro paquete de clases
     * generadas, conservando lo que ya hubiera (por defecto: tipos básicos de java.lang/java.math y
     * lo que digan las propiedades del sistema).
     *
     * Va en el bloque estático de esta clase porque es la que convierte cada evento antes de
     * enviarlo: la JVM la inicializa antes del primer envío, también en @SpringBootTest y en los
     * tests sin Spring, y lo hace una sola vez (no se encadena el predicado dos veces).
     */
    static {
        ClassSecurityValidator.setGlobal(ClassSecurityValidator.composite(
                ClassSecurityValidator.getGlobal(),
                type -> TRUSTED_AVRO_PACKAGE.equals(type.getPackageName())));
    }

    private ReturnEventAvroMapper() {
    }

    /**
     * Es un {@code switch} con patrones sin {@code default}: si mañana hay un quinto evento, esto
     * no compila hasta que se trate.
     */
    public static ReturnEventRecord toRecord(ReturnEvent event) {
        return switch (event) {
            case ReturnRequested requested -> withAmount(ReturnEventType.ReturnRequested, event,
                    requested.orderId().value(), requested.refundAmount()).build();
            case ReturnApproved approved -> withAmount(ReturnEventType.ReturnApproved, event,
                    approved.orderId().value(), approved.refundAmount()).build();
            case ReturnRejected rejected -> base(ReturnEventType.ReturnRejected, event, rejected.orderId().value())
                    .setRejectionReason(rejected.rejectionReason())
                    .build();
            case ReturnRefunded refunded -> withAmount(ReturnEventType.ReturnRefunded, event,
                    refunded.orderId().value(), refunded.refundAmount())
                    .setPaymentMethod(refunded.paymentMethod().name())
                    .setRefundReference(refunded.refundReference())
                    .build();
        };
    }

    /** Los campos que tienen todos los eventos; los opcionales se quedan en {@code null}. */
    private static ReturnEventRecord.Builder base(ReturnEventType eventType, ReturnEvent event, String orderId) {
        return ReturnEventRecord.newBuilder()
                .setEventType(eventType)
                .setReturnId(event.returnId().toString())
                .setOrderId(orderId)
                .setOccurredAt(event.occurredAt().toString());
    }

    private static ReturnEventRecord.Builder withAmount(
            ReturnEventType eventType, ReturnEvent event, String orderId, Money amount) {
        return base(eventType, event, orderId)
                .setRefundAmount(amount.amount().toPlainString())
                .setCurrency(amount.currency().getCurrencyCode());
    }
}
