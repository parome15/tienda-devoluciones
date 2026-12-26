package com.shop.returns.infrastructure.persistence;

import com.shop.returns.domain.exception.ConcurrentReturnUpdateException;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Adapter de MongoDB para {@link ReturnRepositoryPort} (lado de comandos): traduce entre
 * dominio y documento.
 */
@Component
@RequiredArgsConstructor
public class ReturnRepositoryAdapter implements ReturnRepositoryPort {

    private final ReturnMongoRepository repository;
    private final ReturnDocumentMapper mapper;

    /**
     * Spring Data usa el campo {@code @Version}: si la versión guardada ya no es la que
     * leímos, lanza {@link OptimisticLockingFailureException}. Aquí se traduce a la excepción
     * de dominio {@link ConcurrentReturnUpdateException}, conservando la original como causa.
     */
    @Override
    public Mono<ReturnRequest> save(ReturnRequest returnRequest) {
        return Mono.fromCallable(() -> mapper.toDocument(returnRequest))
                .flatMap(repository::save)
                .map(mapper::toDomain)
                .onErrorMap(OptimisticLockingFailureException.class,
                        ex -> new ConcurrentReturnUpdateException(returnRequest.id(), ex));
    }

    @Override
    public Mono<ReturnRequest> findById(ReturnId id) {
        return repository.findById(id.toString()).map(mapper::toDomain);
    }

    @Override
    public Flux<ReturnRequest> findByOrderId(OrderId orderId) {
        return repository.findByOrderId(orderId.value()).map(mapper::toDomain);
    }
}
