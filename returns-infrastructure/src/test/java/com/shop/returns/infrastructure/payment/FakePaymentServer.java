package com.shop.returns.infrastructure.payment;

import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * Proveedor de pagos falso para los tests: un servidor HTTP de Reactor Netty en un puerto libre
 * que responde lo que se le diga (200, 500, 400, lento...) y apunta cada llamada que recibe con su
 * {@code Idempotency-Key}, su {@code Content-Type} y su cuerpo.
 */
final class FakePaymentServer implements AutoCloseable {

    record Call(String idempotencyKey, String contentType, String body) {
    }

    record Reply(int status, String body, Duration delay) {
    }

    static Reply ok(String refundId) {
        return new Reply(200, "{\"refundId\":\"" + refundId + "\"}", Duration.ZERO);
    }

    static Reply status(int status) {
        return new Reply(status, "{\"error\":\"internal detail of the provider\"}", Duration.ZERO);
    }

    static Reply raw(int status, String body) {
        return new Reply(status, body, Duration.ZERO);
    }

    static Reply slow(Duration delay) {
        return new Reply(200, "{\"refundId\":\"rf_slow\"}", delay);
    }

    private final Queue<Reply> script = new ConcurrentLinkedQueue<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private volatile Reply fallback = ok("rf_default");
    private final DisposableServer server;

    FakePaymentServer() {
        server = HttpServer.create()
                .host("localhost")
                .port(0)
                .route(routes -> routes.post(PaymentProviderWebClientAdapter.REFUNDS_PATH, (request, response) ->
                        request.receive().aggregate().asString().defaultIfEmpty("").flatMap(body -> {
                            calls.add(new Call(request.requestHeaders().get("Idempotency-Key"),
                                    request.requestHeaders().get("Content-Type"), body));
                            Reply reply = script.poll();
                            Reply chosen = reply != null ? reply : fallback;
                            return Mono.delay(chosen.delay())
                                    .then(response.status(chosen.status())
                                            .header("Content-Type", "application/json")
                                            .sendString(Mono.just(chosen.body()))
                                            .then());
                        })))
                .bindNow();
    }

    /** Las siguientes respuestas, en orden; cuando se acaban, la de {@link #always(Reply)}. */
    FakePaymentServer thenReply(Reply... replies) {
        script.addAll(List.of(replies));
        return this;
    }

    FakePaymentServer always(Reply reply) {
        fallback = reply;
        return this;
    }

    String baseUrl() {
        return "http://localhost:" + server.port();
    }

    List<Call> calls() {
        return List.copyOf(calls);
    }

    @Override
    public void close() {
        server.disposeNow();
    }
}
