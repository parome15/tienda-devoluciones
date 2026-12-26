package com.shop.returns.domain.model;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Una solicitud de devolución. Es inmutable: cada cambio de estado (etapa 2) devolverá
 * un {@code ReturnRequest} nuevo.
 *
 * @param rejectionReason motivo del rechazo; {@code null} mientras no esté rechazada
 * @param version         versión para el bloqueo optimista; {@code null} si aún no se ha guardado
 */
public record ReturnRequest(
        ReturnId id,
        OrderId orderId,
        List<ReturnLine> lines,
        ReturnStatus status,
        Money refundAmount,
        String rejectionReason,
        Instant requestedAt,
        Long version) {

    public ReturnRequest {
        Objects.requireNonNull(id, "El id de la devolución es obligatorio");
        Objects.requireNonNull(orderId, "El pedido de la devolución es obligatorio");
        Objects.requireNonNull(lines, "Las líneas de la devolución son obligatorias");
        Objects.requireNonNull(status, "El estado de la devolución es obligatorio");
        Objects.requireNonNull(refundAmount, "El importe del reembolso es obligatorio");
        Objects.requireNonNull(requestedAt, "La fecha de la solicitud es obligatoria");
        lines = List.copyOf(lines);
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("Una devolución necesita al menos una línea");
        }
        Set<ProductId> seen = new HashSet<>();
        for (ReturnLine line : lines) {
            if (!seen.add(line.productId())) {
                throw new IllegalArgumentException(
                        "La devolución repite el producto " + line.productId());
            }
        }
    }

    /**
     * Crea una devolución nueva en {@code REQUESTED}, con el importe calculado a partir de
     * los precios del pedido. Las reglas de negocio (R1–R6) ya se han comprobado antes.
     */
    public static ReturnRequest request(ReturnId id, Order order, List<ReturnLine> lines, Instant requestedAt) {
        Objects.requireNonNull(order, "El pedido es obligatorio");
        Money refundAmount = order.refundFor(lines);
        return new ReturnRequest(id, order.id(), lines, ReturnStatus.REQUESTED, refundAmount, null, requestedAt, null);
    }

    /** Unidades de un producto en esta devolución (0 si no lo incluye). */
    public int quantityOf(ProductId productId) {
        return lines.stream()
                .filter(line -> line.productId().equals(productId))
                .mapToInt(ReturnLine::quantity)
                .sum();
    }
}
