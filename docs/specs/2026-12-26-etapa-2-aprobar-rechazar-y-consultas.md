# Spec · Etapa 2 · Aprobar, rechazar y consultar devoluciones

Fecha: 2026-12-26
Estado: **aprobada por Pau el 2026-12-26**
Tier: **M/L** (toca los seis módulos y amplía el contrato de la API y los eventos)
Diseño de referencia: `docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md` (§5.2, §5.3, §5.4 y §5.9)

## 1. Objetivo

Que el equipo de soporte pueda **aprobar** o **rechazar** (con un motivo) una devolución que está en `REQUESTED`, y que cualquiera pueda **consultar** una devolución o la lista de devoluciones de un pedido.

Dos ideas nuevas:

- **Bloqueo optimista con `@Version`:** si dos personas cambian la misma devolución a la vez, solo gana una; la otra recibe un **409**.
- **CQRS:** el lado que cambia datos (commands) y el que solo los lee (queries) son casos de uso separados, y el de lectura **no puede escribir**.

## 2. Cambios en el dominio (`returns-domain`)

### 2.1 Transiciones de estado

Se programan en `ReturnRequest`. Cada una **devuelve un `ReturnRequest` nuevo** (el original no cambia) y conserva el `id`, las líneas, el importe, `requestedAt` y la `version`.

| Método | Desde | Hasta | Si el estado no es el de origen |
|---|---|---|---|
| `approve()` | `REQUESTED` | `APPROVED` | `InvalidReturnTransitionException` |
| `reject(String reason)` | `REQUESTED` | `REJECTED`, con `rejectionReason` | `InvalidReturnTransitionException` |

- `APPROVED → REFUNDED` llega en la etapa 3. `REJECTED` y `REFUNDED` son estados finales.
- `reject` exige un motivo que no esté en blanco y tenga **como mucho 500 caracteres**; se guarda sin espacios al principio ni al final (`strip()`). Un motivo inválido lanza `IllegalArgumentException` (la API lo para antes con un 400).
- **Qué es "en blanco"** (aclaración tras la revisión, aprobada por Pau el 2026-12-26): un carácter cuenta como espacio si `Character.isWhitespace` **o** `Character.isSpaceChar` lo dicen, más U+200B y U+FEFF (espacios de ancho cero). Así U+00A0, U+202F y U+2007 también cuentan. La definición vive **una sola vez en el dominio**; el `strip()` del motivo y la comprobación del mapper de la API la reutilizan.
- El constructor compacto añade una invariante: `rejectionReason` es obligatorio si el estado es `REJECTED` y debe ser `null` en cualquier otro estado.

### 2.2 Excepciones de dominio nuevas

| Excepción | Cuándo | Lleva |
|---|---|---|
| `ReturnNotFoundException` | La devolución no existe | el `ReturnId` |
| `InvalidReturnTransitionException` | Transición no permitida (por ejemplo, aprobar una ya aprobada) | el `ReturnId`, el estado actual y el estado al que se quería pasar |
| `ConcurrentReturnUpdateException` | Otro proceso ha guardado la devolución entre que la leímos y la guardamos | el `ReturnId` y la **causa** original |

`DomainException` gana un constructor con causa, para no perderla al traducir la excepción de Spring Data.

### 2.3 Eventos

`ReturnEvent` pasa a permitir dos casos más:

- `ReturnApproved(returnId, orderId, refundAmount, occurredAt)`
- `ReturnRejected(returnId, orderId, rejectionReason, occurredAt)`

Como en la etapa 1, se publican con `ApplicationEventPublisher` **después de guardar** y en esta etapa **nadie los escucha** (Kafka llega en la etapa 3).

### 2.4 Ports

- **Lado de comandos:** `ReturnRepositoryPort` gana `Mono<ReturnRequest> findById(ReturnId)`. Su `save` traduce el conflicto de versión a `ConcurrentReturnUpdateException`.
- **Lado de lectura (nuevo):** `ReturnQueryPort`, **solo con lecturas**:
  - `Mono<ReturnRequest> findById(ReturnId)`;
  - `Flux<ReturnRequest> findByOrderId(OrderId)`, ordenadas por `requestedAt` ascendente y, si empatan, por `id`.

  No tiene `save`: un handler de lectura no puede escribir aunque quiera.

## 3. Reglas de negocio

| # | Regla | Si falla | Propiedad `conflict` |
|---|---|---|---|
| A1 | La devolución existe | 404 | — |
| A2 | Solo se aprueba o rechaza una devolución en `REQUESTED` | 409 | `INVALID_TRANSITION`, con `currentStatus` |
| A3 | Nadie ha cambiado la devolución entre que la leímos y la guardamos (`@Version`) | 409 | `VERSION_CONFLICT` |
| A4 | Rechazar exige un motivo de 1 a 500 caracteres, no en blanco | 400 | — |

