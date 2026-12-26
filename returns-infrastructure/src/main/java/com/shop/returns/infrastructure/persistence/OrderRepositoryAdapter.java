package com.shop.returns.infrastructure.persistence;

import com.shop.returns.domain.model.Order;
import com.shop.returns.domain.model.OrderId;
import com.shop.returns.domain.port.OrderRepositoryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/** Adapter de MongoDB para {@link OrderRepositoryPort}: traduce entre dominio y documento. */
@Component
@RequiredArgsConstructor
public class OrderRepositoryAdapter implements OrderRepositoryPort {

    private final OrderMongoRepository repository;
    private final OrderDocumentMapper mapper;

    @Override
    public Mono<Order> findById(OrderId id) {
        return repository.findById(id.value()).map(mapper::toDomain);
    }

    @Override
    public Mono<Order> save(Order order) {
        return Mono.fromCallable(() -> mapper.toDocument(order))
                .flatMap(repository::save)
                .map(mapper::toDomain);
    }
}
