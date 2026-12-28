package com.shop.returns.api.grpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.api.grpc.generated.PaymentMethodCode;
import com.shop.returns.api.grpc.generated.ReturnReasonCode;
import com.shop.returns.api.grpc.generated.ReturnResponse;
import com.shop.returns.api.grpc.generated.ReturnStatusCode;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Spec etapa 5 §3.1 y §3.2: traducción entre los mensajes protobuf y las queries / la view. Ids
 * válidos e inválidos, y la respuesta con y sin reembolso y con y sin rechazo.
 */
class ReturnGrpcMapperTest {

    private static final String RETURN_ID = "3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10";
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-27T10:15:30Z");
    private static final Instant REFUNDED_AT = Instant.parse("2026-12-28T08:00:00.123456789Z");

    private final ReturnGrpcMapper mapper = new ReturnGrpcMapper();

    private static ReturnView view(ReturnStatus status, String rejectionReason, RefundReceipt refund) {
        return new ReturnView(ReturnId.of(RETURN_ID), new OrderId("order-1001"), status,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED),
                        new ReturnLine(new ProductId("sku-tshirt-m"), 2, ReturnReason.NO_LONGER_NEEDED)),
                Money.euros("59.90"), rejectionReason, refund, REQUESTED_AT);
    }

    // --- GetReturn: return_id ---

    @Test
    void a_canonical_uuid_becomes_the_query() {
        assertThat(mapper.toGetQuery(RETURN_ID).returnId()).isEqualTo(ReturnId.of(RETURN_ID));
    }

    @Test
    void an_uppercase_uuid_is_accepted_as_the_same_id() {
        assertThat(mapper.toGetQuery(RETURN_ID.toUpperCase()).returnId()).isEqualTo(ReturnId.of(RETURN_ID));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   \t\n"})
    void an_empty_or_blank_return_id_is_invalid(String returnId) {
        assertThatThrownBy(() -> mapper.toGetQuery(returnId))
                .isInstanceOf(InvalidGrpcRequestException.class)
                .hasMessage("El id de la devolución es obligatorio");
    }

    /**
     * §8: un id que no es un UUID canónico (formas raras que {@code UUID.fromString} acepta, con
     * espacios, signos, caracteres no hexadecimales, de otra longitud...) es {@code INVALID_ARGUMENT}.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "not-a-uuid",
            "1-2-3-4-5",
            "00000001-0002-0003-0004-000000000005-",
            " 3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a1",
            "3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10 ",
            "3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a1g",
            "3f2a0c526d0b4c6e9a4e2f1b7f5d9a10",
            "+f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a10",
            "3f2a0c52+6d0b-4c6e-9a4e-2f1b7f5d9a10",
            "0000000000000000000001-1-1-1-1111111",
            "3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9a1٠",
            "{3f2a0c52-6d0b-4c6e-9a4e-2f1b7f5d9}"})
    void a_return_id_that_is_not_a_canonical_uuid_is_invalid(String returnId) {
        assertThatThrownBy(() -> mapper.toGetQuery(returnId))
                .isInstanceOf(InvalidGrpcRequestException.class)
                .hasMessage("El id de la devolución tiene que ser un UUID");
    }

    @Test
    void a_huge_return_id_is_invalid_without_echoing_it() {
        String huge = "a".repeat(1_000_000);

        assertThatThrownBy(() -> mapper.toGetQuery(huge))
                .isInstanceOf(InvalidGrpcRequestException.class)
                .hasMessage("El id de la devolución tiene que ser un UUID");
    }

    @Test
    void the_invalid_message_does_not_repeat_what_the_client_sent() {
        String sent = "3f2a0c52-6d0b-4c6e-9a4e-pepe@mail.com";

        assertThatThrownBy(() -> mapper.toGetQuery(sent))
                .isInstanceOf(InvalidGrpcRequestException.class)
                .message().doesNotContain("pepe").doesNotContain(sent);
    }

    // --- ListOrderReturns: order_id ---

    @Test
    void an_order_id_becomes_the_query_as_is() {
        assertThat(mapper.toListOrderReturnsQuery("order-1001").orderId()).isEqualTo(new OrderId("order-1001"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\t", " \n \r "})
    void an_empty_or_blank_order_id_is_invalid(String orderId) {
        assertThatThrownBy(() -> mapper.toListOrderReturnsQuery(orderId))
                .isInstanceOf(InvalidGrpcRequestException.class)
                .hasMessage("El id del pedido es obligatorio");
    }

    /** §8: {@code order_id} no tiene límite de longitud, igual que en REST. */
    @Test
    void a_very_long_order_id_is_accepted() {
        String longId = "o".repeat(10_000);

        assertThat(mapper.toListOrderReturnsQuery(longId).orderId().value()).isEqualTo(longId);
    }

    // --- ReturnResponse ---

    @Test
    void a_requested_return_has_every_field_and_no_rejection_nor_refund() {
        ReturnResponse response = mapper.toResponse(view(ReturnStatus.REQUESTED, null, null));

        assertThat(response.getId()).isEqualTo(RETURN_ID);
        assertThat(response.getOrderId()).isEqualTo("order-1001");
        assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.RETURN_STATUS_REQUESTED);
        assertThat(response.getRefundAmount()).isEqualTo("59.90");
        assertThat(response.getCurrency()).isEqualTo("EUR");
        assertThat(response.getRequestedAt()).isEqualTo("2026-12-27T10:15:30Z");
        assertThat(response.getLinesList()).hasSize(2);
        assertThat(response.getLines(0).getProductId()).isEqualTo("sku-shoes-42");
        assertThat(response.getLines(0).getQuantity()).isEqualTo(1);
        assertThat(response.getLines(0).getReason()).isEqualTo(ReturnReasonCode.RETURN_REASON_DAMAGED);
        assertThat(response.getLines(1).getProductId()).isEqualTo("sku-tshirt-m");
        assertThat(response.getLines(1).getQuantity()).isEqualTo(2);
        assertThat(response.getLines(1).getReason()).isEqualTo(ReturnReasonCode.RETURN_REASON_NO_LONGER_NEEDED);
        assertThat(response.getRejectionReason()).isEmpty();
        assertThat(response.hasRefund()).isFalse();
    }

    @Test
    void a_rejected_return_has_the_rejection_reason_and_no_refund() {
        ReturnResponse response = mapper.toResponse(view(ReturnStatus.REJECTED, "Producto usado", null));

        assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.RETURN_STATUS_REJECTED);
        assertThat(response.getRejectionReason()).isEqualTo("Producto usado");
        assertThat(response.hasRefund()).isFalse();
    }

    @Test
    void a_refunded_return_has_the_refund_and_no_rejection_reason() {
        ReturnResponse response = mapper.toResponse(view(ReturnStatus.REFUNDED, null,
                new RefundReceipt(PaymentMethod.CARD, "rf_abc", REFUNDED_AT)));

        assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.RETURN_STATUS_REFUNDED);
        assertThat(response.hasRefund()).isTrue();
        assertThat(response.getRefund().getMethod()).isEqualTo(PaymentMethodCode.PAYMENT_METHOD_CARD);
        assertThat(response.getRefund().getReference()).isEqualTo("rf_abc");
        assertThat(response.getRefund().getRefundedAt()).isEqualTo("2026-12-28T08:00:00.123456789Z");
        assertThat(response.getRejectionReason()).isEmpty();
    }

    @Test
    void the_amount_keeps_two_decimals() {
        ReturnView view = new ReturnView(ReturnId.of(RETURN_ID), new OrderId("order-1"), ReturnStatus.APPROVED,
                List.of(new ReturnLine(new ProductId("sku-1"), 1, ReturnReason.OTHER)),
                Money.euros("10"), null, null, REQUESTED_AT);

        assertThat(mapper.toResponse(view).getRefundAmount()).isEqualTo("10.00");
    }

    @ParameterizedTest
    @EnumSource(ReturnStatus.class)
    void every_status_has_its_code_and_never_unspecified(ReturnStatus status) {
        ReturnResponse response = mapper.toResponse(view(status, null, null));

        assertThat(response.getStatus().name()).isEqualTo("RETURN_STATUS_" + status.name());
    }

    @ParameterizedTest
    @EnumSource(ReturnReason.class)
    void every_reason_has_its_code(ReturnReason reason) {
        ReturnView view = new ReturnView(ReturnId.of(RETURN_ID), new OrderId("order-1"), ReturnStatus.REQUESTED,
                List.of(new ReturnLine(new ProductId("sku-1"), 1, reason)),
                Money.euros("1.00"), null, null, REQUESTED_AT);

        assertThat(mapper.toResponse(view).getLines(0).getReason().name()).isEqualTo("RETURN_REASON_" + reason.name());
    }

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void every_payment_method_has_its_code(PaymentMethod method) {
        ReturnResponse response = mapper.toResponse(view(ReturnStatus.REFUNDED, null,
                new RefundReceipt(method, "ref", REFUNDED_AT)));

        assertThat(response.getRefund().getMethod().name()).isEqualTo("PAYMENT_METHOD_" + method.name());
    }

    /** Un {@code int32} de protobuf cabe la cantidad más grande que admite el dominio. */
    @Test
    void the_largest_quantity_is_kept() {
        ReturnView view = new ReturnView(ReturnId.of(RETURN_ID), new OrderId("order-1"), ReturnStatus.REQUESTED,
                List.of(new ReturnLine(new ProductId("sku-1"), Integer.MAX_VALUE, ReturnReason.OTHER)),
                Money.euros("1.00"), null, null, REQUESTED_AT);

        assertThat(mapper.toResponse(view).getLines(0).getQuantity()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void the_response_survives_the_wire_format() throws Exception {
        ReturnResponse response = mapper.toResponse(view(ReturnStatus.REFUNDED, null,
                new RefundReceipt(PaymentMethod.WALLET, "WALLET-" + RETURN_ID, REFUNDED_AT)));

        assertThat(ReturnResponse.parseFrom(response.toByteArray())).isEqualTo(response);
    }
}
