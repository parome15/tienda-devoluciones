package com.shop.returns.api.rest;

import com.shop.returns.api.rest.generated.model.MoneyResponse;
import com.shop.returns.api.rest.generated.model.PaymentMethodCode;
import com.shop.returns.api.rest.generated.model.RefundResponse;
import com.shop.returns.api.rest.generated.model.RejectReturnRequest;
import com.shop.returns.api.rest.generated.model.RequestReturnRequest;
import com.shop.returns.api.rest.generated.model.ReturnLineRequest;
import com.shop.returns.api.rest.generated.model.ReturnLineResponse;
import com.shop.returns.api.rest.generated.model.ReturnReasonCode;
import com.shop.returns.api.rest.generated.model.ReturnResponse;
import com.shop.returns.api.rest.generated.model.ReturnStatusCode;
import com.shop.returns.application.approve.ApproveReturnCommand;
import com.shop.returns.application.query.GetReturnQuery;
import com.shop.returns.application.query.ListOrderReturnsQuery;
import com.shop.returns.application.refund.RefundReturnCommand;
import com.shop.returns.application.reject.RejectReturnCommand;
import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.RefundReceipt;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnRequest;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Traduce entre los DTOs generados del contrato OpenAPI y los commands, queries y view de la aplicación.
 *
 * <p>Los DTOs ya llegan validados con Bean Validation (campos obligatorios, rangos, tamaño
 * de la lista). Aquí se comprueba lo que el contrato no sabe expresar: que no se repita un
 * producto en la misma solicitud y que el motivo de un rechazo no esté en blanco con la misma
 * definición que el dominio.
 */
@Component
public class ReturnRestMapper {

    /**
     * El producto repetido se detecta aquí, línea a línea, <b>antes</b> de construir el
     * command: así se lanza {@link InvalidReturnRequestException} (400) y no la
     * {@code IllegalArgumentException} del constructor de {@link RequestReturnCommand}, que daría un 500.
     */
    public RequestReturnCommand toCommand(RequestReturnRequest request) {
        Set<String> seenProducts = new HashSet<>();
        List<ReturnLine> lines = new ArrayList<>();
        for (ReturnLineRequest line : request.getLines()) {
            if (line == null) {
                throw new InvalidReturnRequestException("La solicitud contiene una línea vacía");
            }
            if (!seenProducts.add(line.getProductId())) {
                throw new InvalidReturnRequestException(
                        "El producto %s aparece más de una vez en la solicitud".formatted(line.getProductId()));
            }
            lines.add(new ReturnLine(
                    new ProductId(line.getProductId()),
                    line.getQuantity(),
                    ReturnReason.valueOf(line.getReason().name())));
        }
        return new RequestReturnCommand(new OrderId(request.getOrderId()), lines);
    }

    public ApproveReturnCommand toApproveCommand(UUID returnId) {
        return new ApproveReturnCommand(new ReturnId(returnId));
    }

    /**
     * El contrato ya valida el motivo: de 1 a 500 caracteres y con algún carácter que no sea
     * espacio. Pero el {@code \S} del {@code @Pattern} no ve como espacio algunos caracteres que
     * el dominio sí trata así (por ejemplo, U+2003, U+001C–U+001F, U+00A0 o U+200B). Por eso aquí
     * se vuelve a comprobar con {@link ReturnRequest#isBlankRejectionReason(String)}, la única
     * definición de "en blanco" del dominio: así ese motivo da un 400
     * ({@link InvalidReturnRequestException}) y no la {@code IllegalArgumentException} de
     * {@code ReturnRequest}, que acabaría en un 500.
     */
    public RejectReturnCommand toRejectCommand(UUID returnId, RejectReturnRequest request) {
        if (ReturnRequest.isBlankRejectionReason(request.getReason())) {
            throw new InvalidReturnRequestException("El motivo del rechazo no puede estar en blanco");
        }
        return new RejectReturnCommand(new ReturnId(returnId), request.getReason());
    }

    public RefundReturnCommand toRefundCommand(UUID returnId) {
        return new RefundReturnCommand(new ReturnId(returnId));
    }

    public GetReturnQuery toGetQuery(UUID returnId) {
        return new GetReturnQuery(new ReturnId(returnId));
    }

    public ListOrderReturnsQuery toListOrderReturnsQuery(String orderId) {
        return new ListOrderReturnsQuery(new OrderId(orderId));
    }

    /**
     * {@code rejectionReason} es {@code null} si no está rechazada, y {@code refund} si no está
     * reembolsada: entonces no salen en el JSON.
     */
    public ReturnResponse toResponse(ReturnView view) {
        return new ReturnResponse()
                .id(view.id().value())
                .orderId(view.orderId().value())
                .status(ReturnStatusCode.valueOf(view.status().name()))
                .lines(view.lines().stream().map(this::toResponse).toList())
                .refundAmount(toResponse(view.refundAmount()))
                .rejectionReason(view.rejectionReason())
                .refund(view.refund() == null ? null : toResponse(view.refund()))
                .requestedAt(view.requestedAt().atOffset(ZoneOffset.UTC));
    }

    private ReturnLineResponse toResponse(ReturnLine line) {
        return new ReturnLineResponse()
                .productId(line.productId().value())
                .quantity(line.quantity())
                .reason(ReturnReasonCode.valueOf(line.reason().name()));
    }

    private RefundResponse toResponse(RefundReceipt receipt) {
        return new RefundResponse()
                .method(PaymentMethodCode.valueOf(receipt.method().name()))
                .reference(receipt.reference())
                .refundedAt(receipt.refundedAt().atOffset(ZoneOffset.UTC));
    }

    /** El importe viaja como texto ("59.90") para no perder precisión en el JSON. */
    private MoneyResponse toResponse(Money money) {
        return new MoneyResponse()
                .amount(money.amount().toPlainString())
                .currency(money.currency().getCurrencyCode());
    }
}
