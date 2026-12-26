package com.shop.returns.infrastructure.persistence;

import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.ReturnRepositoryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Adapter de MongoDB para {@link ReturnRepositoryPort}: traduce entre dominio y documento. */
@Component
@RequiredArgsConstructor
public class ReturnRepositoryAdapter implements ReturnRepositoryPort {

    private final ReturnMongoRepository repository;
    private final ReturnDocumentMapper mapper;

    @Override
    public Mono<ReturnRequest> save(ReturnRequest returnRequest) {
        return Mono.fromCallable(() -> mapper.toDocument(returnRequest))
                .flatMap(repository::save)
                .map(mapper::toDomain);
    }

    @Override
    public Flux<ReturnRequest> findByOrderId(OrderId orderId) {
        return repository.findByOrderId(orderId.value()).map(mapper::toDomain);
    }
}
