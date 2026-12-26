package com.shop.returns.infrastructure.persistence;

import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.model.ReturnId;
import com.shop.returns.domain.model.ReturnRequest;
import com.shop.returns.domain.port.ReturnQueryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Adapter de MongoDB para {@link ReturnQueryPort} (lado de lectura). Lee la misma colección
 * {@code returns} que {@link ReturnRepositoryAdapter}: es un CQRS "ligero", con los casos de
 * uso y los ports separados pero el mismo almacén.
 */
@Component
@RequiredArgsConstructor
public class ReturnQueryAdapter implements ReturnQueryPort {

    private final ReturnMongoRepository repository;
    private final ReturnDocumentMapper mapper;

    @Override
    public Mono<ReturnRequest> findById(ReturnId id) {
        return repository.findById(id.toString()).map(mapper::toDomain);
    }

    /** La ordenación la hace MongoDB, no Java: {@code sort({ requestedAt: 1, _id: 1 })}. */
    @Override
    public Flux<ReturnRequest> findByOrderId(OrderId orderId) {
        return repository.findByOrderIdOrderByRequestedAtAscIdAsc(orderId.value()).map(mapper::toDomain);
    }
}
