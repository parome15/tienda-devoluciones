package com.shop.returns.application.order;

import com.shop.returns.domain.model.Order;
import java.util.Objects;

/**
 * Datos de entrada del caso de uso "registrar un pedido entregado": la copia del pedido que
 * nos manda el servicio de pedidos (por Kafka, o los de ejemplo del perfil {@code local}).
 *
 * @param order el pedido tal y como llega; su versión no se usa (manda la que haya guardada)
 */
public record RecordDeliveredOrderCommand(Order order) {

    public RecordDeliveredOrderCommand {
        Objects.requireNonNull(order, "El pedido es obligatorio");
    }
}
