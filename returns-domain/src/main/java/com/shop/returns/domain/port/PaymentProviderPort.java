package com.shop.returns.domain.port;

import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import reactor.core.publisher.Mono;

/** Port de salida: el proveedor externo que devuelve el dinero a la tarjeta del cliente. */
public interface PaymentProviderPort {

    /**
     * Pide el reembolso de un pedido.
     *
     * @param idempotencyKey el id de la devolución: si se repite la llamada con la misma clave,
     *                       el proveedor devuelve el mismo resultado y no paga dos veces (F5)
     * @return la referencia del reembolso que da el proveedor; si el proveedor no responde bien
     *         (tras los reintentos) o el circuito está abierto, el {@code Mono} falla con
     *         {@link PaymentProviderUnavailableException}
     */
    Mono<String> refund(ReturnId idempotencyKey, OrderId orderId, Money amount);
}
