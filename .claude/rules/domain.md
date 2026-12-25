---
paths:
  - "returns-domain/**"
---

# Reglas del dominio (`returns-domain`)

- Solo Java 25 y Reactor (`Mono`/`Flux`). Nada de Spring, MongoDB, Kafka, Lombok ni anotaciones de frameworks: el build lo impide.
- Entidades y value objects son `record`, **inmutables**. Valida en el constructor compacto (`Objects.requireNonNull`, reglas de rango).
- Un cambio de estado **devuelve un objeto nuevo** (`returnRequest.approve()` devuelve otro `ReturnRequest`). Una transición no permitida lanza una excepción de dominio.
- Colecciones dentro de un record: `List.copyOf(...)` en el constructor compacto.
- Dinero con `BigDecimal` (value object `Money`), nunca `double`.
- Eventos de dominio como `sealed interface` con records; trátalos con `switch` con patrones, sin `default`, para que el compilador avise si falta un caso.
- Excepciones propias del dominio (no `RuntimeException` genéricas), con un mensaje que explique la regla incumplida.
- Los **ports** son interfaces que devuelven `Mono`/`Flux` y hablan en términos de dominio (`findById(OrderId)`), nunca de base de datos.
