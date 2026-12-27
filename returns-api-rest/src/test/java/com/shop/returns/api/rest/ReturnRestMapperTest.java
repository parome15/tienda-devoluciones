package com.shop.returns.api.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.api.rest.generated.model.RejectReturnRequest;
import com.shop.returns.api.rest.generated.model.RequestReturnRequest;
import com.shop.returns.api.rest.generated.model.ReturnLineRequest;
import com.shop.returns.api.rest.generated.model.ReturnReasonCode;
import com.shop.returns.api.rest.generated.model.ReturnResponse;
import com.shop.returns.api.rest.generated.model.ReturnStatusCode;
import com.shop.returns.application.reject.RejectReturnCommand;
import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Traducción entre los DTOs del contrato OpenAPI y el command / view. */
class ReturnRestMapperTest {

    private final ReturnRestMapper mapper = new ReturnRestMapper();

    private static ReturnLineRequest lineRequest(String productId, int quantity, ReturnReasonCode reason) {
        return new ReturnLineRequest(productId, quantity, reason);
    }

    @Test
    void maps_request_to_command() {
        RequestReturnRequest request = new RequestReturnRequest("order-1001", List.of(
                lineRequest("sku-shoes-42", 1, ReturnReasonCode.DAMAGED),
                lineRequest("sku-tshirt-m", 2, ReturnReasonCode.NO_LONGER_NEEDED)));

        RequestReturnCommand command = mapper.toCommand(request);

        assertThat(command.orderId()).isEqualTo(new OrderId("order-1001"));
        assertThat(command.lines()).containsExactly(
                new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED),
                new ReturnLine(new ProductId("sku-tshirt-m"), 2, ReturnReason.NO_LONGER_NEEDED));
    }

    @Test
    void every_reason_of_the_contract_exists_in_the_domain() {
        for (ReturnReasonCode code : ReturnReasonCode.values()) {
            RequestReturnRequest request = new RequestReturnRequest("order-1", List.of(lineRequest("sku-1", 1, code)));

            assertThat(mapper.toCommand(request).lines().getFirst().reason().name()).isEqualTo(code.name());
        }
    }

    @Test
    void rejects_repeated_product() {
        RequestReturnRequest request = new RequestReturnRequest("order-1001", List.of(
                lineRequest("sku-tshirt-m", 1, ReturnReasonCode.DAMAGED),
                lineRequest("sku-tshirt-m", 1, ReturnReasonCode.OTHER)));

        assertThatThrownBy(() -> mapper.toCommand(request))
                .isInstanceOf(InvalidReturnRequestException.class)
                .hasMessageContaining("sku-tshirt-m");
    }

    @Test
    void rejects_null_line() {
        List<ReturnLineRequest> lines = new ArrayList<>();
        lines.add(null);

        assertThatThrownBy(() -> mapper.toCommand(new RequestReturnRequest("order-1001", lines)))
                .isInstanceOf(InvalidReturnRequestException.class);
    }

    @Test
    void maps_view_to_response_with_amount_as_text_with_two_decimals() {
        ReturnId id = ReturnId.newId();
        ReturnView view = new ReturnView(id, new OrderId("order-1001"), ReturnStatus.REQUESTED,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.9"), null, null, Instant.parse("2026-12-26T12:00:00Z"));

        ReturnResponse response = mapper.toResponse(view);

        assertThat(response.getId()).isEqualTo(id.value());
        assertThat(response.getOrderId()).isEqualTo("order-1001");
        assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.REQUESTED);
        assertThat(response.getRefundAmount().getAmount()).isEqualTo("59.90");
        assertThat(response.getRefundAmount().getCurrency()).isEqualTo("EUR");
        assertThat(response.getRequestedAt()).isEqualTo(OffsetDateTime.of(2026, 12, 26, 12, 0, 0, 0, ZoneOffset.UTC));
        assertThat(response.getLines()).singleElement().satisfies(line -> {
            assertThat(line.getProductId()).isEqualTo("sku-shoes-42");
            assertThat(line.getQuantity()).isEqualTo(1);
            assertThat(line.getReason()).isEqualTo(ReturnReasonCode.DAMAGED);
        });
        assertThat(response.getRejectionReason()).isNull();
    }

    // --- etapa 2 ---

    @Test
    void maps_rejected_view_with_its_reason() {
        ReturnView view = new ReturnView(ReturnId.newId(), new OrderId("order-1001"), ReturnStatus.REJECTED,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.90"), "El producto se ha usado", null, Instant.parse("2026-12-26T12:00:00Z"));

        ReturnResponse response = mapper.toResponse(view);

        assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.REJECTED);
        assertThat(response.getRejectionReason()).isEqualTo("El producto se ha usado");
    }

    @Test
    void maps_reject_request_to_command() {
        UUID id = UUID.randomUUID();

        RejectReturnCommand command = mapper.toRejectCommand(id, new RejectReturnRequest("El producto se ha usado"));

        assertThat(command.returnId()).isEqualTo(new ReturnId(id));
        assertThat(command.reason()).isEqualTo("El producto se ha usado");
    }

    /** Espacios que el {@code \S} del contrato no ve como espacio pero {@code isBlank()} sí (U+2003, U+001C, U+001F) y espacios corrientes. */
    @ParameterizedTest
    @ValueSource(strings = {"\u2003", "\u2003\u2003", "\u001C", "\u001F", " \t\n "})
    void blank_reject_reason_is_an_invalid_request(String reason) {
        UUID id = UUID.randomUUID();
        RejectReturnRequest request = new RejectReturnRequest(reason);

        assertThatThrownBy(() -> mapper.toRejectCommand(id, request))
                .isInstanceOf(InvalidReturnRequestException.class);
    }

    /** Aclaración §2.1: los espacios no separables también cuentan como "en blanco". */
    @ParameterizedTest
    @ValueSource(strings = {"\u00A0", "\u202F", "\u00A0\u00A0", "\u2007", "\u200B", "\uFEFF"})
    void reject_reason_of_only_non_breaking_or_zero_width_spaces_is_an_invalid_request(String reason) {
        UUID id = UUID.randomUUID();
        RejectReturnRequest request = new RejectReturnRequest(reason);

        assertThatThrownBy(() -> mapper.toRejectCommand(id, request))
                .isInstanceOf(InvalidReturnRequestException.class)
                .hasMessage("El motivo del rechazo no puede estar en blanco");
    }

    @Test
    void maps_approve_command_and_queries() {
        UUID id = UUID.randomUUID();

        assertThat(mapper.toApproveCommand(id).returnId()).isEqualTo(new ReturnId(id));
        assertThat(mapper.toGetQuery(id).returnId()).isEqualTo(new ReturnId(id));
        assertThat(mapper.toListOrderReturnsQuery("order-1001").orderId()).isEqualTo(new OrderId("order-1001"));
    }

    // --- etapa 3 ---

    @Test
    void maps_refund_command() {
        UUID id = UUID.randomUUID();

        assertThat(mapper.toRefundCommand(id).returnId()).isEqualTo(new ReturnId(id));
    }

    @Test
    void maps_refunded_view_with_its_receipt() {
        Instant refundedAt = Instant.parse("2026-12-27T10:15:30Z");
        ReturnView view = new ReturnView(ReturnId.newId(), new OrderId("order-1001"), ReturnStatus.REFUNDED,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.90"), null,
                new com.shop.returns.domain.model.RefundReceipt(
                        com.shop.returns.domain.model.PaymentMethod.GIFT_CARD, "GIFT_CARD-x", refundedAt),
                Instant.parse("2026-12-26T12:00:00Z"));

        ReturnResponse response = mapper.toResponse(view);

        assertThat(response.getStatus()).isEqualTo(ReturnStatusCode.REFUNDED);
        assertThat(response.getRefund().getMethod().name()).isEqualTo("GIFT_CARD");
        assertThat(response.getRefund().getReference()).isEqualTo("GIFT_CARD-x");
        assertThat(response.getRefund().getRefundedAt()).isEqualTo(OffsetDateTime.of(2026, 12, 27, 10, 15, 30, 0, ZoneOffset.UTC));
    }

    @Test
    void view_without_receipt_has_no_refund() {
        ReturnView view = new ReturnView(ReturnId.newId(), new OrderId("order-1001"), ReturnStatus.APPROVED,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.90"), null, null, Instant.parse("2026-12-26T12:00:00Z"));

        assertThat(mapper.toResponse(view).getRefund()).isNull();
    }
}
