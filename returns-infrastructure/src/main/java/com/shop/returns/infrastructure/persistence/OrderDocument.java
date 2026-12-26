package com.shop.returns.infrastructure.persistence;

import java.time.Instant;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Un pedido en la colección {@code orders}. Es un modelo de persistencia, no de dominio:
 * los enums se guardan como texto y los ids como {@code String}.
 *
 * @param version la gestiona Spring Data ({@code @Version}): bloqueo optimista
 */
@Document(collection = "orders")
public record OrderDocument(
        @Id String id,
        String customerId,
        List<OrderLineDocument> lines,
        String status,
        Instant deliveredAt,
        String paymentMethod,
        @Version Long version) {
}
