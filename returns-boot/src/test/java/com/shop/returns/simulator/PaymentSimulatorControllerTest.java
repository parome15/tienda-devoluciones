package com.shop.returns.simulator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * Spec §7.1: el simulador del proveedor de pagos, con {@code WebTestClient} en modo
 * {@code bindToController} (sin Spring Boot). Idempotencia, falta de clave y modos de fallo.
 */
class PaymentSimulatorControllerTest {

    private static final String BODY = "{ \"orderId\": \"order-1001\", \"amount\": \"59.90\", \"currency\": \"EUR\" }";
    private static final Duration SLOW_DELAY = Duration.ofMillis(300);

    private static PaymentSimulatorController simulator(FailureMode mode) {
        return new PaymentSimulatorController(new PaymentSimulatorProperties(true, mode, SLOW_DELAY));
    }

    private static WebTestClient clientFor(PaymentSimulatorController simulator) {
        return WebTestClient.bindToController(simulator).configureClient().responseTimeout(Duration.ofSeconds(5)).build();
    }

    private static WebTestClient.ResponseSpec pay(WebTestClient client, String key) {
        WebTestClient.RequestBodySpec request = client.post().uri("/simulator/payments/refunds")
                .contentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return request.bodyValue(BODY).exchange();
    }

    private static String refundIdOf(WebTestClient client, String key) {
        return pay(client, key)
                .expectStatus().isOk()
                .expectBody(PaymentSimulatorController.RefundResponse.class)
                .returnResult().getResponseBody().refundId();
    }

    @Test
    void new_key_pays_and_returns_a_refund_id() {
        WebTestClient client = clientFor(simulator(FailureMode.NONE));

        String refundId = refundIdOf(client, UUID.randomUUID().toString());

        assertThat(refundId).startsWith("rf_");
        assertThat(UUID.fromString(refundId.substring(3))).isNotNull();
    }

    /** F5: la misma clave devuelve el mismo refundId (no se paga otra vez). */
    @Test
    void repeated_key_returns_the_same_refund_id() {
        WebTestClient client = clientFor(simulator(FailureMode.NONE));
        String key = UUID.randomUUID().toString();

        String first = refundIdOf(client, key);
        String second = refundIdOf(client, key);

        assertThat(second).isEqualTo(first);
    }

    @Test
    void different_keys_return_different_refund_ids() {
        WebTestClient client = clientFor(simulator(FailureMode.NONE));

        assertThat(refundIdOf(client, UUID.randomUUID().toString()))
                .isNotEqualTo(refundIdOf(client, UUID.randomUUID().toString()));
    }

    /** Muchas llamadas a la vez con la misma clave: todas reciben el mismo refundId (se paga una vez). */
    @Test
    void concurrent_calls_with_the_same_key_pay_once() {
        PaymentSimulatorController simulator = simulator(FailureMode.NONE);
        String key = UUID.randomUUID().toString();
        PaymentSimulatorController.RefundRequest request =
                new PaymentSimulatorController.RefundRequest("order-1001", "59.90", "EUR");
        List<String> refundIds = new CopyOnWriteArrayList<>();

        StepVerifier.create(Flux.range(0, 50)
                        .parallel(8).runOn(Schedulers.parallel())
                        .flatMap(i -> simulator.refund(key, request))
                        .doOnNext(response -> refundIds.add(response.getBody().refundId()))
                        .sequential())
                .expectNextCount(50)
                .verifyComplete();

        assertThat(refundIds).hasSize(50).containsOnly(refundIds.getFirst());
    }

    @Test
    void without_idempotency_key_is_400() {
        pay(clientFor(simulator(FailureMode.NONE)), null).expectStatus().isBadRequest();
    }

    @Test
    void blank_idempotency_key_is_400() {
        pay(clientFor(simulator(FailureMode.NONE)), "   ").expectStatus().isBadRequest();
    }

    @Test
    void error_mode_responds_500() {
        pay(clientFor(simulator(FailureMode.ERROR)), UUID.randomUUID().toString())
                .expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    /** En modo ERROR no se paga: al volver a NONE, la misma clave paga por primera vez. */
    @Test
    void error_mode_does_not_store_the_key() {
        PaymentSimulatorController simulator = simulator(FailureMode.ERROR);
        WebTestClient client = clientFor(simulator);
        String key = UUID.randomUUID().toString();
        pay(client, key).expectStatus().is5xxServerError();

        client.put().uri("/simulator/payments/failure-mode").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"mode\": \"NONE\" }").exchange().expectStatus().isOk();

        assertThat(refundIdOf(client, key)).startsWith("rf_");
    }

    @Test
    void slow_mode_answers_after_the_slow_delay() {
        WebTestClient client = clientFor(simulator(FailureMode.SLOW));
        long start = System.nanoTime();

        String refundId = refundIdOf(client, UUID.randomUUID().toString());

        assertThat(refundId).startsWith("rf_");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(SLOW_DELAY);
    }

    @Test
    void failure_mode_can_be_changed_without_restarting() {
        WebTestClient client = clientFor(simulator(FailureMode.NONE));

        client.put().uri("/simulator/payments/failure-mode").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ \"mode\": \"ERROR\" }").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.mode").isEqualTo("ERROR");

        pay(client, UUID.randomUUID().toString()).expectStatus().isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @Test
    void changing_the_failure_mode_without_mode_is_400() {
        clientFor(simulator(FailureMode.NONE)).put().uri("/simulator/payments/failure-mode")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{ }").exchange()
                .expectStatus().isBadRequest();
    }

    /** §7.1: como mucho 10 000 claves; con más, 503. Las que ya tiene siguen respondiendo. */
    @Test
    void with_10000_keys_a_new_key_is_503_and_a_known_key_still_works() {
        PaymentSimulatorController simulator = simulator(FailureMode.NONE);
        PaymentSimulatorController.RefundRequest request =
                new PaymentSimulatorController.RefundRequest("order-1001", "1.00", "EUR");

        StepVerifier.create(Flux.range(0, PaymentSimulatorController.MAX_KEYS)
                        .concatMap(i -> simulator.refund("key-" + i, request))
                        .filter(response -> response.getStatusCode().is2xxSuccessful())
                        .count())
                .expectNext((long) PaymentSimulatorController.MAX_KEYS)
                .verifyComplete();

        StepVerifier.create(simulator.refund("key-new", request))
                .assertNext(response -> assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE))
                .verifyComplete();
        StepVerifier.create(simulator.refund("key-0", request))
                .assertNext(response -> assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK))
                .verifyComplete();
    }

    @Test
    void slow_delay_zero_or_negative_is_not_allowed() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new PaymentSimulatorProperties(true, FailureMode.SLOW, Duration.ZERO));
    }
}
