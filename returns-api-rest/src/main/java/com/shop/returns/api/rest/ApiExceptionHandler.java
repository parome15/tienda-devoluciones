package com.shop.returns.api.rest;

import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.exception.OrderNotFoundException;
import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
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
 * {@code ServerWebInputException} (JSON mal formado, un enum desconocido, un id que no es un
 * UUID...), los dos 400; una ruta que no existe (404), un método no permitido (405), etc.
 * Aquí se añaden los errores propios:
 * <ul>
 *   <li>{@link OrderNotFoundException} y {@link ReturnNotFoundException} → 404;</li>
 *   <li>{@link ReturnRuleViolationException} → 422 con la propiedad {@code rule};</li>
 *   <li>{@link InvalidReturnRequestException} (producto repetido, motivo de rechazo en blanco) → 400;</li>
 *   <li>{@link InvalidReturnTransitionException} → 409 con {@code conflict: INVALID_TRANSITION}
 *       y {@code currentStatus};</li>
 *   <li>{@link ConcurrentReturnUpdateException} → 409 con {@code conflict: VERSION_CONFLICT};</li>
 *   <li>{@link PaymentProviderUnavailableException} → 503 "Proveedor de pagos no disponible",
 *       sin el mensaje interno;</li>
 *   <li>cualquier otra excepción → 500 "Error interno", sin el mensaje interno.</li>
 * </ul>
 */
@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    static final String RULE_PROPERTY = "rule";
    static final String ERRORS_PROPERTY = "errors";
    static final String CONFLICT_PROPERTY = "conflict";
    static final String CURRENT_STATUS_PROPERTY = "currentStatus";
    static final String INVALID_TRANSITION = "INVALID_TRANSITION";
    static final String VERSION_CONFLICT = "VERSION_CONFLICT";
    static final String PAYMENT_PROVIDER_UNAVAILABLE_TITLE = "Proveedor de pagos no disponible";
    static final String PAYMENT_PROVIDER_UNAVAILABLE_DETAIL =
            "No se ha podido hacer el reembolso porque el proveedor de pagos no está disponible. "
                    + "La devolución sigue aprobada: inténtalo de nuevo más tarde.";
    static final String INTERNAL_ERROR_DETAIL =
            "Se ha producido un error inesperado. Inténtalo de nuevo más tarde.";

    @ExceptionHandler(OrderNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleOrderNotFound(OrderNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Pedido no encontrado");
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(problem);
    }

    @ExceptionHandler(ReturnNotFoundException.class)
    public ResponseEntity<ProblemDetail> handleReturnNotFound(ReturnNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setTitle("Devolución no encontrada");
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

    /** A2: la devolución no está en un estado desde el que se pueda hacer el cambio pedido. */
    @ExceptionHandler(InvalidReturnTransitionException.class)
    public ResponseEntity<ProblemDetail> handleInvalidTransition(InvalidReturnTransitionException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("Transición de estado no permitida");
        problem.setProperty(CONFLICT_PROPERTY, INVALID_TRANSITION);
        problem.setProperty(CURRENT_STATUS_PROPERTY, ex.currentStatus().name());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem);
    }

    /** A3: otra petición ha guardado la devolución a la vez (bloqueo optimista). No se reintenta. */
    @ExceptionHandler(ConcurrentReturnUpdateException.class)
    public ResponseEntity<ProblemDetail> handleConcurrentUpdate(ConcurrentReturnUpdateException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setTitle("Conflicto de versión");
        problem.setProperty(CONFLICT_PROPERTY, VERSION_CONFLICT);
        return ResponseEntity.status(HttpStatus.CONFLICT).body(problem);
    }

    /**
     * F6: el proveedor de pagos no está disponible. Al cliente se le dice que reintente más tarde,
     * <b>sin</b> el mensaje interno ni la causa (podrían revelar detalles del proveedor); eso queda
     * en el log, con la traza, para investigarlo.
     */
    @ExceptionHandler(PaymentProviderUnavailableException.class)
    public ResponseEntity<ProblemDetail> handlePaymentProviderUnavailable(PaymentProviderUnavailableException ex) {
        log.warn("Proveedor de pagos no disponible para la devolución {}", ex.returnId(), ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, PAYMENT_PROVIDER_UNAVAILABLE_DETAIL);
        problem.setTitle(PAYMENT_PROVIDER_UNAVAILABLE_TITLE);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(problem);
    }

    /**
     * Red de seguridad para lo que no está previsto: 500 con un mensaje genérico. El mensaje
     * de la excepción no se manda al cliente (podría revelar detalles de la implementación);
     * se deja en el log, con la traza, para poder investigarlo.
     *
     * <p>No tapa los errores que ya trata {@link ResponseEntityExceptionHandler}: Spring elige
     * el {@code @ExceptionHandler} cuyo tipo está más cerca de la excepción en la jerarquía, así
     * que {@code ResponseStatusException}, {@code ServerWebInputException},
     * {@code WebExchangeBindException}... van a sus métodos y este solo recibe el resto. Aun así,
     * si llega aquí alguna otra excepción de Spring que ya sabe su código HTTP
     * ({@link ErrorResponse}), se responde con ese código y su Problem Details, no con un 500.
     * Si ese código es 5xx, también se deja en el log con la traza: es un fallo del servidor.
     */
    @ExceptionHandler(Exception.class)
    public Mono<ResponseEntity<Object>> handleUnexpected(Exception ex, ServerWebExchange exchange) {
        if (ex instanceof ErrorResponse errorResponse) {
            if (errorResponse.getStatusCode().is5xxServerError()) {
                log.error("Error {} en {} {}", errorResponse.getStatusCode().value(),
                        exchange.getRequest().getMethod(), exchange.getRequest().getPath(), ex);
            }
            return handleExceptionInternal(
                    ex, null, errorResponse.getHeaders(), errorResponse.getStatusCode(), exchange);
        }
        log.error("Error inesperado en {} {}",
                exchange.getRequest().getMethod(), exchange.getRequest().getPath(), ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, INTERNAL_ERROR_DETAIL);
        problem.setTitle("Error interno");
        return Mono.just(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(problem));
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
