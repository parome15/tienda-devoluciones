package com.shop.returns.application.approve;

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
import org.springframework.context.ApplicationEventPublisher;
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
 *   <li>publica {@link ReturnApproved}, solo si se ha guardado;</li>
 *   <li>devuelve un {@link ReturnView}.</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApproveReturnCommandHandler {

    private final ReturnRepositoryPort returnRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public Mono<ReturnView> handle(ApproveReturnCommand command) {
        return returnRepository.findById(command.returnId())
                .switchIfEmpty(Mono.error(() -> new ReturnNotFoundException(command.returnId())))
                .map(ReturnRequest::approve)
                .flatMap(returnRepository::save)
                .doOnNext(this::publishReturnApproved)
                .map(ReturnView::from);
    }

    private void publishReturnApproved(ReturnRequest saved) {
        eventPublisher.publishEvent(ReturnApproved.of(saved, clock.instant()));
        log.info("Devolución {} aprobada", saved.id());
    }
}
