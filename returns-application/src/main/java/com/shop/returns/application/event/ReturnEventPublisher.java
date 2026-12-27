package com.shop.returns.application.event;

import com.shop.returns.domain.event.ReturnEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Publica los eventos de dominio (patrón Observer) sin bloquear el hilo de Netty.
 *
 * <p>{@link ApplicationEventPublisher#publishEvent(Object)} llama a los listeners en el mismo
 * hilo, y uno de ellos envía el evento a Kafka, que <b>puede bloquear</b> (por ejemplo, si el
 * broker no responde). Por eso la llamada se hace dentro de {@code Mono.fromRunnable(...)} y en
 * {@link Schedulers#boundedElastic()}, el planificador de Reactor pensado para trabajo bloqueante.
 *
 * <p>Devuelve un {@code Mono<Void>} que hay que <b>encadenar</b> (por ejemplo, con
 * {@code thenReturn}) después del {@code save}: si nadie se suscribe, el evento no se publica.
 */
@Component
@RequiredArgsConstructor
public class ReturnEventPublisher {

    private final ApplicationEventPublisher applicationEventPublisher;

    public Mono<Void> publish(ReturnEvent event) {
        return Mono.fromRunnable(() -> applicationEventPublisher.publishEvent(event))
                .subscribeOn(Schedulers.boundedElastic())
                .then();
    }
}
