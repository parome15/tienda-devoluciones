package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link Order}: invariantes del constructor y cálculo del importe a reembolsar. */
class OrderTest {

    private static final Instant DELIVERED_AT = Instant.parse("2026-12-20T10:00:00Z");
    private static final ProductId SHOES = new ProductId("sku-shoes-42");
    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");

    private static OrderLine shoes() {
        return new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90"));
    }

    private static OrderLine tshirts() {
        return new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99"));
    }

    private static Order deliveredOrder(List<OrderLine> lines) {
        return new Order(new OrderId("order-1"), "customer-1", lines, OrderStatus.DELIVERED, DELIVERED_AT,
                PaymentMethod.CARD, null);
    }

    @Test
    void creates_delivered_order() {
        Order order = deliveredOrder(List.of(shoes(), tshirts()));

        assertThat(order.isDelivered()).isTrue();
        assertThat(order.currency()).isEqualTo(Money.EUR);
        assertThat(order.lineFor(TSHIRT)).contains(tshirts());
        assertThat(order.lineFor(new ProductId("sku-otro"))).isEmpty();
    }

    @Test
    void creates_order_not_delivered_without_delivery_date() {
        Order order = new Order(new OrderId("order-1"), "customer-1", List.of(shoes()), OrderStatus.CREATED, null,
                PaymentMethod.WALLET, null);

        assertThat(order.isDelivered()).isFalse();
    }

    @Test
    void rejects_delivered_order_without_delivery_date() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Order(new OrderId("order-1"), "customer-1",
                List.of(shoes()), OrderStatus.DELIVERED, null, PaymentMethod.CARD, null));
    }

    @Test
    void rejects_not_delivered_order_with_delivery_date() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Order(new OrderId("order-1"), "customer-1",
                List.of(shoes()), OrderStatus.CREATED, DELIVERED_AT, PaymentMethod.CARD, null));
    }

    @Test
    void rejects_order_without_lines() {
        assertThatIllegalArgumentException().isThrownBy(() -> deliveredOrder(List.of()));
    }

    @Test
    void rejects_order_with_repeated_product() {
        assertThatIllegalArgumentException().isThrownBy(() -> deliveredOrder(List.of(shoes(), shoes())));
    }

    @Test
    void rejects_order_with_mixed_currencies() {
        OrderLine inDollars = new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 1,
                Money.of(new BigDecimal("9.99"), Currency.getInstance("USD")));

        assertThatIllegalArgumentException().isThrownBy(() -> deliveredOrder(List.of(shoes(), inDollars)));
    }

    @Test
    void rejects_blank_customer() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Order(new OrderId("order-1"), " ",
                List.of(shoes()), OrderStatus.CREATED, null, PaymentMethod.CARD, null));
    }

    @Test
    void rejects_null_payment_method() {
        assertThatNullPointerException().isThrownBy(() -> new Order(new OrderId("order-1"), "customer-1",
                List.of(shoes()), OrderStatus.CREATED, null, null, null));
    }

    @Test
    void refund_with_decimals_is_exact() {
        Order order = deliveredOrder(List.of(shoes(), tshirts()));

        Money refund = order.refundFor(List.of(new ReturnLine(TSHIRT, 3, ReturnReason.DAMAGED)));

        assertThat(refund).isEqualTo(Money.euros("29.97"));
    }

    @Test
    void refund_adds_every_returned_line_with_order_prices() {
        Order order = deliveredOrder(List.of(shoes(), tshirts()));

        Money refund = order.refundFor(List.of(
                new ReturnLine(SHOES, 1, ReturnReason.WRONG_ITEM),
                new ReturnLine(TSHIRT, 2, ReturnReason.NO_LONGER_NEEDED)));

        assertThat(refund).isEqualTo(Money.euros("79.88"));
    }

    @Test
    void refund_rejects_product_not_in_order() {
        Order order = deliveredOrder(List.of(shoes()));

        assertThatThrownBy(() -> order.refundFor(List.of(new ReturnLine(TSHIRT, 1, ReturnReason.OTHER))))
                .isInstanceOfSatisfying(ReturnRuleViolationException.class,
                        ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.PRODUCT_NOT_IN_ORDER));
    }

    @Test
    void with_version_keeps_everything_else() {
        Order order = deliveredOrder(List.of(shoes()));

        Order updated = order.withVersion(3L);

        assertThat(updated.version()).isEqualTo(3L);
        assertThat(updated.withVersion(null)).isEqualTo(order);
    }
}
