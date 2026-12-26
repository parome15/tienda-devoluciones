package com.shop.returns.application.query;

import static com.shop.returns.application.request.TestData.ORDER_ID;
import static com.shop.returns.application.request.TestData.storedReturn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.model.ReturnStatus;
import com.shop.returns.domain.port.ReturnQueryPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Las dos consultas (lado de lectura de CQRS). Solo reciben un {@link ReturnQueryPort}, que no
 * tiene {@code save}: ya el constructor demuestra que no pueden escribir.
 */
@ExtendWith(MockitoExtension.class)
class ReturnQueryHandlersTest {

    @Mock
    ReturnQueryPort returnQuery;

    GetReturnQueryHandler getHandler;
    ListOrderReturnsQueryHandler listHandler;

    @BeforeEach
    void setUp() {
        getHandler = new GetReturnQueryHandler(returnQuery);
        listHandler = new ListOrderReturnsQueryHandler(returnQuery);
    }

    // --- GetReturnQuery ---

    @Test
    void get_returns_the_view_of_the_return() {
        ReturnRequest stored = storedReturn(ReturnStatus.REQUESTED);
        given(returnQuery.findById(stored.id())).willReturn(Mono.just(stored));

        StepVerifier.create(getHandler.handle(new GetReturnQuery(stored.id())))
                .expectNext(ReturnView.from(stored))
                .verifyComplete();
    }

    @Test
    void get_of_a_rejected_return_includes_the_reason() {
        ReturnRequest stored = storedReturn(ReturnStatus.REJECTED);
        given(returnQuery.findById(stored.id())).willReturn(Mono.just(stored));

        StepVerifier.create(getHandler.handle(new GetReturnQuery(stored.id())))
                .assertNext(view -> {
                    assertThat(view.status()).isEqualTo(ReturnStatus.REJECTED);
                    assertThat(view.rejectionReason()).isEqualTo("Producto usado");
                })
                .verifyComplete();
    }

    @Test
    void get_of_a_missing_return_fails_with_return_not_found() {
        ReturnId id = ReturnId.newId();
        given(returnQuery.findById(id)).willReturn(Mono.empty());

        StepVerifier.create(getHandler.handle(new GetReturnQuery(id)))
                .expectErrorSatisfies(error -> assertThat(error)
                        .isInstanceOfSatisfying(ReturnNotFoundException.class,
                                ex -> assertThat(ex.returnId()).isEqualTo(id)))
                .verify();
    }

    // --- ListOrderReturnsQuery ---

    @Test
    void list_returns_the_views_in_the_order_given_by_the_port() {
        ReturnRequest first = storedReturn(ReturnStatus.REJECTED);
        ReturnRequest second = storedReturn(ReturnStatus.APPROVED);
        given(returnQuery.findByOrderId(ORDER_ID)).willReturn(Flux.just(first, second));

        StepVerifier.create(listHandler.handle(new ListOrderReturnsQuery(ORDER_ID)))
                .expectNext(ReturnView.from(first), ReturnView.from(second))
                .verifyComplete();
    }

    @Test
    void list_of_an_order_without_returns_is_empty() {
        OrderId orderId = new OrderId("order-sin-devoluciones");
        given(returnQuery.findByOrderId(orderId)).willReturn(Flux.empty());

        StepVerifier.create(listHandler.handle(new ListOrderReturnsQuery(orderId)))
                .verifyComplete();
    }
}
