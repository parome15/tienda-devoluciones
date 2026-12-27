package com.shop.returns.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link ReturnRequest}: la fábrica la deja en REQUESTED con el importe del pedido. */
class ReturnRequestTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final ProductId SHOES = new ProductId("sku-shoes-42");
    private static final ProductId TSHIRT = new ProductId("sku-tshirt-m");

    private static final Order ORDER = new Order(new OrderId("order-1"), "customer-1",
            List.of(new OrderLine(SHOES, "Zapatillas", "FOOTWEAR", 1, Money.euros("59.90")),
                    new OrderLine(TSHIRT, "Camiseta", "CLOTHING", 3, Money.euros("9.99"))),
            OrderStatus.DELIVERED, NOW.minusSeconds(3600), PaymentMethod.CARD, 0L);

    @Test
    void request_creates_requested_return_with_refund_from_order_prices() {
        ReturnId id = ReturnId.newId();
        List<ReturnLine> lines = List.of(new ReturnLine(TSHIRT, 3, ReturnReason.DAMAGED));

        ReturnRequest request = ReturnRequest.request(id, ORDER, lines, NOW);

        assertThat(request.id()).isEqualTo(id);
        assertThat(request.orderId()).isEqualTo(ORDER.id());
        assertThat(request.status()).isEqualTo(ReturnStatus.REQUESTED);
        assertThat(request.refundAmount()).isEqualTo(Money.euros("29.97"));
        assertThat(request.rejectionReason()).isNull();
        assertThat(request.requestedAt()).isEqualTo(NOW);
        assertThat(request.version()).isNull();
        assertThat(request.lines()).isEqualTo(lines);
    }

    @Test
    void request_rejects_product_not_in_order() {
        List<ReturnLine> lines = List.of(new ReturnLine(new ProductId("sku-otro"), 1, ReturnReason.OTHER));

        assertThatThrownBy(() -> ReturnRequest.request(ReturnId.newId(), ORDER, lines, NOW))
                .isInstanceOfSatisfying(ReturnRuleViolationException.class,
                        ex -> assertThat(ex.rule()).isEqualTo(ReturnRule.PRODUCT_NOT_IN_ORDER));
    }

    @Test
    void rejects_return_without_lines() {
        assertThatIllegalArgumentException().isThrownBy(
                () -> ReturnRequest.request(ReturnId.newId(), ORDER, List.of(), NOW));
    }

    @Test
    void rejects_repeated_product() {
        List<ReturnLine> lines = List.of(
                new ReturnLine(TSHIRT, 1, ReturnReason.DAMAGED),
                new ReturnLine(TSHIRT, 1, ReturnReason.OTHER));

        assertThatIllegalArgumentException().isThrownBy(
                () -> ReturnRequest.request(ReturnId.newId(), ORDER, lines, NOW));
    }

    @Test
    void rejects_null_mandatory_fields() {
        List<ReturnLine> lines = List.of(new ReturnLine(TSHIRT, 1, ReturnReason.DAMAGED));

        assertThatNullPointerException().isThrownBy(() -> new ReturnRequest(ReturnId.newId(), ORDER.id(), lines,
                null, Money.euros("9.99"), null, null, NOW, null));
        assertThatNullPointerException().isThrownBy(() -> new ReturnRequest(ReturnId.newId(), ORDER.id(), lines,
                ReturnStatus.REQUESTED, null, null, null, NOW, null));
        assertThatNullPointerException().isThrownBy(() -> new ReturnRequest(ReturnId.newId(), ORDER.id(), lines,
                ReturnStatus.REQUESTED, Money.euros("9.99"), null, null, null, null));
    }

    @Test
    void quantity_of_returns_units_of_a_product_or_zero() {
        ReturnRequest request = ReturnRequest.request(ReturnId.newId(), ORDER,
                List.of(new ReturnLine(TSHIRT, 2, ReturnReason.DAMAGED)), NOW);

        assertThat(request.quantityOf(TSHIRT)).isEqualTo(2);
        assertThat(request.quantityOf(SHOES)).isZero();
    }
}
