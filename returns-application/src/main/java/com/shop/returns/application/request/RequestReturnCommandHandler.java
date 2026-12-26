package com.shop.returns.application.request;

import com.shop.returns.application.request.validation.ReturnRequestValidator;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.event.ReturnRequested;
import com.shop.returns.domain.exception.OrderNotFoundException;
import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.OrderRepositoryPort;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Caso de uso "solicitar una devolución":
 * <ol>
 *   <li>carga el pedido (si no existe, {@link OrderNotFoundException}: R1);</li>
 *   <li>pasa la cadena de validadores R2–R6, que corta en el primer fallo;</li>
 *   <li>crea la devolución en {@code REQUESTED} con su importe y la guarda;</li>
 *   <li>publica {@link ReturnRequested} (patrón Observer);</li>
 *   <li>devuelve un {@link ReturnView}.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RequestReturnCommandHandler {

    private final OrderRepositoryPort orderRepository;
    private final ReturnRepositoryPort returnRepository;
    /** Spring los inyecta ordenados por su {@code @Order}. */
    private final List<ReturnRequestValidator> validators;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public Mono<ReturnView> handle(RequestReturnCommand command) {
        return orderRepository.findById(command.orderId())
                .switchIfEmpty(Mono.error(() -> new OrderNotFoundException(command.orderId())))
                .flatMap(order -> validate(order, command)
                        .then(Mono.fromCallable(() -> ReturnRequest.request(
                                ReturnId.newId(), order, command.lines(), clock.instant()))))
                .flatMap(returnRepository::save)
                .doOnNext(this::publishReturnRequested)
                .map(ReturnView::from);
    }

    /** Chain of Responsibility: cada validador se ejecuta solo si el anterior ha terminado sin error. */
    private Mono<Void> validate(Order order, RequestReturnCommand command) {
        Mono<Void> chain = Mono.empty();
        for (ReturnRequestValidator validator : validators) {
            chain = chain.then(Mono.defer(() -> validator.validate(order, command)));
        }
        return chain;
    }

    private void publishReturnRequested(ReturnRequest saved) {
        eventPublisher.publishEvent(ReturnRequested.of(saved, clock.instant()));
        log.info("Devolución {} solicitada para el pedido {}", saved.id(), saved.orderId());
    }
}
