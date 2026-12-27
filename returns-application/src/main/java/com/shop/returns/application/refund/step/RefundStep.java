package com.shop.returns.application.refund.step;

import com.shop.returns.application.refund.RefundContext;
import reactor.core.publisher.Mono;

/**
 * Un paso del pipeline de reembolso. Recibe el contexto y devuelve uno nuevo; si falla, el
 * {@code Mono} termina con error y los pasos siguientes no se ejecutan.
 */
public interface RefundStep {

    Mono<RefundContext> apply(RefundContext context);
}
