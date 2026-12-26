package com.shop.returns.application.request.validation;

import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.Order;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * R1 y R2: el pedido existe y está entregado.
 *
 * <p>R1 (que exista) se resuelve al cargarlo: el handler hace {@code switchIfEmpty} con
 * {@code OrderNotFoundException} antes de llamar a la cadena, porque sin pedido no hay nada
 * que validar. Aquí llega siempre un pedido que existe y se comprueba R2.
 */
@Component
@org.springframework.core.annotation.Order(ValidationOrder.ORDER_DELIVERED)
public class OrderDeliveredValidator implements ReturnRequestValidator {

    @Override
    public Mono<Void> validate(Order order, RequestReturnCommand command) {
        return Mono.defer(() -> order.isDelivered()
                ? Mono.empty()
                : Mono.error(new ReturnRuleViolationException(
                        ReturnRule.ORDER_NOT_DELIVERED,
                        "El pedido %s no está entregado (estado: %s)".formatted(order.id(), order.status()))));
    }
}
