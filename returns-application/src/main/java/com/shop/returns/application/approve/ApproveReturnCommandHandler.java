package com.shop.returns.application.approve;

import com.shop.returns.application.event.ReturnEventPublisher;
import com.shop.returns.application.view.ReturnView;
import com.shop.returns.domain.event.ReturnApproved;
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
 * Caso de uso "aprobar una devolución" (lado de comandos):
 * <ol>
 *   <li>carga la devolución (si no existe, {@link ReturnNotFoundException}: A1);</li>
 *   <li>pide al dominio la transición {@code REQUESTED → APPROVED}
 *       (si no se puede, {@link InvalidReturnTransitionException}: A2);</li>
 *   <li>la guarda con la versión leída (si otro la ha cambiado entre medias,
 *       {@link ConcurrentReturnUpdateException}: A3);</li>
 *   <li>publica {@link ReturnApproved}, solo si se ha guardado (encadenado, sin bloquear);</li>
 *   <li>devuelve un {@link ReturnView}.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApproveReturnCommandHandler {

    private final ReturnRepositoryPort returnRepository;
    private final ReturnEventPublisher eventPublisher;
    private final Clock clock;

    public Mono<ReturnView> handle(ApproveReturnCommand command) {
        return returnRepository.findById(command.returnId())
                .switchIfEmpty(Mono.error(() -> new ReturnNotFoundException(command.returnId())))
                .map(ReturnRequest::approve)
                .flatMap(returnRepository::save)
                .flatMap(this::publishReturnApproved)
                .map(ReturnView::from);
    }

    private Mono<ReturnRequest> publishReturnApproved(ReturnRequest saved) {
        return eventPublisher.publish(ReturnApproved.of(saved, clock.instant()))
                .doOnSuccess(ignored -> log.info("Devolución {} aprobada", saved.id()))
                .thenReturn(saved);
    }
}
