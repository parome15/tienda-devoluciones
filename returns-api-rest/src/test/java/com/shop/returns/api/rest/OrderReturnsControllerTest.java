package com.shop.returns.api.rest;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

import com.shop.returns.application.query.ListOrderReturnsQuery;
import com.shop.returns.application.query.ListOrderReturnsQueryHandler;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnLine;
import com.shop.returns.domain.model.ReturnReason;
import com.shop.returns.domain.model.ReturnStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;

/** {@code GET /orders/{id}/returns} en el controlador, con el handler de la consulta como mock. */
@ExtendWith(MockitoExtension.class)
class OrderReturnsControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final OrderId ORDER_ID = new OrderId("order-1001");

    @Mock
    ListOrderReturnsQueryHandler handler;

    WebTestClient client;

    @BeforeEach
    void setUp() {
        client = WebTestClient
                .bindToController(new OrderReturnsController(handler, new ReturnRestMapper()))
                .controllerAdvice(new ApiExceptionHandler())
                .build();
    }

    private static ReturnView view(ReturnStatus status, String rejectionReason, Instant requestedAt) {
        return new ReturnView(ReturnId.newId(), ORDER_ID, status,
                List.of(new ReturnLine(new ProductId("sku-tshirt-m"), 1, ReturnReason.DAMAGED)),
                Money.euros("9.99"), rejectionReason, null, requestedAt);
    }

    @Test
    void lists_returns_of_the_order_in_the_order_given_by_the_query() {
        ReturnView first = view(ReturnStatus.REJECTED, "Producto usado", NOW.minusSeconds(60));
        ReturnView second = view(ReturnStatus.REQUESTED, null, NOW);
        given(handler.handle(new ListOrderReturnsQuery(ORDER_ID))).willReturn(Flux.just(first, second));

        client.get().uri("/orders/{id}/returns", "order-1001").exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].id").isEqualTo(first.id().toString())
                .jsonPath("$[0].status").isEqualTo("REJECTED")
                .jsonPath("$[0].rejectionReason").isEqualTo("Producto usado")
                .jsonPath("$[1].id").isEqualTo(second.id().toString())
                .jsonPath("$[1].status").isEqualTo("REQUESTED")
                .jsonPath("$[1].rejectionReason").doesNotExist();
    }

    @Test
    void order_without_returns_is_200_with_an_empty_list() {
        given(handler.handle(new ListOrderReturnsQuery(new OrderId("order-sin-nada")))).willReturn(Flux.empty());

        client.get().uri("/orders/{id}/returns", "order-sin-nada").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
    }

    @Test
    void blank_order_id_is_200_with_an_empty_list_without_querying() {
        client.get().uri("/orders/{id}/returns", "   ").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);

        then(handler).shouldHaveNoInteractions();
    }
}
