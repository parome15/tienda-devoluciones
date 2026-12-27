package com.shop.returns.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Mappers de MapStruct entre dominio y documento. Las implementaciones generadas son beans de
 * Spring con el {@link ValueObjectMapper} inyectado en un campo: aquí lo inyecta Mockito
 * ({@code @Spy} de la implementación real), sin levantar Spring.
 */
@ExtendWith(MockitoExtension.class)
class DocumentMappersTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    @Spy
    ValueObjectMapperImpl valueObjectMapper;

    @InjectMocks
    OrderDocumentMapperImpl orderMapper;

    @InjectMocks
    ReturnDocumentMapperImpl returnMapper;

    static Order order(OrderStatus status, Instant deliveredAt) {
        return new Order(new OrderId("order-1"), "customer-1",
                List.of(new OrderLine(new ProductId("sku-tshirt-m"), "Camiseta", "CLOTHING", 3, Money.euros("9.99"))),
                status, deliveredAt, PaymentMethod.GIFT_CARD, 2L);
    }

    @Test
    void order_is_stored_with_simple_types() {
        OrderDocument document = orderMapper.toDocument(order(OrderStatus.DELIVERED, NOW));

        assertThat(document.id()).isEqualTo("order-1");
        assertThat(document.status()).isEqualTo("DELIVERED");
        assertThat(document.paymentMethod()).isEqualTo("GIFT_CARD");
        assertThat(document.version()).isEqualTo(2L);
        OrderLineDocument line = document.lines().getFirst();
        assertThat(line.productId()).isEqualTo("sku-tshirt-m");
        assertThat(line.unitPrice()).isEqualTo(new MoneyDocument(new BigDecimal("9.99"), "EUR"));
    }

    @Test
    void delivered_order_round_trips() {
        Order order = order(OrderStatus.DELIVERED, NOW);

        assertThat(orderMapper.toDomain(orderMapper.toDocument(order))).isEqualTo(order);
    }

    @Test
    void order_not_delivered_round_trips_without_delivery_date() {
        Order order = order(OrderStatus.CREATED, null);

        assertThat(orderMapper.toDomain(orderMapper.toDocument(order))).isEqualTo(order);
    }

    @Test
    void return_is_stored_with_simple_types_and_round_trips() {
        ReturnRequest request = new ReturnRequest(ReturnId.newId(), new OrderId("order-1"),
                List.of(new ReturnLine(new ProductId("sku-tshirt-m"), 3, ReturnReason.NOT_AS_DESCRIBED)),
                ReturnStatus.REQUESTED, Money.euros("29.97"), null, null, NOW, null);

        ReturnDocument document = returnMapper.toDocument(request);

        assertThat(document.id()).isEqualTo(request.id().toString());
        assertThat(document.orderId()).isEqualTo("order-1");
        assertThat(document.status()).isEqualTo("REQUESTED");
        assertThat(document.refundAmount()).isEqualTo(new MoneyDocument(new BigDecimal("29.97"), "EUR"));
        assertThat(document.lines().getFirst().reason()).isEqualTo("NOT_AS_DESCRIBED");
        assertThat(returnMapper.toDomain(document)).isEqualTo(request);
    }

    @Test
    void rejected_return_keeps_its_reason() {
        ReturnRequest request = new ReturnRequest(ReturnId.newId(), new OrderId("order-1"),
                List.of(new ReturnLine(new ProductId("sku-tshirt-m"), 1, ReturnReason.OTHER)),
                ReturnStatus.REJECTED, Money.euros("9.99"), "Producto usado", null, NOW, 1L);

        assertThat(returnMapper.toDomain(returnMapper.toDocument(request))).isEqualTo(request);
    }

    /** Spec §5.3: el subdocumento {@code refund} (método, referencia y fecha). */
    @Test
    void refunded_return_stores_the_receipt_as_a_subdocument_and_round_trips() {
        RefundReceipt receipt = new RefundReceipt(PaymentMethod.CARD, "rf_abc", NOW.plusSeconds(60));
        ReturnRequest request = new ReturnRequest(ReturnId.newId(), new OrderId("order-1"),
                List.of(new ReturnLine(new ProductId("sku-tshirt-m"), 1, ReturnReason.OTHER)),
                ReturnStatus.REFUNDED, Money.euros("9.99"), null, receipt, NOW, 2L);

        ReturnDocument document = returnMapper.toDocument(request);

        assertThat(document.status()).isEqualTo("REFUNDED");
        assertThat(document.refund()).isEqualTo(new RefundReceiptDocument("CARD", "rf_abc", NOW.plusSeconds(60)));
        assertThat(returnMapper.toDomain(document)).isEqualTo(request);
    }

    @Test
    void return_not_refunded_has_no_refund_subdocument() {
        ReturnRequest request = new ReturnRequest(ReturnId.newId(), new OrderId("order-1"),
                List.of(new ReturnLine(new ProductId("sku-tshirt-m"), 1, ReturnReason.OTHER)),
                ReturnStatus.APPROVED, Money.euros("9.99"), null, null, NOW, 1L);

        ReturnDocument document = returnMapper.toDocument(request);

        assertThat(document.refund()).isNull();
        assertThat(returnMapper.toDomain(document).refund()).isNull();
    }

    @Test
    void money_read_from_database_with_other_scale_is_normalized() {
        // Decimal128 puede volver como 9.9: el dominio lo deja en 9.90
        Money money = valueObjectMapper.toDomain(new MoneyDocument(new BigDecimal("9.9"), "EUR"));

        assertThat(money).isEqualTo(Money.euros("9.90"));
    }

    @Test
    void null_values_map_to_null() {
        assertThat(valueObjectMapper.toDocument((Money) null)).isNull();
        assertThat(valueObjectMapper.toDomain((MoneyDocument) null)).isNull();
        assertThat(valueObjectMapper.toOrderId(null)).isNull();
        assertThat(valueObjectMapper.toReturnId(null)).isNull();
    }
}
