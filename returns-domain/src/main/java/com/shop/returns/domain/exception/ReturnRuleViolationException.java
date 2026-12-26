package com.shop.returns.domain.exception;

import java.util.Objects;

/** Se incumple una regla de devolución (R2–R6). Lleva el código de la regla y un mensaje que explica qué ha fallado. */
public class ReturnRuleViolationException extends DomainException {

    private final ReturnRule rule;

    public ReturnRuleViolationException(ReturnRule rule, String message) {
        super(message);
        this.rule = Objects.requireNonNull(rule, "El código de la regla es obligatorio");
    }

    public ReturnRule rule() {
        return rule;
    }
}
