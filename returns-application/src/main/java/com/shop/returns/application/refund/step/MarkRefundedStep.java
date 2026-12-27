package com.shop.returns.application.refund.step;

import com.shop.returns.application.refund.RefundContext;
import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Paso 3 (F3): pide al dominio la transición {@code APPROVED → REFUNDED} con el justificante y la
 * guarda con la versión leída. Si otra petición la ha cambiado entre medias, el repositorio falla
 * con {@link ConcurrentReturnUpdateException}.
 */
@Component
@RequiredArgsConstructor
public class MarkRefundedStep implements RefundStep {

    private final ReturnRepositoryPort returnRepository;

    @Override
    public Mono<RefundContext> apply(RefundContext context) {
        return Mono.fromCallable(() -> context.returnRequest().refund(context.receipt()))
                .flatMap(returnRepository::save)
                .map(context::withReturnRequest);
    }
}
