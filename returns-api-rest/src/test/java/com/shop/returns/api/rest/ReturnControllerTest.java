package com.shop.returns.api.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import com.shop.returns.application.approve.ApproveReturnCommandHandler;
import com.shop.returns.application.query.GetReturnQueryHandler;
import com.shop.returns.application.refund.RefundReturnCommandHandler;
import com.shop.returns.application.reject.RejectReturnCommandHandler;
import com.shop.returns.application.request.RequestReturnCommand;
import com.shop.returns.application.request.RequestReturnCommandHandler;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.exception.OrderNotFoundException;
import com.shop.returns.domain.exception.ReturnRule;
import com.shop.returns.domain.exception.ReturnRuleViolationException;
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
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/**
 * Controlador REST con {@code WebTestClient} en modo {@code bindToController}: solo el
 * controlador, el mapper y el {@code @RestControllerAdvice}, sin arrancar Spring Boot.
 *
 * <p>{@code WebTestClient} viene de {@code spring-test} (scope test en este módulo); no hace
 * falta Spring Boot para el modo {@code bindToController}.
 */
@ExtendWith(MockitoExtension.class)
class ReturnControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final String VALID_LINE = """
            { "productId": "sku-shoes-42", "quantity": 1, "reason": "DAMAGED" }""";

    @Mock
    RequestReturnCommandHandler handler;
    // Desde la etapa 2 el controlador también aprueba, rechaza y consulta; aquí no se usan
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
                        handler, approveHandler, rejectHandler, refundHandler, getReturnHandler, new ReturnRestMapper()))
                .controllerAdvice(new ApiExceptionHandler())
                .build();
    }

    private WebTestClient.ResponseSpec post(String json) {
        return client.post().uri("/returns")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(json)
                .exchange();
    }

    private static String request(String orderId, String linesJson) {
        return """
                { "orderId": %s, "lines": [ %s ] }""".formatted(orderId, linesJson);
    }

    private void givenHandlerAccepts() {
        given(handler.handle(any())).willAnswer(invocation -> {
            RequestReturnCommand command = invocation.getArgument(0);
            return Mono.just(new ReturnView(ReturnId.newId(), command.orderId(), ReturnStatus.REQUESTED,
                    command.lines(), Money.euros("59.9"), null, null, NOW));
        });
    }

    private void expectBadRequest(String json) {
        post(json)
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.title").exists();

        then(handler).shouldHaveNoInteractions();
    }

    // --- 201 ---

    @Test
    void accepted_request_returns_201_with_location_and_body() {
        ReturnId id = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
        given(handler.handle(any())).willReturn(Mono.just(new ReturnView(id, new OrderId("order-1001"),
                ReturnStatus.REQUESTED, List.of(new ReturnLine(new ProductId("sku-shoes-42"), 1, ReturnReason.DAMAGED)),
                Money.euros("59.90"), null, null, NOW)));

        post(request("\"order-1001\"", VALID_LINE))
                .expectStatus().isCreated()
                .expectHeader().location("/returns/" + id)
                .expectBody()
                .jsonPath("$.id").isEqualTo(id.toString())
                .jsonPath("$.orderId").isEqualTo("order-1001")
                .jsonPath("$.status").isEqualTo("REQUESTED")
                .jsonPath("$.lines[0].productId").isEqualTo("sku-shoes-42")
                .jsonPath("$.lines[0].quantity").isEqualTo(1)
                .jsonPath("$.lines[0].reason").isEqualTo("DAMAGED")
                .jsonPath("$.refundAmount.amount").isEqualTo("59.90")
                .jsonPath("$.refundAmount.currency").isEqualTo("EUR")
                .jsonPath("$.requestedAt").isEqualTo("2026-12-26T12:00:00Z")
                .jsonPath("$.rejectionReason").doesNotExist();
    }

    @Test
    void accepts_50_lines_which_is_the_limit() {
        givenHandlerAccepts();
        String lines = IntStream.rangeClosed(1, 50)
                .mapToObj(i -> "{ \"productId\": \"sku-%d\", \"quantity\": 1, \"reason\": \"OTHER\" }".formatted(i))
                .collect(Collectors.joining(","));

        post(request("\"order-1001\"", lines)).expectStatus().isCreated();
    }

    // --- 400 ---

    @Test
    void malformed_json_is_400() {
        expectBadRequest("{ \"orderId\": \"order-1001\", \"lines\": [ ");
    }

    @Test
    void empty_body_is_400() {
        client.post().uri("/returns").contentType(MediaType.APPLICATION_JSON).exchange()
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);

        then(handler).shouldHaveNoInteractions();
    }

    @Test
    void missing_order_id_is_400_with_field_errors() {
        post("{ \"lines\": [ " + VALID_LINE + " ] }")
                .expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(400)
                .jsonPath("$.errors.length()").isEqualTo(1)
                // Sin jsonPath(...).value(lambda): esa sobrecarga necesita Hamcrest, que este módulo no tiene
                .consumeWith(result -> assertThat(new String(result.getResponseBodyContent(), StandardCharsets.UTF_8))
                        .contains("\"errors\":[\"orderId: "));

        then(handler).shouldHaveNoInteractions();
    }

    @Test
    void blank_order_id_is_400() {
        expectBadRequest(request("\"   \"", VALID_LINE));
    }

    @Test
    void missing_lines_is_400() {
        expectBadRequest("{ \"orderId\": \"order-1001\" }");
    }

    @Test
    void empty_lines_is_400() {
        expectBadRequest(request("\"order-1001\"", ""));
    }

    @Test
    void more_than_50_lines_is_400() {
        String lines = IntStream.rangeClosed(1, 51)
                .mapToObj(i -> "{ \"productId\": \"sku-%d\", \"quantity\": 1, \"reason\": \"OTHER\" }".formatted(i))
                .collect(Collectors.joining(","));

        expectBadRequest(request("\"order-1001\"", lines));
    }

    @Test
    void quantity_zero_is_400() {
        expectBadRequest(request("\"order-1001\"",
                "{ \"productId\": \"sku-shoes-42\", \"quantity\": 0, \"reason\": \"DAMAGED\" }"));
    }

    @Test
    void quantity_99_is_accepted_because_it_is_the_maximum() {
        givenHandlerAccepts();

        post(request("\"order-1001\"", "{ \"productId\": \"sku-shoes-42\", \"quantity\": 99, \"reason\": \"DAMAGED\" }"))
                .expectStatus().isCreated();
    }

    @Test
    void quantity_100_is_400() {
        expectBadRequest(request("\"order-1001\"",
                "{ \"productId\": \"sku-shoes-42\", \"quantity\": 100, \"reason\": \"DAMAGED\" }"));
    }

    @Test
    void missing_quantity_is_400() {
        expectBadRequest(request("\"order-1001\"", "{ \"productId\": \"sku-shoes-42\", \"reason\": \"DAMAGED\" }"));
    }

    @Test
    void unknown_reason_is_400() {
        expectBadRequest(request("\"order-1001\"",
                "{ \"productId\": \"sku-shoes-42\", \"quantity\": 1, \"reason\": \"I_CHANGED_MY_MIND\" }"));
    }

    @Test
    void missing_reason_is_400() {
        expectBadRequest(request("\"order-1001\"", "{ \"productId\": \"sku-shoes-42\", \"quantity\": 1 }"));
    }

    @Test
    void repeated_product_is_400() {
        expectBadRequest(request("\"order-1001\"", VALID_LINE + "," + VALID_LINE));
    }

    @Test
    void null_line_is_400() {
        expectBadRequest(request("\"order-1001\"", "null"));
    }

    // --- 404 y 422 ---

    @Test
    void order_not_found_is_404_with_problem_details() {
        given(handler.handle(any())).willReturn(Mono.error(new OrderNotFoundException(new OrderId("order-x"))));

        post(request("\"order-x\"", VALID_LINE))
                .expectStatus().isNotFound()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.detail").isEqualTo("No existe el pedido order-x")
                .jsonPath("$.rule").doesNotExist();
    }

    @Test
    void rule_violation_is_422_with_rule_property() {
        given(handler.handle(any())).willReturn(Mono.error(
                new ReturnRuleViolationException(ReturnRule.RETURN_WINDOW_EXPIRED, "plazo vencido")));

        post(request("\"order-1002\"", VALID_LINE))
                .expectStatus().isEqualTo(422)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                // Sin "type": Spring 7 lo omite cuando es about:blank, que es el valor por defecto de la RFC 9457
                .jsonPath("$.type").doesNotExist()
                .jsonPath("$.title").isEqualTo("Regla de devolución incumplida")
                .jsonPath("$.status").isEqualTo(422)
                .jsonPath("$.detail").isEqualTo("plazo vencido")
                .jsonPath("$.rule").isEqualTo("RETURN_WINDOW_EXPIRED");
    }
}
