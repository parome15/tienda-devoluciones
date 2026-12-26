package com.shop.returns.application.query;

import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.port.ReturnQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Consulta "devoluciones de un pedido" (lado de lectura, CQRS). Solo depende de
 * {@link ReturnQueryPort}. El orden ({@code requestedAt} y después {@code id}) lo da el port.
 *
 * <p>No comprueba que el pedido exista: es una búsqueda filtrada, y una lista vacía es una
 * respuesta válida.
 */
@Service
@RequiredArgsConstructor
public class ListOrderReturnsQueryHandler {

    private final ReturnQueryPort returnQuery;

    public Flux<ReturnView> handle(ListOrderReturnsQuery query) {
        return returnQuery.findByOrderId(query.orderId()).map(ReturnView::from);
    }
}
