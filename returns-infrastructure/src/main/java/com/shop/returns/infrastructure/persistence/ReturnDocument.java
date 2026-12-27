package com.shop.returns.infrastructure.persistence;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Una devolución en la colección {@code returns}.
 *
 * <p>{@code orderId} lleva índice porque la regla R6 busca todas las devoluciones de un pedido.
 * El índice lo crea Spring Data al arrancar ({@code spring.data.mongodb.auto-index-creation: true}).
 * {@code refund} es el subdocumento con el justificante del reembolso; solo está si la devolución
 * está {@code REFUNDED}.
 */
@Document(collection = "returns")
public record ReturnDocument(
        @Id String id,
        @Indexed String orderId,
        List<ReturnLineDocument> lines,
        String status,
        MoneyDocument refundAmount,
        String rejectionReason,
        RefundReceiptDocument refund,
        Instant requestedAt,
        @Version Long version) {
}
