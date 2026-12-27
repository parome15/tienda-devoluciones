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
 * Reembolso al monedero: en este proyecto solo se registra y se crea el justificante
 * {@code WALLET-<returnId>}. No llama al proveedor de pagos.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WalletRefundStrategy implements RefundStrategy {

    private final Clock clock;

    @Override
    public PaymentMethod method() {
        return PaymentMethod.WALLET;
    }

    @Override
    public Mono<RefundReceipt> refund(ReturnRequest returnRequest, Order order) {
        return Mono.fromCallable(() -> {
            log.info("Reembolso de la devolución {} al monedero", returnRequest.id());
            return new RefundReceipt(PaymentMethod.WALLET, "WALLET-" + returnRequest.id(), clock.instant());
        });
    }
}
