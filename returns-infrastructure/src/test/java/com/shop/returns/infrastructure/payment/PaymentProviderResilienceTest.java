package com.shop.returns.infrastructure.payment;

import static com.shop.returns.infrastructure.payment.FakePaymentServer.ok;
import static com.shop.returns.infrastructure.payment.FakePaymentServer.raw;
import static com.shop.returns.infrastructure.payment.FakePaymentServer.slow;
import static com.shop.returns.infrastructure.payment.FakePaymentServer.status;
import static org.assertj.core.api.Assertions.assertThat;

import com.shop.returns.domain.exception.PaymentProviderUnavailableException;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.port.PaymentProviderPort;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Spec §5.1 (capa 2) y §8 "Resiliencia": reintento → circuit breaker → timeout por intento, contra
 * un proveedor falso de verdad (HTTP), con tiempos cortos. Se cuenta cuántas llamadas le llegan.
 */
class PaymentProviderResilienceTest {

    private static final ReturnId RETURN_ID = ReturnId.of("3f0c8a52-6d0b-4c6e-9a4e-2f1b7f5d9a10");
    private static final OrderId ORDER_ID = new OrderId("order-1001");
    private static final Money AMOUNT = Money.euros("59.90");
    private static final Duration TIMEOUT = Duration.ofMillis(300);

    FakePaymentServer server;

    @BeforeEach
    void setUp() {
        server = new FakePaymentServer();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private static PaymentProviderProperties properties(String baseUrl, Duration openWait) {
        return new PaymentProviderProperties(baseUrl, TIMEOUT,
                new PaymentProviderProperties.Retry(3, Duration.ofMillis(20)),
                new PaymentProviderProperties.CircuitBreaker(10, 5, 50, openWait));
    }

    private static PaymentProviderResilienceDecorator clientFor(String baseUrl, Duration openWait) {
        PaymentProviderPort http = new PaymentProviderWebClientAdapter(WebClient.builder().baseUrl(baseUrl).build());
        return new PaymentProviderResilienceDecorator(http, properties(baseUrl, openWait));
    }

    private PaymentProviderResilienceDecorator client() {
        return clientFor(server.baseUrl(), Duration.ofMinutes(1));
    }

    private static void expectUnavailableCausedBy(Mono<String> call, Class<? extends Throwable> cause) {
        StepVerifier.create(call)
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(PaymentProviderUnavailableException.class, ex -> {
                            assertThat(ex.returnId()).isEqualTo(RETURN_ID);
                            assertThat(ex.getCause()).isInstanceOf(cause);
                        }))
                .verify(Duration.ofSeconds(10));
    }

    @Test
    void a_500_then_a_200_succeeds_after_retrying_with_the_same_key() {
        server.thenReply(status(500), ok("rf_ok"));

        StepVerifier.create(client().refund(RETURN_ID, ORDER_ID, AMOUNT)).expectNext("rf_ok").verifyComplete();

        assertThat(server.calls()).hasSize(2)
                .allSatisfy(call -> assertThat(call.idempotencyKey()).isEqualTo(RETURN_ID.toString()));
    }

    @Test
    void always_failing_with_5xx_is_unavailable_after_3_attempts() {
        server.always(status(503));

        expectUnavailableCausedBy(client().refund(RETURN_ID, ORDER_ID, AMOUNT), WebClientResponseException.class);

        assertThat(server.calls()).hasSize(3);
    }

    @Test
    void always_slow_times_out_on_each_attempt_and_is_unavailable_after_3_attempts() {
        server.always(slow(Duration.ofSeconds(2)));

        expectUnavailableCausedBy(client().refund(RETURN_ID, ORDER_ID, AMOUNT), TimeoutException.class);

        assertThat(server.calls()).hasSize(3)
                .allSatisfy(call -> assertThat(call.idempotencyKey()).isEqualTo(RETURN_ID.toString()));
    }

    /** El timeout es por intento: un intento lento y otro rápido acaba bien. */
    @Test
    void a_slow_attempt_then_a_fast_one_succeeds() {
        server.thenReply(slow(Duration.ofSeconds(2)), ok("rf_fast"));

        StepVerifier.create(client().refund(RETURN_ID, ORDER_ID, AMOUNT)).expectNext("rf_fast").verifyComplete();

        assertThat(server.calls()).hasSize(2);
    }

