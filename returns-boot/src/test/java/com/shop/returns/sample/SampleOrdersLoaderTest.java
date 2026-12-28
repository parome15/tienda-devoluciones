package com.shop.returns.sample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.times;

import com.shop.returns.application.order.RecordDeliveredOrderCommandHandler;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.port.OrderRepositoryPort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Pedidos de ejemplo del perfil local (§7 de la spec): fechas relativas a hoy y upsert. */
@ExtendWith(MockitoExtension.class)
class SampleOrdersLoaderTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    @Mock
    OrderRepositoryPort orderRepository;

    @Captor
    ArgumentCaptor<Order> savedCaptor;

    SampleOrdersLoader loader;

    @BeforeEach
    void setUp() {
        loader = new SampleOrdersLoader(
                new RecordDeliveredOrderCommandHandler(orderRepository), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void givenSaveReturnsWhatItReceives() {
        given(orderRepository.save(any())).willAnswer(invocation -> Mono.just(invocation.getArgument(0)));
    }

    @Test
    void loads_the_four_sample_orders_with_dates_relative_to_today() {
        givenSaveReturnsWhatItReceives();
        given(orderRepository.findById(any())).willReturn(Mono.empty());

        StepVerifier.create(loader.load()).expectNext(4L).verifyComplete();

        then(orderRepository).should(times(4)).save(savedCaptor.capture());
        Map<String, Order> saved = savedCaptor.getAllValues().stream()
                .collect(Collectors.toMap(order -> order.id().value(), Function.identity()));
        assertThat(saved).containsOnlyKeys("order-1001", "order-1002", "order-1003", "order-1004");
        assertThat(saved.get("order-1001").deliveredAt()).isEqualTo(NOW.minus(Duration.ofDays(5)));
        assertThat(saved.get("order-1001").lines()).hasSize(2);
        assertThat(saved.get("order-1002").deliveredAt()).isEqualTo(NOW.minus(Duration.ofDays(45)));
        assertThat(saved.get("order-1003").status()).isEqualTo(OrderStatus.CREATED);
        assertThat(saved.get("order-1004").lines().getFirst().category()).isEqualTo("HYGIENE");
        assertThat(saved.values()).allSatisfy(order -> assertThat(order.version()).isNull());
    }

    @Test
    void reuses_the_version_of_an_existing_order_so_it_can_start_twice() {
        givenSaveReturnsWhatItReceives();
        Order existing = SampleOrdersLoader.sampleOrders(NOW.minus(Duration.ofDays(1))).getFirst().withVersion(7L);
        given(orderRepository.findById(any())).willReturn(Mono.empty());
        given(orderRepository.findById(new OrderId("order-1001"))).willReturn(Mono.just(existing));

        StepVerifier.create(loader.load()).expectNext(4L).verifyComplete();

        then(orderRepository).should(times(4)).save(savedCaptor.capture());
        List<Order> saved = savedCaptor.getAllValues();
        Order order1001 = saved.stream().filter(o -> o.id().value().equals("order-1001")).findFirst().orElseThrow();
        assertThat(order1001.version()).isEqualTo(7L);
        // Se sobrescribe con las fechas de hoy, no con las del pedido guardado
        assertThat(order1001.deliveredAt()).isEqualTo(NOW.minus(Duration.ofDays(5)));
    }

    @Test
    void propagates_a_save_error() {
        given(orderRepository.findById(any())).willReturn(Mono.empty());
        given(orderRepository.save(any())).willReturn(Mono.error(new IllegalStateException("Mongo caído")));

        StepVerifier.create(loader.load()).expectError(IllegalStateException.class).verify();
    }
}
