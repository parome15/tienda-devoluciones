package com.shop.returns.application.refund.strategy;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnRequest;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Reembolso a tarjeta regalo: en este proyecto solo se registra y se crea el justificante
 * {@code GIFT_CARD-<returnId>}. No llama al proveedor de pagos.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class GiftCardRefundStrategy implements RefundStrategy {

    private final Clock clock;

    @Override
    public PaymentMethod method() {
        return PaymentMethod.GIFT_CARD;
    }

    @Override
    public Mono<RefundReceipt> refund(ReturnRequest returnRequest, Order order) {
        return Mono.fromCallable(() -> {
            log.info("Reembolso de la devolución {} a la tarjeta regalo", returnRequest.id());
            return new RefundReceipt(PaymentMethod.GIFT_CARD, "GIFT_CARD-" + returnRequest.id(), clock.instant());
        });
    }
}
