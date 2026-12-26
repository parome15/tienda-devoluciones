package com.shop.returns.application.request;

import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnLine;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Datos de entrada del caso de uso "solicitar una devolución".
 *
 * <p>Rechaza un producto repetido aunque la API ya lo haga (con un 400): así la capa de
 * aplicación se defiende también cuando el command no llega por HTTP.
 */
public record RequestReturnCommand(OrderId orderId, List<ReturnLine> lines) {

    public RequestReturnCommand {
        Objects.requireNonNull(orderId, "El pedido es obligatorio");
        Objects.requireNonNull(lines, "Las líneas son obligatorias");
        lines = List.copyOf(lines);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("Hay que devolver al menos un producto");
        }
        Set<ProductId> seen = new HashSet<>();
        for (ReturnLine line : lines) {
            if (!seen.add(line.productId())) {
                throw new IllegalArgumentException(
                        "El producto " + line.productId() + " aparece más de una vez en la solicitud");
            }
        }
    }
}
