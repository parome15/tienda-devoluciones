package com.shop.returns.application.request.validation;

import com.shop.returns.application.policy.ReturnPolicy;
import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.ReturnLine;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * R4: ningún producto de la solicitud es de una categoría excluida
 * (configurable en {@code returns.excluded-categories}).
 *
 * <p>Los productos que no están en el pedido se saltan: eso es R5, de
 * {@link ReturnableQuantityValidator}.
 */
@Component
@org.springframework.core.annotation.Order(ValidationOrder.EXCLUDED_CATEGORY)
@RequiredArgsConstructor
public class ExcludedCategoryValidator implements ReturnRequestValidator {

    private final ReturnPolicy returnPolicy;

    @Override
    public Mono<Void> validate(Order order, RequestReturnCommand command) {
        return Mono.defer(() -> {
            for (ReturnLine line : command.lines()) {
                Optional<OrderLine> orderLine = order.lineFor(line.productId());
                if (orderLine.isPresent() && returnPolicy.isExcluded(orderLine.get().category())) {
                    return Mono.error(new ReturnRuleViolationException(
                            ReturnRule.EXCLUDED_CATEGORY,
                            "El producto %s es de la categoría %s, que no admite devoluciones"
                                    .formatted(line.productId(), orderLine.get().category())));
                }
            }
            return Mono.empty();
        });
    }
}
