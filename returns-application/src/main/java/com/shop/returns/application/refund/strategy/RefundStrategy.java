package com.shop.returns.application.refund.strategy;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnRequest;
import reactor.core.publisher.Mono;

/**
 * Patrón Strategy: cómo se devuelve el dinero con un método de pago concreto. Hay una
 * implementación por cada {@link PaymentMethod}, y {@link RefundStrategyFactory} elige la buena.
 */
public interface RefundStrategy {

    /** El método de pago del que se encarga esta estrategia. */
    PaymentMethod method();

    /** Devuelve el dinero de la devolución y crea su justificante. */
    Mono<RefundReceipt> refund(ReturnRequest returnRequest, Order order);
}
