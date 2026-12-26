package com.shop.returns.api.rest;

import com.shop.returns.api.rest.generated.model.MoneyResponse;
import com.shop.returns.api.rest.generated.model.RequestReturnRequest;
import com.shop.returns.api.rest.generated.model.ReturnLineRequest;
import com.shop.returns.api.rest.generated.model.ReturnLineResponse;
import com.shop.returns.api.rest.generated.model.ReturnReasonCode;
import com.shop.returns.api.rest.generated.model.ReturnResponse;
import com.shop.returns.api.rest.generated.model.ReturnStatusCode;
import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Traduce entre los DTOs generados del contrato OpenAPI y el command / view de la aplicación.
 *
 * <p>Los DTOs ya llegan validados con Bean Validation (campos obligatorios, rangos, tamaño
 * de la lista). Aquí se comprueba lo que el contrato no sabe expresar: que no se repita un
 * producto en la misma solicitud.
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

    public ReturnResponse toResponse(ReturnView view) {
        return new ReturnResponse()
                .id(view.id().value())
                .orderId(view.orderId().value())
                .status(ReturnStatusCode.valueOf(view.status().name()))
                .lines(view.lines().stream().map(this::toResponse).toList())
                .refundAmount(toResponse(view.refundAmount()))
                .requestedAt(view.requestedAt().atOffset(ZoneOffset.UTC));
    }

    private ReturnLineResponse toResponse(ReturnLine line) {
        return new ReturnLineResponse()
                .productId(line.productId().value())
                .quantity(line.quantity())
                .reason(ReturnReasonCode.valueOf(line.reason().name()));
    }

    /** El importe viaja como texto ("59.90") para no perder precisión en el JSON. */
    private MoneyResponse toResponse(Money money) {
        return new MoneyResponse()
                .amount(money.amount().toPlainString())
                .currency(money.currency().getCurrencyCode());
    }
}
