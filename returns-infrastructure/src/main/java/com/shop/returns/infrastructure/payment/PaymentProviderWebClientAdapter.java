package com.shop.returns.infrastructure.payment;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.port.PaymentProviderPort;
import java.util.Objects;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * Capa de dentro del cliente de pagos: la llamada HTTP, sin más.
 * {@code POST {base-url}/simulator/payments/refunds} con la cabecera {@code Idempotency-Key}
 * (el id de la devolución, F5) y el cuerpo {@code {"orderId", "amount", "currency"}}; espera
 * {@code 200 {"refundId": "..."}}.
 *
 * <p>No reintenta ni traduce errores: un 4xx/5xx sale como {@code WebClientResponseException} y
 * un fallo de conexión como {@code WebClientRequestException}. De eso se encarga
 * {@link PaymentProviderResilienceDecorator}. No es un bean: lo monta {@link PaymentProviderConfiguration}.
 */
public class PaymentProviderWebClientAdapter implements PaymentProviderPort {

    static final String REFUNDS_PATH = "/simulator/payments/refunds";
    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final WebClient webClient;

    public PaymentProviderWebClientAdapter(WebClient webClient) {
        this.webClient = Objects.requireNonNull(webClient, "El WebClient es obligatorio");
    }

    @Override
    public Mono<String> refund(ReturnId idempotencyKey, OrderId orderId, Money amount) {
        return webClient.post()
                .uri(REFUNDS_PATH)
                .header(IDEMPOTENCY_KEY_HEADER, idempotencyKey.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(new RefundRequestBody(
                        orderId.value(), amount.amount().toPlainString(), amount.currency().getCurrencyCode()))
                .retrieve()
                .bodyToMono(RefundResponseBody.class)
                .flatMap(body -> Mono.justOrEmpty(body.refundId()))
                .switchIfEmpty(Mono.error(() -> new InvalidPaymentProviderResponseException(
                        "El proveedor de pagos ha respondido sin refundId")));
    }

    /** Cuerpo de la petición. El importe va como texto ("59.90") para no perder precisión. */
    public record RefundRequestBody(String orderId, String amount, String currency) {
    }

    /** Cuerpo de la respuesta. */
    public record RefundResponseBody(String refundId) {
    }
}
