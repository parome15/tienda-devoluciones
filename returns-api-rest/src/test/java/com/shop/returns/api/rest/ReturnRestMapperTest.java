package com.shop.returns.api.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shop.returns.api.rest.generated.model.RequestReturnRequest;
import com.shop.returns.api.rest.generated.model.ReturnLineRequest;
import com.shop.returns.api.rest.generated.model.ReturnReasonCode;
import com.shop.returns.api.rest.generated.model.ReturnResponse;
import com.shop.returns.api.rest.generated.model.ReturnStatusCode;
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
import org.junit.jupiter.api.Test;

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
                Money.euros("59.9"), Instant.parse("2026-12-26T12:00:00Z"));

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
    }
}
