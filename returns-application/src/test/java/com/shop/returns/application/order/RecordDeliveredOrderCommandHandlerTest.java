package com.shop.returns.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import com.shop.returns.domain.port.OrderRepositoryPort;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Spec etapa 4 §3: registrar un pedido entregado (O1–O4), idempotente. */
@ExtendWith(MockitoExtension.class)
class RecordDeliveredOrderCommandHandlerTest {

    private static final OrderId ORDER_ID = new OrderId("order-2001");
    private static final Instant DELIVERED_AT = Instant.parse("2026-12-27T10:15:30Z");

    @Mock
    OrderRepositoryPort orderRepository;

    @InjectMocks
    RecordDeliveredOrderCommandHandler handler;

    @Captor
    ArgumentCaptor<Order> savedCaptor;

    /** El conflicto de versión de Spring Data (O4); aquí no hay spring-tx, basta con un error cualquiera. */
    static final class VersionConflict extends RuntimeException {
        VersionConflict() {
            super("conflicto de versión");
        }
    }

    private static Order order(String unitPrice, Long version) {
        return new Order(ORDER_ID, "customer-010",
                List.of(new OrderLine(new ProductId("sku-shoes-42"), "Zapatillas de running", "FOOTWEAR", 1,
                        Money.euros(unitPrice))),
                OrderStatus.DELIVERED, DELIVERED_AT, PaymentMethod.CARD, version);
    }

    private static RecordDeliveredOrderCommand command(Order order) {
        return new RecordDeliveredOrderCommand(order);
    }

    @Test
    void o1_creates_the_order_with_null_version_when_it_does_not_exist() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.empty());
        given(orderRepository.save(any())).willAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        // Aunque el pedido que llega traiga una versión, al crear se guarda con null
        StepVerifier.create(handler.handle(command(order("59.90", 99L)))).verifyComplete();

        then(orderRepository).should().save(savedCaptor.capture());
        assertThat(savedCaptor.getValue()).isEqualTo(order("59.90", null));
    }

    @Test
    void o2_does_not_save_when_the_existing_order_has_the_same_data() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order("59.90", 3L)));

        StepVerifier.create(handler.handle(command(order("59.90", null)))).verifyComplete();

        then(orderRepository).should(never()).save(any());
    }

    @Test
    void o2_treats_the_same_amount_with_another_scale_as_the_same_order() {
        // 59.9 y 59.90 son el mismo Money: no es un cambio
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order("59.90", 3L)));

        StepVerifier.create(handler.handle(command(order("59.9", null)))).verifyComplete();

        then(orderRepository).should(never()).save(any());
    }

    @Test
    void o3_overwrites_a_different_order_with_the_stored_version() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order("59.90", 3L)));
        given(orderRepository.save(any())).willAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(handler.handle(command(order("49.90", null)))).verifyComplete();

        then(orderRepository).should().save(savedCaptor.capture());
        assertThat(savedCaptor.getValue()).isEqualTo(order("49.90", 3L));
    }

    @Test
    void o3_completes_even_if_save_returns_empty_and_does_not_create_again() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order("59.90", 3L)));
        given(orderRepository.save(any())).willReturn(Mono.empty());

        StepVerifier.create(handler.handle(command(order("49.90", null)))).verifyComplete();

        then(orderRepository).should(times(1)).save(savedCaptor.capture());
        assertThat(savedCaptor.getValue().version()).isEqualTo(3L);
    }

    @Test
    void o4_propagates_the_version_conflict() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order("59.90", 3L)));
        given(orderRepository.save(any())).willReturn(Mono.error(new VersionConflict()));

        StepVerifier.create(handler.handle(command(order("49.90", null))))
                .verifyError(VersionConflict.class);
    }

    @Test
    void o4_a_retry_reads_again_and_applies_o2_if_the_other_writer_saved_the_same_data() {
        // 1.ª lectura: el pedido viejo; save falla porque otro lo ha guardado mientras tanto.
        // 2.ª lectura (al reintentar): ya está igual que el que llega, así que no se guarda.
        given(orderRepository.findById(ORDER_ID))
                .willReturn(Mono.just(order("59.90", 3L)), Mono.just(order("49.90", 4L)));
        given(orderRepository.save(any())).willReturn(Mono.error(new VersionConflict()));

        StepVerifier.create(handler.handle(command(order("49.90", null))).retry(1)).verifyComplete();

        then(orderRepository).should(times(2)).findById(ORDER_ID);
        then(orderRepository).should(times(1)).save(any());
    }

    @Test
    void a_concurrent_creation_is_reread_on_retry_and_ends_as_o2() {
        // O1 a la vez en dos sitios: el insert falla (clave duplicada) y al reintentar ya existe igual
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.empty(), Mono.just(order("59.90", 0L)));
        given(orderRepository.save(any())).willReturn(Mono.error(new IllegalStateException("clave duplicada")));

        StepVerifier.create(handler.handle(command(order("59.90", null))).retry(1)).verifyComplete();

        then(orderRepository).should(times(1)).save(any());
    }

    @Test
    void propagates_a_read_error() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.error(new IllegalStateException("Mongo caído")));

        StepVerifier.create(handler.handle(command(order("59.90", null)))).verifyError(IllegalStateException.class);
    }

    @Test
    void does_not_touch_the_repository_until_subscribed() {
        handler.handle(command(order("59.90", null)));

        then(orderRepository).shouldHaveNoInteractions();
    }

    @Test
    void the_command_requires_an_order() {
        assertThatNullPointerException().isThrownBy(() -> new RecordDeliveredOrderCommand(null));
    }
}
