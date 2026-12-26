package com.shop.returns.application.query;

import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.port.ReturnQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Consulta "ver una devolución" (lado de lectura, CQRS). Solo depende de
 * {@link ReturnQueryPort}, que no tiene {@code save}: no puede cambiar nada.
 * Si la devolución no existe, {@link ReturnNotFoundException}.
 */
@Service
@RequiredArgsConstructor
public class GetReturnQueryHandler {

    private final ReturnQueryPort returnQuery;

    public Mono<ReturnView> handle(GetReturnQuery query) {
        return returnQuery.findById(query.returnId())
                .switchIfEmpty(Mono.error(() -> new ReturnNotFoundException(query.returnId())))
                .map(ReturnView::from);
    }
}
