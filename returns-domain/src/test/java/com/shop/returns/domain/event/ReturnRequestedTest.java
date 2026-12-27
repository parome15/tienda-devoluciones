package com.shop.returns.domain.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Evento {@link ReturnRequested} y excepción de regla. */
class ReturnRequestedTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    @Test
    void event_copies_id_order_and_amount_of_the_return() {
        ReturnRequest request = new ReturnRequest(ReturnId.newId(), new OrderId("order-1"),
                List.of(new ReturnLine(new ProductId("sku-1"), 1, ReturnReason.DAMAGED)),
                ReturnStatus.REQUESTED, Money.euros("9.99"), null, null, NOW, 0L);

        ReturnRequested event = ReturnRequested.of(request, NOW);

        assertThat(event.returnId()).isEqualTo(request.id());
        assertThat(event.orderId()).isEqualTo(request.orderId());
        assertThat(event.refundAmount()).isEqualTo(Money.euros("9.99"));
        assertThat(event.occurredAt()).isEqualTo(NOW);
    }

    @Test
    void event_rejects_null_fields() {
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRequested(ReturnId.newId(), new OrderId("order-1"), null, NOW));
        assertThatNullPointerException().isThrownBy(
                () -> new ReturnRequested(ReturnId.newId(), new OrderId("order-1"), Money.euros("1.00"), null));
    }

    @Test
    void rule_violation_requires_a_rule() {
        assertThatNullPointerException().isThrownBy(() -> new ReturnRuleViolationException(null, "mensaje"));
    }
}