- **Aprobar dos veces** la misma devolución da 409 (A2), no 200: el diseño trata una transición repetida como no permitida.
- **No se reintenta** tras un `VERSION_CONFLICT`: al releer, la devolución ya no estaría en `REQUESTED` y el resultado sería otro 409. Mejor decírselo al cliente.
- Una devolución **rechazada deja de gastar cantidad** en la regla R6 de la etapa 1 (ya estaba programado): después de un rechazo, el cliente puede volver a pedir esas unidades.

## 4. Casos de uso (`returns-application`)

### Commands (cambian estado)

- `ApproveReturnCommand(returnId)` y `ApproveReturnCommandHandler`;
- `RejectReturnCommand(returnId, reason)` y `RejectReturnCommandHandler`.

Los dos siguen los mismos pasos:

1. cargan la devolución con `ReturnRepositoryPort.findById` (`switchIfEmpty` → `ReturnNotFoundException`);
2. piden la transición al dominio (`approve()` o `reject(reason)`);
3. guardan con `save`, que lleva la versión leída: si ha cambiado, `ConcurrentReturnUpdateException`;
4. publican `ReturnApproved` o `ReturnRejected`;
5. devuelven un `ReturnView`.

### Queries (solo leen)

- `GetReturnQuery(returnId)` y `GetReturnQueryHandler` → `Mono<ReturnView>` (vacío → `ReturnNotFoundException`);
- `ListOrderReturnsQuery(orderId)` y `ListOrderReturnsQueryHandler` → `Flux<ReturnView>`.

Dependen **solo** de `ReturnQueryPort`. Viven en un paquete propio (`application.query`), separado de los commands.

`ReturnView` añade `rejectionReason` (`null` si no está rechazada).

## 5. Persistencia (`returns-infrastructure`)

- `ReturnRepositoryAdapter` implementa `findById` y, en `save`, convierte `OptimisticLockingFailureException` en `ConcurrentReturnUpdateException`, **conservando la causa**.
- Un adapter nuevo, `ReturnQueryAdapter`, implementa `ReturnQueryPort` sobre la misma colección `returns`. La ordenación de la lista la hace MongoDB (`findByOrderIdOrderByRequestedAtAscIdAsc` o un `Sort`), no Java.
- **Mismo almacén para leer y escribir.** Es un CQRS "ligero": separamos los casos de uso y los ports, no la base de datos.

## 6. API REST (`returns-api-rest`)

Contract-first: primero se amplía `returns-api.yaml`, y openapi-generator genera las interfaces y los DTOs.

| Método y ruta | Cuerpo | Respuestas |
|---|---|---|
| `POST /returns/{id}/approve` | ninguno | **200** `ReturnResponse` · 400 id que no es un UUID · 404 · 409 |
| `POST /returns/{id}/reject` | `{ "reason": "El producto se ha usado" }` | **200** `ReturnResponse` · 400 (motivo que falta, en blanco o de más de 500; id que no es un UUID) · 404 · 409 |
| `GET /returns/{id}` | — | **200** `ReturnResponse` · 400 id que no es un UUID · 404 |
| `GET /orders/{id}/returns` | — | **200** lista de `ReturnResponse` (vacía si el pedido no tiene devoluciones **o no existe**) |

- `ReturnResponse` gana `rejectionReason` (opcional; solo aparece si está rechazada).
- `GET /orders/{id}/returns` no comprueba que el pedido exista, como dice el diseño (solo 200): es una búsqueda filtrada, y una lista vacía es una respuesta válida.
- Sin paginación: un pedido tiene pocas devoluciones. Por eso la lista se reúne entera (`collectList()`) antes de responder: si un documento no se puede leer, el cliente recibe un 500 con Problem Details y no un 200 con el JSON cortado (aclaración tras la revisión, aprobada por Pau el 2026-12-26).

### Errores 409 con Problem Details

```json
{
  "title": "Transición de estado no permitida",
  "status": 409,
  "detail": "La devolución 3f2a… está en APPROVED y no se puede pasar a REJECTED",
  "conflict": "INVALID_TRANSITION",
  "currentStatus": "APPROVED"
}
```

```json
{
  "title": "Conflicto de versión",
  "status": 409,
  "detail": "Otra petición ha modificado la devolución 3f2a…; vuelve a consultarla",
  "conflict": "VERSION_CONFLICT"
}
```

404 de una devolución: `title` "Devolución no encontrada".

### Errores inesperados (pendiente BAJA de la etapa 1)

