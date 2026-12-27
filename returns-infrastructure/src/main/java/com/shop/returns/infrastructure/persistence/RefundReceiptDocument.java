package com.shop.returns.infrastructure.persistence;

import java.time.Instant;

/** Justificante del reembolso embebido en {@link ReturnDocument}; solo existe si está {@code REFUNDED}. */
public record RefundReceiptDocument(String method, String reference, Instant refundedAt) {
}
