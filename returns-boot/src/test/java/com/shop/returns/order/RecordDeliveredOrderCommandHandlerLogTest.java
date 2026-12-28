package com.shop.returns.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.shop.returns.application.order.RecordDeliveredOrderCommand;
import com.shop.returns.application.order.RecordDeliveredOrderCommandHandler;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Spec etapa 4 §3, O3: sobrescribir un pedido que ya existía con otros datos deja un
 * {@code log.warn} con el id. Está en {@code returns-boot} y no en {@code returns-application}
 * porque solo aquí hay Logback en el classpath de test (application solo tiene slf4j-api, y el
 * tester no toca los pom). Es un unitario sin Spring.
 */
@ExtendWith(MockitoExtension.class)
class RecordDeliveredOrderCommandHandlerLogTest {

    private static final OrderId ORDER_ID = new OrderId("order-2001");

    @Mock
    OrderRepositoryPort orderRepository;
    @InjectMocks
    RecordDeliveredOrderCommandHandler handler;

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(RecordDeliveredOrderCommandHandler.class);

    @BeforeEach
    void captureLogs() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void stopCapturingLogs() {
        logger.detachAppender(appender);
    }

    private static Order order(String customerId, Long version) {
        return new Order(ORDER_ID, customerId,
                List.of(new OrderLine(new ProductId("sku-a"), "Algo", "HOME", 1, Money.euros("1.00"))),
                OrderStatus.DELIVERED, Instant.parse("2026-12-27T10:15:30Z"), PaymentMethod.CARD, version);
    }

    private List<ILoggingEvent> warnings() {
        return appender.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
    }

    @Test
    void o3_warns_with_the_order_id_when_an_existing_order_changes() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order("customer-010", 2L)));
        given(orderRepository.save(any())).willAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(handler.handle(new RecordDeliveredOrderCommand(order("customer-011", null)))).verifyComplete();

        assertThat(warnings()).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("order-2001", "se sobrescribe");
            // Sin datos del cliente
            assertThat(event.getFormattedMessage()).doesNotContain("customer-010", "customer-011");
        });
    }

    @Test
    void o2_does_not_warn() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.just(order("customer-010", 2L)));

        StepVerifier.create(handler.handle(new RecordDeliveredOrderCommand(order("customer-010", null)))).verifyComplete();

        assertThat(warnings()).isEmpty();
    }

    @Test
    void o1_does_not_warn() {
        given(orderRepository.findById(ORDER_ID)).willReturn(Mono.empty());
        given(orderRepository.save(any())).willAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        StepVerifier.create(handler.handle(new RecordDeliveredOrderCommand(order("customer-010", null)))).verifyComplete();

        assertThat(warnings()).isEmpty();
    }
}
