package com.shop.returns.application.refund.step;

import com.shop.returns.application.event.ReturnEventPublisher;
import com.shop.returns.application.refund.RefundContext;
import com.shop.returns.domain.event.ReturnRefunded;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Paso 4: publica {@link ReturnRefunded}. Como es el último paso, solo llega aquí si la
 * devolución se ha guardado en {@code REFUNDED}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PublishReturnRefundedStep implements RefundStep {

    private final ReturnEventPublisher eventPublisher;
    private final Clock clock;

    @Override
    public Mono<RefundContext> apply(RefundContext context) {
        return Mono.fromCallable(() -> ReturnRefunded.of(context.returnRequest(), clock.instant()))
                .flatMap(eventPublisher::publish)
                .doOnSuccess(ignored -> log.info("Devolución {} reembolsada por {}",
                        context.returnRequest().id(), context.receipt().method()))
                .thenReturn(context);
    }
}
