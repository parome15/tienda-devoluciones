package com.shop.returns.sample;

import com.shop.returns.application.order.RecordDeliveredOrderCommand;
import com.shop.returns.application.order.RecordDeliveredOrderCommandHandler;
import com.shop.returns.domain.model.Money;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.OrderLine;
import com.shop.returns.domain.model.OrderStatus;
import com.shop.returns.domain.model.PaymentMethod;
import com.shop.returns.domain.model.ProductId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Pedidos de ejemplo para probar a mano. <b>Solo en el perfil {@code local}.</b>
 *
 * <ul>
 *   <li>{@code order-1001}: entregado hace 5 días (caso feliz; pedir 4 camisetas da QUANTITY_EXCEEDED).</li>
 *   <li>{@code order-1002}: entregado hace 45 días (RETURN_WINDOW_EXPIRED).</li>
 *   <li>{@code order-1003}: sin entregar (ORDER_NOT_DELIVERED).</li>
 *   <li>{@code order-1004}: entregado hace 2 días, un cepillo de dientes (EXCLUDED_CATEGORY).</li>
 * </ul>
 *
 * <p><b>Por qué hay un {@code subscribe()}:</b> el aviso de Spring de que la aplicación está
 * lista ({@link ApplicationReadyEvent}) llega a un método {@code void}; nadie va a recoger un
 * {@code Mono} que devolvamos. Es la frontera entre el mundo imperativo de Spring y el
 * reactivo, y es el <b>único</b> punto donde nos suscribimos a mano. No se usa {@code .block()}:
 * la carga ocurre en segundo plano, ya con el servidor arrancado, y si falla se registra el error
 * (la aplicación sigue funcionando, solo que sin datos de ejemplo).
 *
 * <p>Los guarda con el mismo caso de uso que los pedidos que llegan por Kafka
 * ({@link RecordDeliveredOrderCommandHandler}), así solo hay una forma de guardar pedidos: si el
 * pedido no existe se crea; si existe igual no se toca, y si existe distinto (por ejemplo, con
 * las fechas de otro día) se sobrescribe con su versión. Por eso se puede arrancar varias veces
 * sin errores de clave duplicada. El número que se registra son los pedidos <b>procesados</b>,
 * se hayan guardado o no.
 *
 * <p><b>Ojo con {@code order-1003}:</b> no está entregado, y aun así se guarda con
 * {@link RecordDeliveredOrderCommandHandler}. Es a propósito: ahora es el único camino para guardar
 * pedidos, y el handler no comprueba el estado (guarda el pedido tal y como le llega). Los pedidos
 * de Kafka siempre llegan entregados porque los crea así {@code OrderDeliveredMapper}.
 */
@Slf4j
@Component
@Profile("local")
@RequiredArgsConstructor
public class SampleOrdersLoader {

    private final RecordDeliveredOrderCommandHandler recordDeliveredOrder;
    private final Clock clock;

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        load().subscribe(
                count -> log.info("Cargados {} pedidos de ejemplo", count),
                error -> log.error("No se han podido cargar los pedidos de ejemplo", error));
    }

    /** La cadena completa de carga, sin suscribirse (así se puede probar con StepVerifier). */
    Mono<Long> load() {
        return Flux.defer(() -> Flux.fromIterable(sampleOrders(clock.instant())))
                .concatMap(order -> recordDeliveredOrder.handle(new RecordDeliveredOrderCommand(order))
                        .thenReturn(order))
                .count();
    }

    static List<Order> sampleOrders(Instant now) {
        return List.of(
                new Order(
                        new OrderId("order-1001"),
                        "customer-001",
                        List.of(
                                line("sku-shoes-42", "Zapatillas de running", "FOOTWEAR", 1, "59.90"),
                                line("sku-tshirt-m", "Camiseta básica", "CLOTHING", 3, "9.99")),
                        OrderStatus.DELIVERED,
                        now.minus(Duration.ofDays(5)),
                        PaymentMethod.CARD,
                        null),
                new Order(
                        new OrderId("order-1002"),
                        "customer-002",
                        List.of(line("sku-jacket-l", "Chaqueta impermeable", "CLOTHING", 1, "89.00")),
                        OrderStatus.DELIVERED,
                        now.minus(Duration.ofDays(45)),
                        PaymentMethod.GIFT_CARD,
                        null),
                new Order(
                        new OrderId("order-1003"),
                        "customer-003",
                        List.of(line("sku-mug", "Taza de cerámica", "HOME", 2, "12.50")),
                        OrderStatus.CREATED,
                        null,
                        PaymentMethod.WALLET,
                        null),
                new Order(
                        new OrderId("order-1004"),
                        "customer-004",
                        List.of(line("sku-toothbrush", "Cepillo de dientes eléctrico", "HYGIENE", 1, "39.95")),
                        OrderStatus.DELIVERED,
                        now.minus(Duration.ofDays(2)),
                        PaymentMethod.CARD,
                        null));
    }

    private static OrderLine line(String productId, String name, String category, int quantity, String unitPrice) {
        return new OrderLine(new ProductId(productId), name, category, quantity, Money.euros(unitPrice));
    }
}