    @Test
    void a_400_is_not_retried_and_is_unavailable() {
        server.always(status(400));

        expectUnavailableCausedBy(client().refund(RETURN_ID, ORDER_ID, AMOUNT), WebClientResponseException.BadRequest.class);

        assertThat(server.calls()).hasSize(1);
    }

    @Test
    void a_404_is_not_retried_either() {
        server.always(status(404));

        expectUnavailableCausedBy(client().refund(RETURN_ID, ORDER_ID, AMOUNT), WebClientResponseException.class);

        assertThat(server.calls()).hasSize(1);
    }

    /** §9: 200 con un cuerpo que no es JSON → no se reintenta y es "no disponible". */
    @Test
    void a_200_that_is_not_json_is_unavailable_without_retrying() {
        server.always(raw(200, "<html>hola</html>"));

        StepVerifier.create(client().refund(RETURN_ID, ORDER_ID, AMOUNT))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOf(PaymentProviderUnavailableException.class)
                        .hasCauseInstanceOf(Exception.class))
                .verify(Duration.ofSeconds(10));

        assertThat(server.calls()).hasSize(1);
    }

    @Test
    void a_200_without_refund_id_is_unavailable_without_retrying() {
        server.always(raw(200, "{\"other\":\"x\"}"));

        expectUnavailableCausedBy(client().refund(RETURN_ID, ORDER_ID, AMOUNT),
                InvalidPaymentProviderResponseException.class);

        assertThat(server.calls()).hasSize(1);
    }

    /** §9: el 200 con un refundId vacío pasa por aquí tal cual; lo rechaza después RefundReceipt (aplicación). */
    @Test
    void a_200_with_an_empty_refund_id_is_passed_through() {
        server.always(ok(""));

        StepVerifier.create(client().refund(RETURN_ID, ORDER_ID, AMOUNT)).expectNext("").verifyComplete();
    }

    @Test
    void connection_refused_is_retried_and_unavailable() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        expectUnavailableCausedBy(clientFor("http://localhost:" + closedPort, Duration.ofMinutes(1))
                .refund(RETURN_ID, ORDER_ID, AMOUNT), WebClientRequestException.class);
    }

    /**
     * Cada intento cuenta para el circuito: 2 reembolsos que fallan son 5 intentos (3 + 2; al
     * quinto fallo el circuito se abre y el sexto ya no se permite). La siguiente llamada falla
     * con {@link CallNotPermittedException} sin llegar al servidor.
     */
    @Test
    void after_enough_failures_the_circuit_opens_and_the_next_call_does_not_reach_the_server() {
        server.always(status(500));
        PaymentProviderResilienceDecorator client = client();
        expectUnavailableCausedBy(client.refund(RETURN_ID, ORDER_ID, AMOUNT), WebClientResponseException.class);
        expectUnavailableCausedBy(client.refund(RETURN_ID, ORDER_ID, AMOUNT), CallNotPermittedException.class);
        assertThat(client.circuitBreaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsWhenOpened = server.calls().size();

        server.always(ok("rf_ok"));
        expectUnavailableCausedBy(client.refund(RETURN_ID, ORDER_ID, AMOUNT), CallNotPermittedException.class);

        assertThat(callsWhenOpened).isEqualTo(5);
        assertThat(server.calls()).hasSize(callsWhenOpened);
    }

    /** Pasado el tiempo abierto, el circuito deja probar (HALF_OPEN) y, si el proveedor ha vuelto, funciona. */
    @Test
    void after_the_open_wait_the_circuit_lets_calls_through_again() {
        server.always(status(500));
        PaymentProviderResilienceDecorator client = clientFor(server.baseUrl(), Duration.ofMillis(200));
        expectUnavailableCausedBy(client.refund(RETURN_ID, ORDER_ID, AMOUNT), WebClientResponseException.class);
        expectUnavailableCausedBy(client.refund(RETURN_ID, ORDER_ID, AMOUNT), CallNotPermittedException.class);
        server.always(ok("rf_back"));

        StepVerifier.create(Mono.delay(Duration.ofMillis(400))
                        .then(client.refund(RETURN_ID, ORDER_ID, AMOUNT)))
                .expectNext("rf_back")
                .verifyComplete();
    }
}
