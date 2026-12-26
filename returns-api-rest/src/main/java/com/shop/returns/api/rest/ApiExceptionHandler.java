package com.shop.returns.api.rest;

import com.shop.returns.domain.exception.OrderNotFoundException;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.reactive.result.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Traduce las excepciones a respuestas HTTP con formato Problem Details (RFC 9457).
 *
 * <p>Hereda de {@link ResponseEntityExceptionHandler}, que ya convierte en Problem Details los
 * errores de Spring: {@code WebExchangeBindException} (falla Bean Validation) y
 * {@code ServerWebInputException} (JSON mal formado, un enum desconocido...), los dos 400.
 * Aquí se añaden los errores propios:
 * <ul>
 *   <li>{@link OrderNotFoundException} → 404;</li>
 *   <li>{@link ReturnRuleViolationException} → 422 con la propiedad {@code rule};</li>
 *   <li>{@link InvalidReturnRequestException} (producto repetido) → 400.</li>
 * </ul>
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    static final String RULE_PROPERTY = "rule";
    static final String ERRORS_PROPERTY = "errors";

    @ExceptionHandler(OrderNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleOrderNotFound(OrderNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Pedido no encontrado");
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(problem);
    }

    @ExceptionHandler(ReturnRuleViolationException.class)
    public ResponseEntity<ProblemDetail> handleRuleViolation(ReturnRuleViolationException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, ex.getMessage());
        problem.setTitle("Regla de devolución incumplida");
        problem.setProperty(RULE_PROPERTY, ex.rule().name());
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_CONTENT).body(problem);
    }

    @ExceptionHandler(InvalidReturnRequestException.class)
    public ResponseEntity<ProblemDetail> handleInvalidRequest(InvalidReturnRequestException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setTitle("Solicitud no válida");
        return ResponseEntity.badRequest().body(problem);
    }

    /**
     * Bean Validation ha fallado. Se reutiliza el Problem Details que prepara Spring y se le
     * añade la lista de campos incorrectos ({@code errors}), para que el cliente sepa qué corregir.
     */
    @Override
    protected Mono<ResponseEntity<Object>> handleWebExchangeBindException(
            WebExchangeBindException ex, HttpHeaders headers, HttpStatusCode status, ServerWebExchange exchange) {
        List<String> errors = ex.getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .toList();
        ex.getBody().setTitle("Solicitud no válida");
        ex.getBody().setProperty(ERRORS_PROPERTY, errors);
        return super.handleWebExchangeBindException(ex, headers, status, exchange);
    }
}
