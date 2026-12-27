package com.shop.returns.application.refund.step;

import com.shop.returns.application.refund.RefundContext;
import com.shop.returns.application.refund.strategy.RefundStrategyFactory;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Paso 2 (F4): devuelve el dinero por el método de pago del pedido. Pide a la
 * {@link RefundStrategyFactory} la estrategia de ese método, la ejecuta y guarda el justificante
 * en el contexto.
 */
@Component
@RequiredArgsConstructor
public class ExecuteRefundStep implements RefundStep {

    private final RefundStrategyFactory strategyFactory;

    @Override
    public Mono<RefundContext> apply(RefundContext context) {
        return Mono.defer(() -> strategyFactory.strategyFor(context.order().paymentMethod())
                        .refund(context.returnRequest(), context.order()))
                .map(context::withReceipt);
    }
}
