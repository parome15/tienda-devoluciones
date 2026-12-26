package com.shop.returns.infrastructure.persistence;

import org.springframework.data.mongodb.repository.ReactiveMongoRepository;
import reactor.core.publisher.Flux;

/**
 * Repositorio de Spring Data. Solo lo usan {@link ReturnRepositoryAdapter} y
 * {@link ReturnQueryAdapter}: el resto del código ve los ports.
 */
interface ReturnMongoRepository extends ReactiveMongoRepository<ReturnDocument, String> {

    /** Spring Data genera la consulta a partir del nombre del método: {@code { orderId: ? }}. */
    Flux<ReturnDocument> findByOrderId(String orderId);

    /**
     * Igual, pero ordenadas por MongoDB: {@code requestedAt} ascendente y, si empatan, por
     * {@code id} (que en MongoDB es {@code _id}).
     */
    Flux<ReturnDocument> findByOrderIdOrderByRequestedAtAscIdAsc(String orderId);
}
