---
name: new-use-case
description: Checklist para añadir un caso de uso nuevo (command o query) de punta a punta en la arquitectura hexagonal del proyecto. Úsalo al implementar o revisar una funcionalidad.
---

# Añadir un caso de uso, de dentro hacia fuera

Marca cada paso; si alguno no aplica, di por qué.

1. **Dominio** (`returns-domain`): el record, la regla o el cambio de estado nuevo, con su excepción de dominio si hay una regla que se puede incumplir.
2. **Port** (`returns-domain`): la interfaz que necesita el caso de uso (`OrderRepositoryPort`, `PaymentProviderPort`...), que devuelve `Mono`/`Flux`.
3. **Command o Query** (`returns-application`): un `record` con los datos de entrada (`RequestReturnCommand`) y su handler (`RequestReturnCommandHandler`), que devuelve `Mono`/`Flux`. Las queries devuelven un `*View`.
4. **Piezas del patrón**, si aplican: un `*Validator` por regla (Chain of Responsibility), una `*Strategy` por variante (Strategy + Factory), un `*Step` por paso (Pipeline), un evento de dominio publicado con `ApplicationEventPublisher` (Observer).
5. **Adapter** (`returns-infrastructure`): la implementación del port (`*Document` + `*Mapper` de MapStruct para MongoDB; Spring Cloud Stream para Kafka; WebClient + Resilience4j para pagos).
6. **Entrada** (`returns-api-rest` o `returns-api-async`): primero el contrato OpenAPI y después el controlador generado; o el consumidor de Kafka. Mapea las excepciones de dominio al código HTTP de la spec.
7. **Tests unitarios** de cada pieza (del `tester`).
8. **IT de punta a punta** en `returns-boot` (del `tester`).
9. **Nota de aprendizaje** en `docs/aprendizaje/`, si la tarea cierra una etapa.
