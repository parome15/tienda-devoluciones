package com.shop.returns.infrastructure.persistence;

import org.springframework.data.mongodb.repository.ReactiveMongoRepository;
import reactor.core.publisher.Flux;

/** Repositorio de Spring Data. Solo lo usa {@link ReturnRepositoryAdapter}: el resto del código ve el port. */
interface ReturnMongoRepository extends ReactiveMongoRepository<ReturnDocument, String> {

    /** Spring Data genera la consulta a partir del nombre del método: {@code { orderId: ? }}. */
    Flux<ReturnDocument> findByOrderId(String orderId);
}
