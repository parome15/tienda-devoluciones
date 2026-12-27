package com.shop.returns.api.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import com.shop.returns.application.approve.ApproveReturnCommandHandler;
import com.shop.returns.application.query.GetReturnQuery;
import com.shop.returns.application.query.GetReturnQueryHandler;
import com.shop.returns.application.refund.RefundReturnCommand;
import com.shop.returns.application.refund.RefundReturnCommandHandler;
import com.shop.returns.application.reject.RejectReturnCommandHandler;
import com.shop.returns.application.request.RequestReturnCommandHandler;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.RefundReceipt;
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
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

/**
 * Spec §6: {@code POST /returns/{id}/refund} en el controlador, con {@code WebTestClient} en modo
 * {@code bindToController}. El handler es un mock: aquí se prueba el contrato HTTP y los errores.
 */
@ExtendWith(MockitoExtension.class)
class ReturnRefundControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-27T10:15:30Z");
    private static final ReturnId RETURN_ID = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final String PROVIDER_SECRET = "https://payments.internal:8443 api-key=sk_live_123";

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

    private static ReturnView view(ReturnStatus status, RefundReceipt receipt) {
        return new ReturnView(RETURN_ID, new OrderId("order-1001"), status,
                List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.90"), null, receipt, NOW.minusSeconds(3600));
    }

    private WebTestClient.ResponseSpec refund(String id) {
        return client.post().uri("/returns/{id}/refund", id).exchange();
    }

    private static String bodyOf(byte[] content) {
        return new String(content, StandardCharsets.UTF_8);
    }

    @Test
    void refund_returns_200_with_the_refunded_return_and_its_receipt() {
        given(refundHandler.handle(new RefundReturnCommand(RETURN_ID))).willReturn(Mono.just(
                view(ReturnStatus.REFUNDED, new RefundReceipt(PaymentMethod.CARD, "rf_abc", NOW))));

        refund(RETURN_ID.toString())
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.id").isEqualTo(RETURN_ID.toString())
                .jsonPath("$.status").isEqualTo("REFUNDED")
                .jsonPath("$.refundAmount.amount").isEqualTo("59.90")
                .jsonPath("$.refund.method").isEqualTo("CARD")
                .jsonPath("$.refund.reference").isEqualTo("rf_abc")
                .jsonPath("$.refund.refundedAt").isEqualTo("2026-12-27T10:15:30Z")
                .jsonPath("$.rejectionReason").doesNotExist();
    }

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void every_payment_method_is_part_of_the_contract(PaymentMethod method) {
        given(refundHandler.handle(any())).willReturn(Mono.just(
                view(ReturnStatus.REFUNDED, new RefundReceipt(method, method + "-x", NOW))));

        refund(RETURN_ID.toString())
                .expectStatus().isOk()
                .expectBody().jsonPath("$.refund.method").isEqualTo(method.name());
    }

    /** {@code refund} es opcional: solo sale si la devolución está reembolsada. */
    @Test
    void return_not_refunded_has_no_refund_field() {
        given(getReturnHandler.handle(new GetReturnQuery(RETURN_ID))).willReturn(Mono.just(view(ReturnStatus.APPROVED, null)));

        client.get().uri("/returns/{id}", RETURN_ID.toString()).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("APPROVED")
                .jsonPath("$.refund").doesNotExist();
    }

    @Test
    void refund_with_an_id_that_is_not_a_uuid_is_400() {
        refund("no-es-un-uuid")
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(400);

        then(refundHandler).shouldHaveNoInteractions();
    }

    @Test
    void refund_of_a_missing_return_is_404() {
        given(refundHandler.handle(any())).willReturn(Mono.error(new ReturnNotFoundException(RETURN_ID)));

        refund(RETURN_ID.toString())
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Devolución no encontrada")
                .jsonPath("$.detail").isEqualTo("No existe la devolución " + RETURN_ID);
    }

    @ParameterizedTest
    @EnumSource(value = ReturnStatus.class, names = {"REQUESTED", "REJECTED", "REFUNDED"})
    void refund_of_a_return_not_approved_is_409_invalid_transition_with_current_status(ReturnStatus current) {
        given(refundHandler.handle(any())).willReturn(Mono.error(
                new InvalidReturnTransitionException(RETURN_ID, current, ReturnStatus.REFUNDED)));

        refund(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(409)
                .jsonPath("$.conflict").isEqualTo("INVALID_TRANSITION")
                .jsonPath("$.currentStatus").isEqualTo(current.name())
                .jsonPath("$.detail").isEqualTo(
                        "La devolución " + RETURN_ID + " está en " + current + " y no se puede pasar a REFUNDED");
    }

    @Test
    void refund_with_a_version_conflict_is_409_version_conflict() {
        given(refundHandler.handle(any())).willReturn(Mono.error(
                new ConcurrentReturnUpdateException(RETURN_ID, new IllegalStateException("versión"))));

        refund(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody()
                .jsonPath("$.conflict").isEqualTo("VERSION_CONFLICT")
                .jsonPath("$.currentStatus").doesNotExist();
    }

    /** F6: 503 con Problem Details, sin el mensaje interno ni la causa del proveedor. */
    @Test
    void provider_unavailable_is_503_without_the_internal_message() {
        PaymentProviderUnavailableException unavailable = new PaymentProviderUnavailableException(RETURN_ID,
                WebClientResponseException.create(500, "Internal Server Error " + PROVIDER_SECRET, null,
                        PROVIDER_SECRET.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        given(refundHandler.handle(any())).willReturn(Mono.error(unavailable));

        refund(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.title").isEqualTo("Proveedor de pagos no disponible")
                .jsonPath("$.detail").isEqualTo("No se ha podido hacer el reembolso porque el proveedor de pagos "
                        + "no está disponible. La devolución sigue aprobada: inténtalo de nuevo más tarde.")
                .consumeWith(result -> assertThat(bodyOf(result.getResponseBodyContent()))
                        .doesNotContain(PROVIDER_SECRET)
                        .doesNotContain("sk_live_123")
                        .doesNotContain(unavailable.getMessage())
                        .doesNotContain("WebClientResponseException"));
    }

    /** §3: el pedido de la devolución no está → fallo interno, 500 genérico. */
    @Test
    void missing_order_is_500_generic() {
        given(refundHandler.handle(any())).willReturn(Mono.error(
                new IllegalStateException("No existe el pedido order-x de la devolución " + RETURN_ID)));

        refund(RETURN_ID.toString())
                .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Error interno")
                .consumeWith(result -> assertThat(bodyOf(result.getResponseBodyContent())).doesNotContain("order-x"));
    }
}