Un `@ExceptionHandler` genérico convierte cualquier excepción no prevista en un **500 con Problem Details**: `title` "Error interno" y un `detail` genérico, **sin el mensaje interno** (podría revelar detalles de la implementación). La excepción se registra en el log con `log.error`. No debe tapar los errores que Spring ya trata (400 de validación, 404 de una ruta que no existe, 405...).

## 7. Arranque (`returns-boot`)

Sin cambios de configuración. La prueba a mano con el perfil `local` es: `POST /returns` de `order-1001`, `POST /returns/{id}/approve` (200), otra vez (409), `GET /returns/{id}` y `GET /orders/order-1001/returns`.

## 8. Tests (del `tester`)

- **Unitarios:**
  - el dominio sin mocks: cada transición permitida y cada una no permitida (`APPROVED`, `REJECTED` y `REFUNDED` no se pueden aprobar ni rechazar), el motivo en blanco, de 500 y de 501 caracteres, la invariante de `rejectionReason` y que el objeto original no cambia;
  - los cuatro handlers con BDDMockito y `StepVerifier`: el caso feliz, 404, transición no permitida (no se guarda ni se publica nada) y conflicto de versión en `save` (no se publica nada);
  - el adapter traduce `OptimisticLockingFailureException` a `ConcurrentReturnUpdateException` con la causa;
  - el controlador con `WebTestClient` en modo `bindToController`: los 400, el mapeo de 404 y de los dos 409 (con `conflict` y `currentStatus`) y el 500 genérico (sin el mensaje interno).
- **IT en `returns-boot`** con Testcontainers (MongoDB real) y `WebTestClient`:
  - aprobar → 200 `APPROVED`, y en MongoDB `status: APPROVED` y `version: 1`;
  - rechazar → 200 `REJECTED`, con el motivo guardado;
  - aprobar dos veces → 409 `INVALID_TRANSITION`; rechazar una aprobada → 409;
  - motivo que falta, en blanco y de 501 caracteres → 400, y la devolución sigue en `REQUESTED`;
  - un id que no existe → 404; un id que no es un UUID → 400;
  - **conflicto de versión determinista:** se leen dos copias de la misma devolución por el port, se guarda la primera y al guardar la segunda sale `ConcurrentReturnUpdateException`;
  - **aprobar y rechazar a la vez** la misma devolución: exactamente una respuesta 200 y una 409 (sea `INVALID_TRANSITION` o `VERSION_CONFLICT`, según cómo se crucen), y en MongoDB queda el estado de la que ganó. Sin `.block()`;
  - `GET /returns/{id}` → 200 con los datos; tras un rechazo, con `rejectionReason`; id inexistente → 404;
  - `GET /orders/{id}/returns` → dos devoluciones en orden de `requestedAt`; un pedido sin devoluciones y uno que no existe → 200 `[]`;
  - tras rechazar una devolución, se pueden volver a pedir las mismas unidades (R6 de punta a punta).
  - Cada test usa ids únicos.
- Los tests delicados se ven **fallar** antes de darlos por buenos.

## 9. Casos borde

- Aprobar una devolución `REJECTED` o `REFUNDED`: 409 `INVALID_TRANSITION`.
- Motivo de 500 caracteres: vale; de 501: 400. Motivo de solo espacios: 400.
- Dos peticiones a la vez: siempre una gana y otra recibe 409; nunca quedan las dos aplicadas.
- Un `id` con letras mayúsculas en el UUID: es el mismo UUID (`UUID.fromString` lo acepta).
- Dos devoluciones con el mismo `requestedAt`: se ordenan por `id`, para que la lista salga siempre igual.

## 10. Lo que queda fuera

- **`If-Match` / `ETag`** (que el cliente mande la versión que vio). Sin él, el 409 por versión solo aparece cuando dos peticiones se cruzan en el servidor; con él, también protegería a quien decide con una foto vieja. Se explica en la nota como material de entrevista.
- Reembolsar (`APPROVED → REFUNDED`, etapa 3) y enviar los eventos a Kafka (etapa 3).
- Saber **quién** aprueba o rechaza, y cuándo (no hay autenticación ni campo `decidedAt`).
- Un modelo de lectura separado (otra colección o una proyección): CQRS "completo".
- Paginación de `GET /orders/{id}/returns`.

## 11. Cuándo está terminada

- `.\mvnw.cmd -q clean verify` en verde con Docker Desktop arrancado.
- El `reviewer` da `APROBADO`.
- Prueba a mano con el perfil `local` (§7).
- Tracker actualizado y nota `docs/aprendizaje/02-aprobar-rechazar-y-consultas.md` con 5 preguntas de repaso.
