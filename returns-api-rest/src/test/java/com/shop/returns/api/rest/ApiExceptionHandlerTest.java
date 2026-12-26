package com.shop.returns.api.rest;

import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.exception.OrderNotFoundException;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import com.shop.returns.domain.model.OrderId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;

/** Mapeo de las excepciones propias a Problem Details (la parte HTTP se prueba en returns-boot). */
class ApiExceptionHandlerTest {

    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void order_not_found_is_404() {
        ResponseEntity<ProblemDetail> response = handler.handleOrderNotFound(
                new OrderNotFoundException(new OrderId("order-x")));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(404);
        assertThat(response.getBody().getDetail()).contains("order-x");
        // Sin propiedades extra, ProblemDetail devuelve null (no un mapa vacío): no hay "rule"
        assertThat(response.getBody().getProperties()).isNullOrEmpty();
    }

    @ParameterizedTest
    @EnumSource(ReturnRule.class)
    void rule_violation_is_422_with_rule_property(ReturnRule rule) {
        ResponseEntity<ProblemDetail> response = handler.handleRuleViolation(
                new ReturnRuleViolationException(rule, "detalle de la regla"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getStatus()).isEqualTo(422);
        assertThat(response.getBody().getTitle()).isEqualTo("Regla de devolución incumplida");
        assertThat(response.getBody().getDetail()).isEqualTo("detalle de la regla");
        assertThat(response.getBody().getProperties()).containsEntry("rule", rule.name());
    }

    @Test
    void invalid_request_is_400() {
        ResponseEntity<ProblemDetail> response = handler.handleInvalidRequest(
                new InvalidReturnRequestException("producto repetido"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getDetail()).isEqualTo("producto repetido");
    }
}
