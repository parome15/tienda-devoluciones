package com.shop.returns.application.request.validation;

import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * R5 y R6: cada producto está en el pedido y no se devuelven más unidades de las compradas.
 *
 * <p>R6 suma lo pedido ahora y lo ya pedido en otras devoluciones del pedido en
 * {@code REQUESTED}, {@code APPROVED} o {@code REFUNDED}; las {@code REJECTED} no cuentan.
 * Es el último eslabón porque es el único que lee de la base de datos.
 */
@Component
@org.springframework.core.annotation.Order(ValidationOrder.RETURNABLE_QUANTITY)
@RequiredArgsConstructor
public class ReturnableQuantityValidator implements ReturnRequestValidator {

    private final ReturnRepositoryPort returnRepository;

    @Override
    public Mono<Void> validate(Order order, RequestReturnCommand command) {
        return checkProductsAreInOrder(order, command)
                .then(Mono.defer(() -> returnRepository.findByOrderId(order.id())
                        .filter(previous -> previous.status().consumesReturnableQuantity())
                        .collectList()
                        .flatMap(previousReturns -> checkQuantities(order, command, previousReturns))));
    }

    /** R5: cada producto de la solicitud está en el pedido. */
    private Mono<Void> checkProductsAreInOrder(Order order, RequestReturnCommand command) {
        return Mono.defer(() -> {
            for (ReturnLine line : command.lines()) {
                if (order.lineFor(line.productId()).isEmpty()) {
                    return Mono.error(new ReturnRuleViolationException(
                            ReturnRule.PRODUCT_NOT_IN_ORDER,
                            "El producto %s no está en el pedido %s".formatted(line.productId(), order.id())));
                }
            }
            return Mono.empty();
        });
    }

    /**
     * R6: pedido ahora + ya pedido antes ≤ comprado, producto a producto.
     *
     * <p>Se compara sin sumar lo que manda el cliente: {@code pedida > comprada − ya pedida}.
     * Si se sumara {@code pedida + ya pedida} con {@code int}, una cantidad enorme
     * ({@code Integer.MAX_VALUE}) daría la vuelta a un número negativo y la regla pasaría.
     * Lo ya pedido se acumula en {@code long}, así que la resta tampoco puede desbordarse.
     */
    private Mono<Void> checkQuantities(
            Order order,
            RequestReturnCommand command,
            List<ReturnRequest> previousReturns) {
        for (ReturnLine line : command.lines()) {
            Optional<OrderLine> orderLine = order.lineFor(line.productId());
            int purchased = orderLine.map(OrderLine::quantity).orElse(0);
            long alreadyRequested = previousReturns.stream()
                    .mapToLong(previous -> previous.quantityOf(line.productId()))
                    .sum();
            long stillReturnable = purchased - alreadyRequested;
            if (line.quantity() > stillReturnable) {
                return Mono.error(new ReturnRuleViolationException(
                        ReturnRule.QUANTITY_EXCEEDED,
                        "Del producto %s se compraron %d unidades, ya hay %d en otras devoluciones y se piden %d"
                                .formatted(line.productId(), purchased, alreadyRequested, line.quantity())));
            }
        }
        return Mono.empty();
    }
}
