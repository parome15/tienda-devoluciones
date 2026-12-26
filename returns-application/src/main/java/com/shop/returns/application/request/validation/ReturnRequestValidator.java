package com.shop.returns.application.request.validation;

import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.domain.model.Order;
import reactor.core.publisher.Mono;

/**
 * Un eslabón de la cadena de validadores (patrón Chain of Responsibility).
 *
 * <p>Devuelve un {@code Mono} vacío si la regla se cumple, o {@code Mono.error} con una
 * {@code ReturnRuleViolationException} si no. El handler los encadena con {@code then}
 * en el orden de {@code @Order}, así que el primer error corta la cadena.
 */
public interface ReturnRequestValidator {

    Mono<Void> validate(Order order, RequestReturnCommand command);
}
