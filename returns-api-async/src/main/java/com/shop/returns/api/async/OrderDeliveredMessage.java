package com.shop.returns.api.async;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;

/**
 * El mensaje JSON del topic {@code orders.delivered}, tal y como lo manda el servicio de pedidos.
 * Es el contrato de entrada (un DTO), no el modelo de dominio: aquí no se valida nada, eso lo
 * hacen {@link OrderDeliveredMapper} y los constructores del dominio.
 *
 * <p>Detalles del contrato:
 * <ul>
 *   <li>El estado no viaja: todo lo que llega por este topic está entregado.</li>
 *   <li>El importe es <b>texto</b> ({@code "59.90"}) para que no pase por {@code double}.</li>
 *   <li>La cantidad es {@code Integer} y no {@code int}: si falta, llega {@code null} y el
 *       mensaje es inválido (con {@code int} sería un 0 silencioso).</li>
 *   <li>Un campo desconocido se ignora: el otro servicio puede añadir campos sin rompernos.</li>
 * </ul>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderDeliveredMessage(
        String orderId,
        String customerId,
        List<Line> lines,
        String paymentMethod,
        Instant deliveredAt) {

    /** Una línea del pedido. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(String productId, String name, String category, Integer quantity, Price unitPrice) {
    }

    /** Un precio: importe en texto y código ISO 4217 de la moneda ({@code "EUR"}). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Price(String amount, String currency) {
    }
}
