package com.shop.returns.simulator;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Simulador del proveedor de pagos, para probar en local sin un proveedor de verdad. Solo existe
 * si {@code payments.simulator.enabled=true} (activado en el perfil {@code local}); en local la
 * aplicación se llama a sí misma por HTTP.
 *
 * <ul>
 *   <li>{@code POST /simulator/payments/refunds} con {@code Idempotency-Key}: una clave nueva
 *       "paga" y responde {@code 200 {"refundId": "rf_<uuid>"}}; una clave repetida responde el
 *       <b>mismo</b> {@code refundId} y no paga otra vez; sin clave, 400.</li>
 *   <li>{@code PUT /simulator/payments/failure-mode} con {@code {"mode": "ERROR"}}: cambia el
 *       modo de fallo sin reiniciar (para ver abrirse el circuito).</li>
 * </ul>
 *
 * <p><b>Es el único bean con estado del proyecto</b> (la memoria de claves y el modo de fallo), y
 * es a propósito: imita a un servicio externo. El estado es seguro entre hilos
 * ({@link ConcurrentHashMap} y {@link AtomicReference}) y la memoria se limita a
 * {@value #MAX_KEYS} claves para que no crezca sin fin; con más, responde 503.
 */
@Slf4j
@RestController
@RequestMapping("/simulator/payments")
@ConditionalOnProperty(prefix = "payments.simulator", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(PaymentSimulatorProperties.class)
public class PaymentSimulatorController {

    static final int MAX_KEYS = 10_000;
    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    /** Clave de idempotencia → {@code refundId} que se respondió la primera vez. */
    private final Map<String, String> refundsByKey = new ConcurrentHashMap<>();
    private final AtomicReference<FailureMode> failureMode;
    private final PaymentSimulatorProperties properties;

    public PaymentSimulatorController(PaymentSimulatorProperties properties) {
        this.properties = Objects.requireNonNull(properties, "Las propiedades del simulador son obligatorias");
        this.failureMode = new AtomicReference<>(properties.failureMode());
        log.warn("Simulador del proveedor de pagos activo (modo {}): no usar en producción", properties.failureMode());
    }

    @PostMapping("/refunds")
    public Mono<ResponseEntity<RefundResponse>> refund(
            @RequestHeader(name = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            @RequestBody RefundRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Mono.just(ResponseEntity.badRequest().build());
        }
        return switch (failureMode.get()) {
            case NONE -> Mono.fromCallable(() -> pay(idempotencyKey));
            case ERROR -> Mono.just(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build());
            // Mono.delay no bloquea ningún hilo (nunca Thread.sleep). Si el cliente corta por
            // timeout, la petición se cancela y no se llega a pagar.
            case SLOW -> Mono.delay(properties.slowDelay()).then(Mono.fromCallable(() -> pay(idempotencyKey)));
        };
    }

    /**
     * {@code computeIfAbsent} es atómico por clave: si llegan dos llamadas a la vez con la misma
     * clave, solo una ejecuta la función ("paga") y las dos reciben el mismo {@code refundId}.
     * Si la memoria está llena, la función devuelve {@code null}, no se guarda nada y se responde 503.
     */
    private ResponseEntity<RefundResponse> pay(String idempotencyKey) {
        AtomicBoolean paid = new AtomicBoolean(false);
        String refundId = refundsByKey.computeIfAbsent(idempotencyKey, key -> {
            if (refundsByKey.size() >= MAX_KEYS) {
                return null;
            }
            paid.set(true);
            return "rf_" + UUID.randomUUID();
        });
        if (refundId == null) {
            log.warn("Simulador de pagos lleno ({} claves): no acepta reembolsos nuevos", MAX_KEYS);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (paid.get()) {
            log.info("Reembolso pagado para la clave {}", idempotencyKey);
        } else {
            log.info("Reembolso repetido para la clave {}: no se paga otra vez", idempotencyKey);
        }
        return ResponseEntity.ok(new RefundResponse(refundId));
    }

    @PutMapping("/failure-mode")
    public Mono<ResponseEntity<FailureModeBody>> changeFailureMode(@RequestBody FailureModeBody body) {
        if (body.mode() == null) {
            return Mono.just(ResponseEntity.badRequest().build());
        }
        return Mono.fromCallable(() -> {
            FailureMode previous = failureMode.getAndSet(body.mode());
            log.warn("Simulador de pagos: modo de fallo {} -> {}", previous, body.mode());
            return ResponseEntity.ok(new FailureModeBody(body.mode()));
        });
    }

    /** Cuerpo del reembolso. El simulador no comprueba el importe (queda fuera del alcance). */
    public record RefundRequest(String orderId, String amount, String currency) {
    }

    public record RefundResponse(String refundId) {
    }

    public record FailureModeBody(FailureMode mode) {
    }
}
