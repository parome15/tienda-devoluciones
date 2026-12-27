package com.shop.returns.domain.model;

import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Una solicitud de devolución. Es inmutable: cada cambio de estado ({@link #approve()},
 * {@link #reject(String)}, {@link #refund(RefundReceipt)}) devuelve un {@code ReturnRequest}
 * nuevo y deja el original igual.
 *
 * @param rejectionReason motivo del rechazo; obligatorio si está {@code REJECTED} y {@code null} en otro estado
 * @param refund          justificante del reembolso; obligatorio si está {@code REFUNDED} y {@code null} en otro estado
 * @param version         versión para el bloqueo optimista; {@code null} si aún no se ha guardado
 */
public record ReturnRequest(
        ReturnId id,
        OrderId orderId,
        List<ReturnLine> lines,
        ReturnStatus status,
        Money refundAmount,
        String rejectionReason,
        RefundReceipt refund,
        Instant requestedAt,
        Long version) {

    /** Longitud máxima del motivo de rechazo (A4). */
    public static final int MAX_REJECTION_REASON_LENGTH = 500;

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
        rejectionReason = checkRejectionReason(status, rejectionReason);
        checkRefund(status, refund);
    }

    /**
     * Invariante del justificante del reembolso (como la del motivo de rechazo): obligatorio si
     * el estado es {@code REFUNDED} y {@code null} en cualquier otro estado.
     */
    private static void checkRefund(ReturnStatus status, RefundReceipt refund) {
        if (status == ReturnStatus.REFUNDED && refund == null) {
            throw new IllegalArgumentException("Una devolución reembolsada necesita el justificante del reembolso");
        }
        if (status != ReturnStatus.REFUNDED && refund != null) {
            throw new IllegalArgumentException(
                    "Solo una devolución reembolsada puede tener justificante de reembolso (estado " + status + ")");
        }
    }

    /**
     * Invariante del motivo de rechazo: obligatorio si el estado es {@code REJECTED} (sin
     * espacios al principio ni al final, no en blanco y de como mucho 500 caracteres) y
     * {@code null} en cualquier otro estado. "Espacio" y "en blanco" siguen la definición de
     * {@link #isBlankRejectionReason(String)}.
     */
    private static String checkRejectionReason(ReturnStatus status, String rejectionReason) {
        if (status != ReturnStatus.REJECTED) {
            if (rejectionReason != null) {
                throw new IllegalArgumentException(
                        "Solo una devolución rechazada puede tener motivo de rechazo (estado " + status + ")");
            }
            return null;
        }
        if (isBlankRejectionReason(rejectionReason)) {
            throw new IllegalArgumentException("Una devolución rechazada necesita un motivo que no esté en blanco");
        }
        String stripped = stripRejectionReason(rejectionReason);
        if (stripped.length() > MAX_REJECTION_REASON_LENGTH) {
            throw new IllegalArgumentException(
                    "El motivo de rechazo no puede tener más de %d caracteres".formatted(MAX_REJECTION_REASON_LENGTH));
        }
        return stripped;
    }

    /**
     * La única definición de "en blanco" del motivo de rechazo (spec §2.1). Un motivo está en
     * blanco si es {@code null} o si todos sus caracteres son espacios según
     * {@link #isRejectionReasonSpace(int)}. La API la reutiliza para responder 400 antes de
     * llegar al dominio.
     */
    public static boolean isBlankRejectionReason(String reason) {
        return reason == null || reason.codePoints().allMatch(ReturnRequest::isRejectionReasonSpace);
    }

    /**
     * Un carácter (code point) cuenta como espacio si {@link Character#isWhitespace(int)} o
     * {@link Character#isSpaceChar(int)} lo dicen (así entran U+00A0, U+202F y U+2007, que
     * {@link String#isBlank()} no ve), o si es un espacio de ancho cero: U+200B o U+FEFF.
     */
    private static boolean isRejectionReasonSpace(int codePoint) {
        return Character.isWhitespace(codePoint)
                || Character.isSpaceChar(codePoint)
                || codePoint == '\u200B'
                || codePoint == '\uFEFF';
    }

    /**
     * Quita los espacios del principio y del final con la misma definición que
     * {@link #isBlankRejectionReason(String)}; los de dentro se conservan. Recorre por code
     * points para no partir un par sustituto.
     */
    private static String stripRejectionReason(String reason) {
        int start = 0;
        int end = reason.length();
        while (start < end) {
            int codePoint = reason.codePointAt(start);
            if (!isRejectionReasonSpace(codePoint)) {
                break;
            }
            start += Character.charCount(codePoint);
        }
        while (end > start) {
            int codePoint = reason.codePointBefore(end);
            if (!isRejectionReasonSpace(codePoint)) {
                break;
            }
            end -= Character.charCount(codePoint);
        }
        return reason.substring(start, end);
    }

    /**
     * Crea una devolución nueva en {@code REQUESTED}, con el importe calculado a partir de
     * los precios del pedido. Las reglas de negocio (R1–R6) ya se han comprobado antes.
     */
    public static ReturnRequest request(ReturnId id, Order order, List<ReturnLine> lines, Instant requestedAt) {
        Objects.requireNonNull(order, "El pedido es obligatorio");
        Money refundAmount = order.refundFor(lines);
        return new ReturnRequest(id, order.id(), lines, ReturnStatus.REQUESTED, refundAmount, null, null, requestedAt, null);
    }

    /**
     * Aprueba la devolución: {@code REQUESTED → APPROVED}. Devuelve una copia nueva que
     * conserva la {@code version} leída, para que al guardarla funcione el bloqueo optimista.
     *
     * @throws InvalidReturnTransitionException si no está en {@code REQUESTED}
     */
    public ReturnRequest approve() {
        requireStatus(ReturnStatus.REQUESTED, ReturnStatus.APPROVED);
        return new ReturnRequest(
                id, orderId, lines, ReturnStatus.APPROVED, refundAmount, null, null, requestedAt, version);
    }

    /**
     * Rechaza la devolución con un motivo: {@code REQUESTED → REJECTED}. El motivo se guarda
     * sin espacios al principio ni al final (con la definición de espacio de
     * {@link #isBlankRejectionReason(String)}).
     *
     * @throws InvalidReturnTransitionException si no está en {@code REQUESTED}
     * @throws IllegalArgumentException         si el motivo falta, está en blanco o tiene más de 500 caracteres
     */
    public ReturnRequest reject(String reason) {
        requireStatus(ReturnStatus.REQUESTED, ReturnStatus.REJECTED);
        return new ReturnRequest(
                id, orderId, lines, ReturnStatus.REJECTED, refundAmount, reason, null, requestedAt, version);
    }

    /**
     * Marca la devolución como reembolsada, con su justificante: {@code APPROVED → REFUNDED}.
     * Conserva el id, las líneas, el importe, la fecha de solicitud y la {@code version} leída.
     * {@code REFUNDED} es un estado final: reembolsar dos veces no está permitido.
     *
     * @throws InvalidReturnTransitionException si no está en {@code APPROVED}
     * @throws NullPointerException             si falta el justificante
     */
    public ReturnRequest refund(RefundReceipt receipt) {
        requireStatus(ReturnStatus.APPROVED, ReturnStatus.REFUNDED);
        Objects.requireNonNull(receipt, "El justificante del reembolso es obligatorio");
        return new ReturnRequest(
                id, orderId, lines, ReturnStatus.REFUNDED, refundAmount, null, receipt, requestedAt, version);
    }

    /** Cada transición solo se puede hacer desde un estado de origen concreto. */
    private void requireStatus(ReturnStatus from, ReturnStatus target) {
        if (status != from) {
            throw new InvalidReturnTransitionException(id, status, target);
        }
    }

    /** Unidades de un producto en esta devolución (0 si no lo incluye). */
    public int quantityOf(ProductId productId) {
        return lines.stream()
                .filter(line -> line.productId().equals(productId))
                .mapToInt(ReturnLine::quantity)
                .sum();
    }
}
