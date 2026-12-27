package com.shop.returns.application.refund.step;

import com.shop.returns.application.refund.RefundContext;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Paso 1 (F2): solo se reembolsa una devolución en {@code APPROVED}. Va <b>antes</b> de tocar el
 * dinero: si la devolución no está aprobada, no se llama al proveedor de pagos.
 */
@Component
public class CheckApprovedStep implements RefundStep {

    @Override
    public Mono<RefundContext> apply(RefundContext context) {
        ReturnRequest returnRequest = context.returnRequest();
        if (returnRequest.status() != ReturnStatus.APPROVED) {
            return Mono.error(new InvalidReturnTransitionException(
                    returnRequest.id(), returnRequest.status(), ReturnStatus.REFUNDED));
        }
        return Mono.just(context);
    }
}
