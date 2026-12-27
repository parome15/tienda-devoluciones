package com.shop.returns;

import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * Proveedor de pagos falso para los IT: un servidor HTTP de Reactor Netty en un puerto libre, que
 * responde lo que se le diga (200, 500, 400, lento, un cuerpo raro...) y apunta cada llamada con
 * su {@code Idempotency-Key} y su cuerpo. Así se sabe cuántas veces se ha llamado al proveedor.
 */
final class FakePaymentProvider {

    static final String REFUNDS_PATH = "/simulator/payments/refunds";

    record Call(String idempotencyKey, String body) {
    }

    record Reply(int status, String body, Duration delay) {
    }

    static Reply ok(String refundId) {
        return new Reply(200, "{\"refundId\":\"" + refundId + "\"}", Duration.ZERO);
    }

    static Reply okAfter(String refundId, Duration delay) {
        return new Reply(200, "{\"refundId\":\"" + refundId + "\"}", delay);
    }

    static Reply status(int status) {
        return new Reply(status, "{\"error\":\"stacktrace interno del proveedor\"}", Duration.ZERO);
    }

    static Reply raw(int status, String body) {
        return new Reply(status, body, Duration.ZERO);
    }

    private final Queue<Reply> script = new ConcurrentLinkedQueue<>();
    private final List<Call> calls = new CopyOnWriteArrayList<>();
    private volatile Reply fallback = ok("rf_fake");
    private final DisposableServer server;

    FakePaymentProvider() {
        server = HttpServer.create()
                .host("localhost")
                .port(0)
                .route(routes -> routes.post(REFUNDS_PATH, (request, response) ->
                        request.receive().aggregate().asString().defaultIfEmpty("").flatMap(body -> {
                            calls.add(new Call(request.requestHeaders().get("Idempotency-Key"), body));
                            Reply next = script.poll();
                            Reply reply = next != null ? next : fallback;
                            return Mono.delay(reply.delay())
                                    .then(response.status(reply.status())
                                            .header("Content-Type", "application/json")
                                            .sendString(Mono.just(reply.body()))
                                            .then());
                        })))
                .bindNow();
    }

    void reset() {
        script.clear();
        calls.clear();
        fallback = ok("rf_fake");
    }

    FakePaymentProvider always(Reply reply) {
        fallback = reply;
        return this;
    }

    String baseUrl() {
        return "http://localhost:" + server.port();
    }

    void close() {
        server.disposeNow();
    }

    /** Las llamadas que han llegado con esa clave de idempotencia. */
    List<Call> callsWithKey(String key) {
        return calls.stream().filter(call -> key.equals(call.idempotencyKey())).toList();
    }
}
