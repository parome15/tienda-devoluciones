package com.shop.returns.infrastructure.persistence;

import org.springframework.data.mongodb.repository.ReactiveMongoRepository;

/** Repositorio de Spring Data. Solo lo usa {@link OrderRepositoryAdapter}: el resto del código ve el port. */
interface OrderMongoRepository extends ReactiveMongoRepository<OrderDocument, String> {
}
