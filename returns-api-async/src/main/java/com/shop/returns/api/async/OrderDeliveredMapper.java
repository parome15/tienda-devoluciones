package com.shop.returns.api.async;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * Traduce un {@link OrderDeliveredMessage} a un {@link Order} del dominio, con estado
 * {@code DELIVERED} y versión {@code null}.
 *
 * <p>Si un dato es inválido lanza {@link IllegalArgumentException} o
 * {@link NullPointerException}; casi todas las comprobaciones ya las hacen los constructores de
 * {@link Order}, {@link OrderLine} y {@link Money}. Aquí solo se añade lo que el dominio no puede
 * ver porque llega como texto: el importe, la moneda y el método de pago. Además, la categoría
 * de cada línea se pasa a mayúsculas.
 *
 * <p>No es un mapper de MapStruct: la conversión tiene validaciones a mano y es corta.
 */
@Component
public class OrderDeliveredMapper {

    public Order toOrder(OrderDeliveredMessage message) {
        Objects.requireNonNull(message, "El mensaje es obligatorio");
        Objects.requireNonNull(message.lines(), "Las líneas del pedido son obligatorias");
        List<OrderLine> lines = message.lines().stream().map(OrderDeliveredMapper::toLine).toList();
        return new Order(
                new OrderId(message.orderId()),
                message.customerId(),
                lines,
                OrderStatus.DELIVERED,
                // Recortada a milisegundos: MongoDB guarda las fechas con esa precisión. Si llegara
                // con microsegundos, el pedido leído de MongoDB nunca sería igual al que llega y un
                // mensaje repetido se trataría como un cambio (O3) en vez de como repetido (O2).
                Objects.requireNonNull(message.deliveredAt(), "La fecha de entrega es obligatoria")
                        .truncatedTo(ChronoUnit.MILLIS),
                PaymentMethod.valueOf(Objects.requireNonNull(message.paymentMethod(), "El método de pago es obligatorio")),
                null);
    }

    private static OrderLine toLine(OrderDeliveredMessage.Line line) {
        Objects.requireNonNull(line, "Una línea del pedido no puede ser nula");
        Objects.requireNonNull(line.quantity(), "La cantidad de la línea es obligatoria");
        return new OrderLine(
                new ProductId(line.productId()),
                line.name(),
                // En mayúsculas: la regla R4 compara las categorías excluidas (HYGIENE, DIGITAL)
                // distinguiendo mayúsculas, y "hygiene" no debe saltársela. Locale.ROOT para que no
                // dependa del idioma del servidor (en turco, "i" no pasa a "I").
                Objects.requireNonNull(line.category(), "La categoría del producto es obligatoria")
                        .toUpperCase(Locale.ROOT),
                line.quantity(),
                toMoney(line.unitPrice()));
    }

    private static Money toMoney(OrderDeliveredMessage.Price price) {
        Objects.requireNonNull(price, "El precio unitario es obligatorio");
        Objects.requireNonNull(price.amount(), "El importe es obligatorio");
        Objects.requireNonNull(price.currency(), "La moneda es obligatoria");
        // NumberFormatException (texto que no es un número, "NaN", "Infinity") es una IllegalArgumentException
        BigDecimal amount = new BigDecimal(price.amount().strip());
        // Currency.getInstance lanza IllegalArgumentException si el código no existe
        return Money.of(amount, Currency.getInstance(price.currency()));
    }
}
