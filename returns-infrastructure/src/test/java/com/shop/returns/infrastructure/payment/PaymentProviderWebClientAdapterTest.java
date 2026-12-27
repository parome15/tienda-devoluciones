package com.shop.returns.infrastructure.payment;

import static com.shop.returns.infrastructure.payment.FakePaymentServer.ok;
import static com.shop.returns.infrastructure.payment.FakePaymentServer.raw;
import static com.shop.returns.infrastructure.payment.FakePaymentServer.status;
import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.test.StepVerifier;
import tools.jackson.databind.json.JsonMapper;

/** Spec §5.1 (capa 3): la llamada HTTP al proveedor, contra un servidor falso. Sin reintentos ni traducción. */
class PaymentProviderWebClientAdapterTest {

    private static final ReturnId RETURN_ID = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final OrderId ORDER_ID = new OrderId("order-1001");
    private static final Money AMOUNT = Money.euros("59.90");

    FakePaymentServer server;
    PaymentProviderWebClientAdapter adapter;

    @BeforeEach
    void setUp() {
        server = new FakePaymentServer();
        adapter = new PaymentProviderWebClientAdapter(WebClient.builder().baseUrl(server.baseUrl()).build());
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    void posts_the_refund_with_the_return_id_as_idempotency_key() {
        server.thenReply(ok("rf_123"));

        StepVerifier.create(adapter.refund(RETURN_ID, ORDER_ID, AMOUNT)).expectNext("rf_123").verifyComplete();

        assertThat(server.calls()).singleElement().satisfies(call -> {
            assertThat(call.idempotencyKey()).isEqualTo(RETURN_ID.toString());
            assertThat(call.contentType()).startsWith("application/json");
        });
    }

    @Test
    void body_has_order_amount_as_text_and_currency() {
        server.thenReply(ok("rf_123"));

        StepVerifier.create(adapter.refund(RETURN_ID, ORDER_ID, Money.euros("0.00"))).expectNextCount(1).verifyComplete();

        @SuppressWarnings("unchecked")
        Map<String, Object> body = JsonMapper.builder().build().readValue(server.calls().getFirst().body(), Map.class);
        assertThat(body).containsExactlyInAnyOrderEntriesOf(
                Map.of("orderId", "order-1001", "amount", "0.00", "currency", "EUR"));
    }

    @Test
    void response_without_refund_id_is_an_invalid_response() {
        server.thenReply(raw(200, "{}"));

        StepVerifier.create(adapter.refund(RETURN_ID, ORDER_ID, AMOUNT))
                .expectError(InvalidPaymentProviderResponseException.class)
                .verify();
    }

    @Test
    void server_error_comes_out_as_web_client_response_exception() {
        server.thenReply(status(500));

        StepVerifier.create(adapter.refund(RETURN_ID, ORDER_ID, AMOUNT))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(WebClientResponseException.class,
                                ex -> assertThat(ex.getStatusCode().value()).isEqualTo(500)))
                .verify();
    }

    @Test
    void nothing_is_sent_until_someone_subscribes() {
        adapter.refund(RETURN_ID, ORDER_ID, AMOUNT);

        assertThat(server.calls()).isEmpty();
    }
}
