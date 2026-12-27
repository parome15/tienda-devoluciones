package com.shop.returns.api.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import com.shop.returns.application.approve.ApproveReturnCommand;
import com.shop.returns.application.approve.ApproveReturnCommandHandler;
import com.shop.returns.application.query.GetReturnQuery;
import com.shop.returns.application.query.GetReturnQueryHandler;
import com.shop.returns.application.reject.RejectReturnCommand;
import com.shop.returns.application.refund.RefundReturnCommandHandler;
import com.shop.returns.application.reject.RejectReturnCommandHandler;
import com.shop.returns.application.request.RequestReturnCommandHandler;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnStatus;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.ErrorResponse;
import reactor.core.publisher.Mono;

/**
 * Etapa 2 en el controlador: aprobar, rechazar y consultar una devolución, con
 * {@code WebTestClient} en modo {@code bindToController} (sin Spring Boot). Los handlers son
 * mocks: aquí se prueba la parte HTTP (contrato, 400, y el mapeo de 404, 409 y 500).
 */
@ExtendWith(MockitoExtension.class)
class ReturnDecisionControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final ReturnId RETURN_ID = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final String SECRET = "mongodb://admin:s3cr3t@10.0.0.7:27017";

    @Mock
    RequestReturnCommandHandler requestHandler;
    @Mock
    ApproveReturnCommandHandler approveHandler;
    @Mock
    RejectReturnCommandHandler rejectHandler;
    @Mock
    RefundReturnCommandHandler refundHandler;
    @Mock
    GetReturnQueryHandler getReturnHandler;

    @Captor
    ArgumentCaptor<RejectReturnCommand> rejectCaptor;

    WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient
                .bindToController(new ReturnController(
                        requestHandler, approveHandler, rejectHandler, refundHandler, getReturnHandler,
                        new ReturnRestMapper()))
                .controllerAdvice(new ApiExceptionHandler())
                .build();
    }

    // --- datos y peticiones ---

    private static ReturnView view(ReturnStatus status, String rejectionReason) {
        return new ReturnView(RETURN_ID, new OrderId("order-1001"), status,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.90"), rejectionReason, null, NOW);
    }

    private WebTestClient.ResponseSpec approve(String id) {
        return client.post().uri("/returns/{id}/approve", id).exchange();
    }

    private WebTestClient.ResponseSpec reject(String id, String json) {
        return client.post().uri("/returns/{id}/reject", id)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(json)
                .exchange();
    }

    /** El JSON del motivo: el texto va tal cual, así que las secuencias {@code \\uXXXX} las interpreta Jackson. */
    private static String reasonJson(String reasonAsJsonText) {
        return "{ \"reason\": \"" + reasonAsJsonText + "\" }";
    }

    /** El handler de rechazo devuelve la devolución rechazada con el motivo que le llega. */
    private void givenRejectAccepts() {
        given(rejectHandler.handle(any())).willAnswer(invocation -> {
            RejectReturnCommand command = invocation.getArgument(0);
            return Mono.just(view(ReturnStatus.REJECTED, command.reason().strip()));
        });
    }

    private static String bodyOf(byte[] content) {
        return new String(content, StandardCharsets.UTF_8);
    }

    // --- aprobar ---

    @Test
    void approve_returns_200_with_the_approved_return() {
        given(approveHandler.handle(new ApproveReturnCommand(RETURN_ID)))
                .willReturn(Mono.just(view(ReturnStatus.APPROVED, null)));

        approve(RETURN_ID.toString())
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.id").isEqualTo(RETURN_ID.toString())
                .jsonPath("$.orderId").isEqualTo("order-1001")
                .jsonPath("$.status").isEqualTo("APPROVED")
                .jsonPath("$.refundAmount.amount").isEqualTo("59.90")
                .jsonPath("$.requestedAt").isEqualTo("2026-12-26T12:00:00Z")
                .jsonPath("$.rejectionReason").doesNotExist();
    }

    /** §9: un UUID con mayúsculas es el mismo UUID. */
    @Test
    void approve_accepts_an_uppercase_uuid_as_the_same_id() {
        given(approveHandler.handle(new ApproveReturnCommand(RETURN_ID)))
                .willReturn(Mono.just(view(ReturnStatus.APPROVED, null)));

        approve(RETURN_ID.toString().toUpperCase())
                .expectStatus().isOk()
                .expectBody().jsonPath("$.id").isEqualTo(RETURN_ID.toString());
    }

    @Test
    void approve_with_an_id_that_is_not_a_uuid_is_400() {
        approve("no-es-un-uuid")
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(400);

        then(approveHandler).shouldHaveNoInteractions();
    }

    @Test
    void approve_of_a_missing_return_is_404() {
        given(approveHandler.handle(any())).willReturn(Mono.error(new ReturnNotFoundException(RETURN_ID)));

        approve(RETURN_ID.toString())
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.title").isEqualTo("Devolución no encontrada")
                .jsonPath("$.detail").isEqualTo("No existe la devolución " + RETURN_ID)
                .jsonPath("$.conflict").doesNotExist();
    }

    @Test
    void approve_of_an_approved_return_is_409_invalid_transition_with_current_status() {
        given(approveHandler.handle(any())).willReturn(Mono.error(
                new InvalidReturnTransitionException(RETURN_ID, ReturnStatus.APPROVED, ReturnStatus.APPROVED)));

        approve(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(409)
                .jsonPath("$.title").isEqualTo("Transición de estado no permitida")
                .jsonPath("$.detail").isEqualTo(
                        "La devolución " + RETURN_ID + " está en APPROVED y no se puede pasar a APPROVED")
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo("APPROVED");
    }

    @Test
    void approve_with_a_version_conflict_is_409_version_conflict_without_current_status() {
        given(approveHandler.handle(any())).willReturn(Mono.error(new ConcurrentReturnUpdateException(
                RETURN_ID, new IllegalStateException("versión cambiada"))));

        approve(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(409)
                .jsonPath("$.title").isEqualTo("Conflicto de versión")
                .jsonPath("$.detail").isEqualTo(
                        "Otra petición ha modificado la devolución " + RETURN_ID + "; vuelve a consultarla")
                .jsonPath("$.conflict").isEqualTo("VERSION_CONFLICT")
                .jsonPath("$.currentStatus").doesNotExist();
    }

    // --- 500 genérico ---

    @Test
    void unexpected_error_is_500_without_the_internal_message() {
        given(approveHandler.handle(any())).willReturn(Mono.error(
                new IllegalStateException("No se puede conectar a " + SECRET)));

        approve(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(500)
                .jsonPath("$.title").isEqualTo("Error interno")
                .jsonPath("$.detail").isEqualTo("Se ha producido un error inesperado. Inténtalo de nuevo más tarde.")
                .consumeWith(result -> assertThat(bodyOf(result.getResponseBodyContent()))
                        .doesNotContain(SECRET)
                        .doesNotContain("s3cr3t")
                        .doesNotContain("IllegalStateException"));
    }

    /** Un handler que lanza la excepción (en vez de devolver un Mono.error) también acaba en el 500 genérico. */
    @Test
    void unexpected_error_thrown_by_the_handler_is_500_too() {
        given(getReturnHandler.handle(any())).willThrow(new NullPointerException("campo interno x es null"));

        client.get().uri("/returns/{id}", RETURN_ID.toString()).exchange()
                .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Error interno")
                .consumeWith(result -> assertThat(bodyOf(result.getResponseBodyContent()))
                        .doesNotContain("campo interno"));
    }

    /** Una excepción que ya sabe su código HTTP ({@link ErrorResponse}) no se convierte en 500. */
    @Test
    void exception_that_knows_its_http_status_keeps_it() {
        given(approveHandler.handle(any())).willReturn(Mono.error(new TeapotException()));

        approve(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.I_AM_A_TEAPOT)
                .expectBody()
                .jsonPath("$.status").isEqualTo(418)
                .jsonPath("$.title").isEqualTo("Soy una tetera");
    }

    /** No es de Spring ni del dominio: implementa {@link ErrorResponse} como lo haría una librería. */
    static class TeapotException extends RuntimeException implements ErrorResponse {

        private final ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.I_AM_A_TEAPOT, "tetera");

        TeapotException() {
            super("tetera");
            body.setTitle("Soy una tetera");
        }

        @Override
        public HttpStatusCode getStatusCode() {
            return HttpStatus.I_AM_A_TEAPOT;
        }

        @Override
        public HttpHeaders getHeaders() {
            return HttpHeaders.EMPTY;
        }

        @Override
        public ProblemDetail getBody() {
            return body;
        }
    }

    // --- rechazar: 200 ---

    @Test
    void reject_returns_200_with_the_reason() {
        givenRejectAccepts();

        reject(RETURN_ID.toString(), reasonJson("El producto se ha usado"))
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(RETURN_ID.toString())
                .jsonPath("$.status").isEqualTo("REJECTED")
                .jsonPath("$.rejectionReason").isEqualTo("El producto se ha usado");

        then(rejectHandler).should().handle(rejectCaptor.capture());
        assertThat(rejectCaptor.getValue().returnId()).isEqualTo(RETURN_ID);
        assertThat(rejectCaptor.getValue().reason()).isEqualTo("El producto se ha usado");
    }

    @Test
    void reject_with_a_reason_of_500_characters_is_200() {
        givenRejectAccepts();
        String reason = "a".repeat(500);

        reject(RETURN_ID.toString(), reasonJson(reason))
                .expectStatus().isOk()
                .expectBody().jsonPath("$.rejectionReason").isEqualTo(reason);
    }

    @Test
    void reject_with_a_reason_of_one_character_is_200() {
        givenRejectAccepts();

        reject(RETURN_ID.toString(), reasonJson("x")).expectStatus().isOk();
    }

    @Test
    void reject_with_line_breaks_in_the_reason_is_200() {
        givenRejectAccepts();

        reject(RETURN_ID.toString(), reasonJson("Primera línea\\nSegunda línea\\r\\nTercera"))
                .expectStatus().isOk()
                .expectBody().jsonPath("$.rejectionReason").isEqualTo("Primera línea\nSegunda línea\r\nTercera");
    }

    // --- rechazar: 400 ---

    private void expectRejectBadRequest(String json) {
        reject(RETURN_ID.toString(), json)
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.title").exists();

        then(rejectHandler).shouldHaveNoInteractions();
    }

    @Test
    void reject_with_a_reason_of_501_characters_is_400() {
        expectRejectBadRequest(reasonJson("a".repeat(501)));
    }

    @Test
    void reject_without_reason_is_400() {
        expectRejectBadRequest("{ }");
    }

    @Test
    void reject_with_null_reason_is_400() {
        expectRejectBadRequest("{ \"reason\": null }");
    }

    @Test
    void reject_with_empty_reason_is_400() {
        expectRejectBadRequest(reasonJson(""));
    }

    @Test
    void reject_with_a_reason_of_only_spaces_is_400() {
        expectRejectBadRequest(reasonJson("   "));
    }

    @Test
    void reject_with_a_reason_of_tabs_and_line_breaks_is_400() {
        expectRejectBadRequest(reasonJson("\\t\\n\\r "));
    }

    /**
     * U+2003 (espacio eme) y U+001C–U+001F (separadores) pasan el {@code \S} del contrato, pero
     * {@code isBlank()} los ve como espacio: el mapper los para con un 400 antes de llegar al
     * dominio (que daría un 500). El {@code detail} demuestra que es el mapper quien responde.
     */
    @ParameterizedTest
    @ValueSource(strings = {"\\u2003", "\\u2003\\u2003\\u2003", "\\u001C", "\\u001F", " \\u2003\\u001C "})
    void reject_with_a_reason_of_only_unicode_spaces_is_400_not_500(String reasonAsJsonText) {
        reject(RETURN_ID.toString(), reasonJson(reasonAsJsonText))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.title").isEqualTo("Solicitud no válida")
                .jsonPath("$.detail").isEqualTo("El motivo del rechazo no puede estar en blanco");

        then(rejectHandler).shouldHaveNoInteractions();
    }

    /**
     * Aclaración §2.1: los no separables (U+00A0, U+202F, U+2007) y los de ancho cero (U+200B,
     * U+FEFF) también son "en blanco": 400 del mapper, no 200 ni 500.
     */
    @ParameterizedTest
    @ValueSource(strings = {"\\u00A0", "\\u00A0\\u00A0", "\\u202F", "\\u2007", "\\u200B", "\\uFEFF",
            " \\u00A0\\u202F\\u2007\\u200B\\uFEFF "})
    void reject_with_a_reason_of_only_non_breaking_or_zero_width_spaces_is_400(String reasonAsJsonText) {
        reject(RETURN_ID.toString(), reasonJson(reasonAsJsonText))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.title").isEqualTo("Solicitud no válida")
                .jsonPath("$.detail").isEqualTo("El motivo del rechazo no puede estar en blanco");

        then(rejectHandler).shouldHaveNoInteractions();
    }

    @Test
    void reject_without_body_is_400() {
        client.post().uri("/returns/{id}/reject", RETURN_ID.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);

        then(rejectHandler).shouldHaveNoInteractions();
    }

    @Test
    void reject_with_malformed_json_is_400() {
        expectRejectBadRequest("{ \"reason\": ");
    }

    @Test
    void reject_with_an_id_that_is_not_a_uuid_is_400() {
        reject("1234", reasonJson("El producto se ha usado"))
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);

        then(rejectHandler).shouldHaveNoInteractions();
    }

    // --- rechazar: 404 y 409 ---

    @Test
    void reject_of_a_missing_return_is_404() {
        given(rejectHandler.handle(any())).willReturn(Mono.error(new ReturnNotFoundException(RETURN_ID)));

        reject(RETURN_ID.toString(), reasonJson("El producto se ha usado"))
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.title").isEqualTo("Devolución no encontrada");
    }

    @Test
    void reject_of_an_approved_return_is_409_with_current_status_approved() {
        given(rejectHandler.handle(any())).willReturn(Mono.error(
                new InvalidReturnTransitionException(RETURN_ID, ReturnStatus.APPROVED, ReturnStatus.REJECTED)));

        reject(RETURN_ID.toString(), reasonJson("El producto se ha usado"))
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody()
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo("APPROVED")
                .jsonPath("$.detail").isEqualTo(
                        "La devolución " + RETURN_ID + " está en APPROVED y no se puede pasar a REJECTED");
    }

    @Test
    void reject_with_a_version_conflict_is_409_version_conflict() {
        given(rejectHandler.handle(any())).willReturn(Mono.error(new ConcurrentReturnUpdateException(
                RETURN_ID, new IllegalStateException("versión cambiada"))));

        reject(RETURN_ID.toString(), reasonJson("El producto se ha usado"))
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody().jsonPath("$.conflict").isEqualTo("VERSION_CONFLICT");
    }

    // --- consultar ---

    @Test
    void get_returns_200_with_the_return() {
        given(getReturnHandler.handle(new GetReturnQuery(RETURN_ID)))
                .willReturn(Mono.just(view(ReturnStatus.REQUESTED, null)));

        client.get().uri("/returns/{id}", RETURN_ID.toString()).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(RETURN_ID.toString())
                .jsonPath("$.status").isEqualTo("REQUESTED")
                .jsonPath("$.lines[0].productId").isEqualTo("sku-shoes-42")
                .jsonPath("$.rejectionReason").doesNotExist();
    }

    @Test
    void get_of_a_rejected_return_includes_the_reason() {
        given(getReturnHandler.handle(new GetReturnQuery(RETURN_ID)))
                .willReturn(Mono.just(view(ReturnStatus.REJECTED, "El producto se ha usado")));

        client.get().uri("/returns/{id}", RETURN_ID.toString()).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("REJECTED")
                .jsonPath("$.rejectionReason").isEqualTo("El producto se ha usado");
    }

    @Test
    void get_of_a_missing_return_is_404() {
        given(getReturnHandler.handle(any())).willReturn(Mono.error(new ReturnNotFoundException(RETURN_ID)));

        client.get().uri("/returns/{id}", RETURN_ID.toString()).exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.title").isEqualTo("Devolución no encontrada");
    }

    @Test
    void get_with_an_id_that_is_not_a_uuid_is_400() {
        client.get().uri("/returns/{id}", "abc").exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);

        then(getReturnHandler).shouldHaveNoInteractions();
    }
}
