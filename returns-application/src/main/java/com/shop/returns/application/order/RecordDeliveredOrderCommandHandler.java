package com.shop.returns.application.order;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.port.OrderRepositoryPort;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Caso de uso "registrar un pedido entregado" (lado de comandos). Es <b>idempotente</b>: Kafka
 * entrega <i>al menos una vez</i>, así que el mismo pedido puede llegar varias veces y el
 * resultado tiene que ser el mismo.
 *
 * <ol>
 *   <li><b>O1</b>: si el pedido no existe, lo guarda (versión {@code null}: lo crea).</li>
 *   <li><b>O2</b>: si existe y es igual (sin contar la versión), <b>no guarda nada</b>: es un
 *       mensaje repetido y así ni se toca la base de datos ni sube la versión.</li>
 *   <li><b>O3</b>: si existe y es distinto, lo sobrescribe con la versión guardada
 *       (<i>upsert</i>, gana el último) y avisa con {@code log.warn}, porque un pedido entregado
 *       no debería cambiar.</li>
 *   <li><b>O4</b>: si otro lo guarda entre que lo leemos y lo guardamos, el bloqueo optimista
 *       falla y el error <b>se propaga</b>: quien llama decide si reintenta (al reintentar se
 *       vuelve a leer y se aplica O2 u O3).</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RecordDeliveredOrderCommandHandler {

    private final OrderRepositoryPort orderRepository;

    public Mono<Void> handle(RecordDeliveredOrderCommand command) {
        Order incoming = command.order();
        // Mono.defer: la lectura se hace al suscribirse, así un reintento vuelve a leer (O4).
        // El Optional separa "no existe" de lo que devuelva save, para que un save vacío en O3
        // no acabe en la rama de crear.
        return Mono.defer(() -> orderRepository.findById(incoming.id())
                        .map(Optional::of)
                        .defaultIfEmpty(Optional.empty())
                        .flatMap(existing -> existing
                                .map(found -> updateIfChanged(found, incoming))
                                .orElseGet(() -> create(incoming))))
                .then();
    }

    private Mono<Order> create(Order incoming) {
        return orderRepository.save(incoming.withVersion(null))
                .doOnSuccess(saved -> log.info("Pedido {} registrado", incoming.id()));
    }

    private Mono<Order> updateIfChanged(Order existing, Order incoming) {
        if (sameData(existing, incoming)) {
            log.debug("Pedido {} repetido: no se guarda", incoming.id());
            return Mono.just(existing);
        }
        log.warn("El pedido {} ya existía con otros datos: se sobrescribe (un pedido entregado no debería cambiar)",
                incoming.id());
        return orderRepository.save(incoming.withVersion(existing.version()));
    }

    /** Igual en todo menos en la versión (O2). */
    private static boolean sameData(Order existing, Order incoming) {
        return existing.withVersion(null).equals(incoming.withVersion(null));
    }
}
