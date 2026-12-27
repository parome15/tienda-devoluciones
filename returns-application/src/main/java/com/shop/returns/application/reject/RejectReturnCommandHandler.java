package com.shop.returns.application.reject;

import com.shop.returns.application.event.ReturnEventPublisher;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.event.ReturnRejected;
import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.exception.InvalidReturnTransitionException;
import com.shop.returns.domain.exception.ReturnNotFoundException;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Caso de uso "rechazar una devolución" (lado de comandos):
 * <ol>
 *   <li>carga la devolución (si no existe, {@link ReturnNotFoundException}: A1);</li>
 *   <li>pide al dominio la transición {@code REQUESTED → REJECTED} con el motivo
 *       (si no se puede, {@link InvalidReturnTransitionException}: A2);</li>
 *   <li>la guarda con la versión leída (si otro la ha cambiado entre medias,
 *       {@link ConcurrentReturnUpdateException}: A3);</li>
 *   <li>publica {@link ReturnRejected}, solo si se ha guardado (encadenado, sin bloquear);</li>
 *   <li>devuelve un {@link ReturnView}.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RejectReturnCommandHandler {

    private final ReturnRepositoryPort returnRepository;
    private final ReturnEventPublisher eventPublisher;
    private final Clock clock;

    public Mono<ReturnView> handle(RejectReturnCommand command) {
        return returnRepository.findById(command.returnId())
                .switchIfEmpty(Mono.error(() -> new ReturnNotFoundException(command.returnId())))
                .map(returnRequest -> returnRequest.reject(command.reason()))
                .flatMap(returnRepository::save)
                .flatMap(this::publishReturnRejected)
                .map(ReturnView::from);
    }

    /** El motivo no va al log: es texto libre y podría llevar datos personales del cliente. */
    private Mono<ReturnRequest> publishReturnRejected(ReturnRequest saved) {
        return eventPublisher.publish(ReturnRejected.of(saved, clock.instant()))
                .doOnSuccess(ignored -> log.info("Devolución {} rechazada", saved.id()))
                .thenReturn(saved);
    }
}
