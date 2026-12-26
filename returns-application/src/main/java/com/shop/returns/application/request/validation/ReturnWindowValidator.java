package com.shop.returns.application.request.validation;

import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.Order;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * R3: han pasado como mucho 30 días desde la entrega.
 *
 * <p>El día 30 todavía vale: se acepta si {@code ahora ≤ deliveredAt + 30 días}. La hora sale
 * del {@link Clock} inyectado, para que los tests puedan fijarla.
 */
@Component
@org.springframework.core.annotation.Order(ValidationOrder.RETURN_WINDOW)
@RequiredArgsConstructor
public class ReturnWindowValidator implements ReturnRequestValidator {

    static final Duration RETURN_WINDOW = Duration.ofDays(30);

    private final Clock clock;

    @Override
    public Mono<Void> validate(Order order, RequestReturnCommand command) {
        return Mono.defer(() -> {
            // Sin entrega no hay plazo que contar: eso lo rechaza OrderDeliveredValidator (R2)
            if (!order.isDelivered()) {
                return Mono.empty();
            }
            Instant now = clock.instant();
            Instant deadline = order.deliveredAt().plus(RETURN_WINDOW);
            if (now.isAfter(deadline)) {
                return Mono.error(new ReturnRuleViolationException(
                        ReturnRule.RETURN_WINDOW_EXPIRED,
                        "El pedido %s se entregó el %s y el plazo de %d días para devolverlo terminó el %s"
                                .formatted(order.id(), order.deliveredAt(), RETURN_WINDOW.toDays(), deadline)));
            }
            return Mono.empty();
        });
    }
}
