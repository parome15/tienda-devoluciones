package com.shop.returns.domain.model;

import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import java.time.Instant;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Copia local de un pedido, tal y como la envía el servicio de pedidos.
 *
 * <p>Invariantes que garantiza el constructor: tiene al menos una línea, no repite producto,
 * todas las líneas están en la misma moneda y un pedido {@code DELIVERED} siempre tiene
 * {@code deliveredAt} (y uno sin entregar no lo tiene).
 *
 * @param version versión para el bloqueo optimista; {@code null} si aún no se ha guardado
 */
public record Order(
        OrderId id,
        String customerId,
        List<OrderLine> lines,
        OrderStatus status,
        Instant deliveredAt,
        PaymentMethod paymentMethod,
        Long version) {

    public Order {
        Objects.requireNonNull(id, "El id del pedido es obligatorio");
        Objects.requireNonNull(customerId, "El cliente del pedido es obligatorio");
        Objects.requireNonNull(lines, "Las líneas del pedido son obligatorias");
        Objects.requireNonNull(status, "El estado del pedido es obligatorio");
        Objects.requireNonNull(paymentMethod, "El método de pago es obligatorio");
        if (customerId.isBlank()) {
            throw new IllegalArgumentException("El cliente del pedido no puede estar vacío");
        }
        lines = List.copyOf(lines);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("El pedido " + id + " no tiene líneas");
        }
        Set<ProductId> seen = new HashSet<>();
        for (OrderLine line : lines) {
            if (!seen.add(line.productId())) {
                throw new IllegalArgumentException(
                        "El pedido " + id + " repite el producto " + line.productId());
            }
        }
        Currency currency = lines.getFirst().unitPrice().currency();
        if (lines.stream().anyMatch(line -> !line.unitPrice().currency().equals(currency))) {
            throw new IllegalArgumentException("Las líneas del pedido " + id + " tienen monedas distintas");
        }
        if (status == OrderStatus.DELIVERED && deliveredAt == null) {
            throw new IllegalArgumentException("El pedido " + id + " está entregado pero no tiene fecha de entrega");
        }
        if (status != OrderStatus.DELIVERED && deliveredAt != null) {
            throw new IllegalArgumentException("El pedido " + id + " no está entregado pero tiene fecha de entrega");
        }
    }

    public boolean isDelivered() {
        return status == OrderStatus.DELIVERED;
    }

    /** La moneda del pedido (la de todas sus líneas). */
    public Currency currency() {
        return lines.getFirst().unitPrice().currency();
    }

    /** La línea de un producto, si el pedido lo contiene. */
    public Optional<OrderLine> lineFor(ProductId productId) {
        return lines.stream().filter(line -> line.productId().equals(productId)).findFirst();
    }

    /**
     * Importe a reembolsar por unas líneas de devolución: suma de cantidad × precio unitario,
     * siempre con el precio de este pedido (nunca uno que mande el cliente).
     *
     * @throws ReturnRuleViolationException con {@link ReturnRule#PRODUCT_NOT_IN_ORDER}
     *         si alguna línea no está en el pedido
     */
    public Money refundFor(List<ReturnLine> returnLines) {
        Objects.requireNonNull(returnLines, "Las líneas de la devolución son obligatorias");
        Money total = Money.zero(currency());
        for (ReturnLine returnLine : returnLines) {
            OrderLine orderLine = lineFor(returnLine.productId())
                    .orElseThrow(() -> new ReturnRuleViolationException(
                            ReturnRule.PRODUCT_NOT_IN_ORDER,
                            "El producto " + returnLine.productId() + " no está en el pedido " + id));
            total = total.add(orderLine.unitPrice().multiply(returnLine.quantity()));
        }
        return total;
    }

    /** Copia del pedido con otra versión (para actualizar uno que ya está guardado). */
    public Order withVersion(Long newVersion) {
        return new Order(id, customerId, lines, status, deliveredAt, paymentMethod, newVersion);
    }
}
