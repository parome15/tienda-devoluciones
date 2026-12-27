package com.shop.returns.application.refund.strategy;

import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.PaymentProviderPort;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Reembolso a tarjeta: lo hace el proveedor de pagos externo. La clave de idempotencia es el id
 * de la devolución (F5), así que repetir la llamada no paga dos veces.
 */
@Component
@RequiredArgsConstructor
public class CardRefundStrategy implements RefundStrategy {

    private final PaymentProviderPort paymentProvider;
    private final Clock clock;

    @Override
    public PaymentMethod method() {
        return PaymentMethod.CARD;
    }

    @Override
    public Mono<RefundReceipt> refund(ReturnRequest returnRequest, Order order) {
        return Mono.defer(() -> paymentProvider.refund(returnRequest.id(), order.id(), returnRequest.refundAmount()))
                .map(reference -> receipt(returnRequest.id(), reference));
    }

    /**
     * La referencia viene de fuera: si {@link RefundReceipt} no la acepta (vacía o demasiado
     * larga), la respuesta del proveedor no es válida y se trata como proveedor no disponible
     * (503), con el error original como causa. La devolución sigue en {@code APPROVED}.
     */
    private RefundReceipt receipt(ReturnId returnId, String reference) {
        try {
            return new RefundReceipt(PaymentMethod.CARD, reference, clock.instant());
        } catch (IllegalArgumentException invalidReference) {
            throw new PaymentProviderUnavailableException(returnId, invalidReference);
        }
    }
}
