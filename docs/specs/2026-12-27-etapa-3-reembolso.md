# Spec · Etapa 3 · Reembolso

Fecha: 2026-12-27
Estado: **aprobada por Pau el 2026-12-27**
Tier: **M/L** (toca los seis módulos, amplía el contrato de la API y empieza a enviar eventos a Kafka)
Diseño de referencia: `docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md` (§5.3, §5.5, §5.6 y §5.9)

## 1. Objetivo

Que una devolución **aprobada** se pueda **reembolsar** por el mismo camino por el que pagó el cliente, sin pagar nunca dos veces, aunque el proveedor de pagos vaya lento o falle. Y que todos los eventos de dominio (`ReturnRequested`, `ReturnApproved`, `ReturnRejected` y el nuevo `ReturnRefunded`) salgan a Kafka.

Ideas nuevas de esta etapa:

- **Pipeline:** el reembolso es una lista de pasos (`*Step`) que se ejecutan en orden; si uno falla, los siguientes no se ejecutan.
- **Strategy + Factory:** una estrategia por método de pago, y una fábrica que elige la buena.
- **Idempotencia:** la clave de idempotencia es el id de la devolución; repetir la llamada al proveedor no paga otra vez.
- **Resiliencia:** timeout, reintentos y circuit breaker (Resilience4j) en el cliente de pagos.
- **Decorator:** logs y métricas alrededor del cliente de pagos, sin tocarlo.
- **Observer hacia Kafka:** un listener de infraestructura recibe los eventos de Spring y los envía al topic `returns.events`.
- **Transactional Outbox:** solo se explica en la nota 03, como límite conocido.

## 2. Dominio (`returns-domain`)

### 2.1 Transición `APPROVED → REFUNDED`

`ReturnRequest` gana `refund(RefundReceipt receipt)`:

| Método | Desde | Hasta | Si el estado no es el de origen |
|---|---|---|---|
| `refund(RefundReceipt)` | `APPROVED` | `REFUNDED`, con el justificante | `InvalidReturnTransitionException` |

- Devuelve un `ReturnRequest` nuevo y conserva el `id`, las líneas, el importe, `requestedAt` y la `version`.
- `REFUNDED` es final: reembolsar dos veces da `InvalidReturnTransitionException` (409), igual que aprobar dos veces en la etapa 2.

### 2.2 Value object nuevo: `RefundReceipt`

`record RefundReceipt(PaymentMethod method, String reference, Instant refundedAt)`: el justificante del reembolso.

- `reference`: para tarjeta, el id que devuelve el proveedor de pagos; para tarjeta regalo y monedero, `GIFT_CARD-<returnId>` y `WALLET-<returnId>`. Obligatoria, no en blanco y de como mucho 100 caracteres (el proveedor es externo: no nos fiamos de lo que mande).
- `ReturnRequest` gana el campo `refund` (`RefundReceipt`), con una invariante como la de `rejectionReason`: **obligatorio si el estado es `REFUNDED` y `null` en cualquier otro**.

### 2.3 Evento nuevo

`ReturnRefunded(returnId, orderId, refundAmount, paymentMethod, refundReference, occurredAt)`. `ReturnEvent` pasa a permitir los cuatro casos.

### 2.4 Port nuevo: `PaymentProviderPort`

```java
Mono<String> refund(ReturnId idempotencyKey, OrderId orderId, Money amount);
```

Devuelve la referencia del proveedor. Si el proveedor no responde bien (tras los reintentos) o el circuito está abierto, el `Mono` falla con `PaymentProviderUnavailableException` (nueva excepción de dominio, con la causa).

## 3. Reglas de negocio

| # | Regla | Si falla | Respuesta |
|---|---|---|---|
| F1 | La devolución existe | `ReturnNotFoundException` | 404 |
| F2 | Solo se reembolsa una devolución en `APPROVED` | `InvalidReturnTransitionException` | 409 `INVALID_TRANSITION`, con `currentStatus` |
| F3 | Nadie ha cambiado la devolución entre que la leímos y la guardamos (`@Version`) | `ConcurrentReturnUpdateException` | 409 `VERSION_CONFLICT` |
| F4 | El reembolso vuelve por el método de pago del pedido | — | — |
| F5 | Nunca se paga dos veces: cada llamada al proveedor lleva `Idempotency-Key: <returnId>` | — | — |
| F6 | Si el proveedor no está disponible, la devolución sigue en `APPROVED` y no se publica nada; se puede reintentar más tarde | `PaymentProviderUnavailableException` | 503 |

- **El pedido de la devolución tiene que existir** (existía al solicitarla). Si no está, es un fallo interno de los datos, no del cliente: `IllegalStateException` → **500 genérico**.
- **Dos reembolsos a la vez** de la misma devolución: los dos pasan F2 y llaman al proveedor con **la misma clave**, así que el proveedor paga una sola vez; al guardar, uno gana (200) y el otro recibe 409 `VERSION_CONFLICT` (F3). El dinero sale una vez y la devolución queda `REFUNDED` una vez.
- **Si se paga pero falla al guardar** (MongoDB caído justo después): la devolución sigue en `APPROVED`. Al reintentar, el proveedor reconoce la clave, devuelve el mismo resultado sin pagar y la devolución se marca `REFUNDED`. Es justo para lo que sirve la idempotencia.

## 4. Caso de uso (`returns-application`, paquete `application.refund`)

`RefundReturnCommand(returnId)` y `RefundReturnCommandHandler`:

1. carga la devolución (`switchIfEmpty` → `ReturnNotFoundException`) y su pedido (vacío → `IllegalStateException`);
2. crea un `RefundContext` (la devolución, el pedido y, cuando exista, el justificante) y lo pasa por el **pipeline**;
3. devuelve un `ReturnView`.

### 4.1 Pipeline

Interfaz `RefundStep`: `Mono<RefundContext> apply(RefundContext context)`. Los pasos, **en este orden fijo** (la lista la monta el handler, no se deduce de anotaciones):

| Paso | Qué hace |
|---|---|
| `CheckApprovedStep` | Si la devolución no está en `APPROVED`, `InvalidReturnTransitionException` (F2). **Antes** de tocar el dinero |
| `ExecuteRefundStep` | Pide a la `RefundStrategyFactory` la estrategia del método de pago del pedido y la ejecuta; guarda el `RefundReceipt` en el contexto |
| `MarkRefundedStep` | `returnRequest.refund(receipt)` y `save` con la versión leída (F3) |
| `PublishReturnRefundedStep` | Publica `ReturnRefunded`, solo si se ha guardado |

`RefundContext` es un `record` inmutable: cada paso devuelve uno nuevo.

### 4.2 Strategy + Factory

Interfaz `RefundStrategy`: `PaymentMethod method()` y `Mono<RefundReceipt> refund(ReturnRequest, Order)`.

| Estrategia | Qué hace |
|---|---|
| `CardRefundStrategy` | Llama a `PaymentProviderPort.refund(returnId, orderId, refundAmount)` y crea el justificante con la referencia del proveedor |
| `GiftCardRefundStrategy` | Solo lo registra (log) y crea el justificante `GIFT_CARD-<returnId>` |
| `WalletRefundStrategy` | Solo lo registra (log) y crea el justificante `WALLET-<returnId>` |

`RefundStrategyFactory` recibe todas las estrategias (`List<RefundStrategy>`) y las guarda en un `EnumMap`. **Al arrancar** falla si falta un método de pago o si hay dos estrategias para el mismo: mejor no arrancar que fallar con el primer cliente.

### 4.3 Publicar eventos sin bloquear (afecta también a las etapas 1 y 2)

Ahora detrás de `publishEvent` hay Kafka, y enviar a Kafka **puede bloquear** (por ejemplo, si el broker no responde). En WebFlux eso no puede pasar en el hilo de Netty. Se crea en `application` un `ReturnEventPublisher` con `Mono<Void> publish(ReturnEvent)`, que llama a `ApplicationEventPublisher` dentro de `Mono.fromRunnable(...).subscribeOn(Schedulers.boundedElastic())`. Lo usan los cuatro casos de uso (solicitar, aprobar, rechazar y reembolsar), **encadenado** después del `save` (en vez del `doOnNext` actual).

## 5. Infraestructura (`returns-infrastructure`)

### 5.1 Cliente de pagos

Tres capas, de fuera a dentro (cada una implementa `PaymentProviderPort` o la envuelve):

1. **`PaymentProviderMetricsDecorator`** (Decorator): mide cada llamada con un timer de Micrometer `payments.refund` (etiqueta `outcome`: `success` o `failure`) y deja un log con el id de la devolución, el resultado y lo que ha tardado. Sin datos personales ni importes de tarjeta. Mide **la llamada entera**, reintentos incluidos.
2. **Resiliencia** con los operadores de Reactor de Resilience4j (`resilience4j-reactor`), en este orden: **reintento** por fuera, **circuit breaker** en medio y **timeout por intento** por dentro. Así cada intento cuenta para el circuito, y cuando el circuito está abierto no se reintenta (`CallNotPermittedException` no se reintenta).
   - Se reintenta: timeout, error de conexión y respuestas **5xx**. **No** se reintenta un 4xx (repetir la misma petición mala no la arregla).
   - Todo lo que no sale bien al final (incluido el circuito abierto y un 4xx) se traduce a `PaymentProviderUnavailableException`, **con la causa**.
   - Los cambios de estado del circuito (CLOSED → OPEN → HALF_OPEN) se registran con `log.warn`.
3. **`PaymentProviderWebClientAdapter`**: `POST {base-url}/simulator/payments/refunds` con la cabecera `Idempotency-Key: <returnId>` y el cuerpo `{ "orderId", "amount", "currency" }`; espera `200 { "refundId": "..." }`.

Configuración (`payments.*` en `application.yml`, validada al arrancar: nada de valores cero o negativos):

| Propiedad | Valor por defecto |
|---|---|
| `payments.base-url` | `${PAYMENTS_BASE_URL:http://localhost:8080}` |
| `payments.timeout` | 2 s por intento |
| `payments.retry.max-attempts` | 3 (contando el primero), con espera de 200 ms |
| `payments.circuit-breaker` | ventana de 10 llamadas, mínimo 5, se abre con un 50 % de fallos y espera 10 s abierto |

### 5.2 Eventos a Kafka (Observer)

- `ReturnEventKafkaListener` (`@EventListener` de `ReturnEvent`) convierte el evento en un `ReturnEventMessage` con un `switch` con patrones (sin `default`) y lo envía con **Spring Cloud Stream** (`StreamBridge`, binder de Kafka) al topic **`returns.events`**, en JSON.
- **Clave del mensaje: el id de la devolución.** Así todos los eventos de una devolución van a la misma partición y se leen en orden.
- Mensaje (los campos que no aplican no se escriben):

```json
{
  "eventType": "ReturnRefunded",
  "returnId": "3f2a…",
  "orderId": "order-1001",
  "refundAmount": "59.90",
  "currency": "EUR",
  "paymentMethod": "CARD",
  "refundReference": "rf_…",
  "occurredAt": "2026-12-27T10:15:30Z"
}
```

  `ReturnRejected` lleva `rejectionReason` en vez de los campos del reembolso; `ReturnRequested` y `ReturnApproved`, solo el importe.
- **Si Kafka falla al enviar:** la operación ya está guardada en MongoDB. El listener lo registra con `log.error` (tipo de evento e id de la devolución) y **el cliente recibe su 200 o 201 igualmente**. El evento se pierde: es el límite conocido del diseño (§5.5), cuya solución es el Transactional Outbox (nota 03). No se traga en silencio: queda en el log.
- El productor tiene `max.block.ms` acotado (unos segundos), para que un Kafka caído no deje hilos colgados.

### 5.3 MongoDB

`ReturnDocument` gana el subdocumento `refund` (`method`, `reference`, `refundedAt`) y el mapper lo convierte.

## 6. API REST (`returns-api-rest`)

Contract-first: primero `returns-api.yaml`.

| Método y ruta | Cuerpo | Respuestas |
|---|---|---|
| `POST /returns/{id}/refund` | ninguno | **200** `ReturnResponse` en `REFUNDED` · 400 id que no es un UUID · 404 · 409 (`INVALID_TRANSITION` o `VERSION_CONFLICT`) · **503** |

- `ReturnResponse` gana `refund` (opcional; solo si está reembolsada): `{ "method": "CARD", "reference": "rf_…", "refundedAt": "…" }`.
- 503 con Problem Details: `title` "Proveedor de pagos no disponible" y un `detail` que dice que se reintente más tarde, **sin el mensaje interno** del proveedor.

## 7. Arranque (`returns-boot`)

### 7.1 Simulador del proveedor de pagos

Un `@RestController` en `returns-boot` (paquete `simulator`), que solo existe si `payments.simulator.enabled=true` (activado en el perfil `local`). En local, la aplicación se llama a sí misma por HTTP (`payments.base-url` = `http://localhost:${SERVER_PORT:8080}`).

- `POST /simulator/payments/refunds` con `Idempotency-Key`:
  - clave nueva → "paga", guarda el resultado y responde `200 { "refundId": "rf_<uuid>" }`;
  - **clave repetida → responde el mismo `refundId` y no paga otra vez** (log "Reembolso repetido"). Con `ConcurrentHashMap.computeIfAbsent`, para que dos llamadas a la vez con la misma clave paguen una sola vez;
  - sin `Idempotency-Key` → 400.
- **Modo de fallo**, para ver abrirse el circuito: `payments.simulator.failure-mode` = `NONE` (por defecto), `ERROR` (responde 500) o `SLOW` (tarda más que el timeout, con `Mono.delay`, nunca `Thread.sleep`). Se puede cambiar sin reiniciar con `PUT /simulator/payments/failure-mode` y el cuerpo `{ "mode": "ERROR" }`.
- Es el **único bean con estado** del proyecto (la memoria de claves), y es a propósito: imita a un servicio externo. Se limita a 10 000 claves para que no crezca sin fin; con más, responde 503.

### 7.2 Kafka y Actuator

- `spring.cloud.stream` con el binder de Kafka y el destino `returns.events`. El broker sale de `${KAFKA_BOOTSTRAP_SERVERS:localhost:9092}`.
- Actuator expone también `metrics`, para ver `payments.refund`.

## 8. Tests (del `tester`)

- **Unitarios:**
  - dominio sin mocks: `refund` desde `APPROVED` y desde los otros tres estados, la invariante de `refund`, que el original no cambia, `RefundReceipt` (referencia en blanco, de 100 y de 101 caracteres) y `ReturnRefunded`;
  - cada paso del pipeline por separado, y el handler: caso feliz con cada método de pago, 404, pedido que no existe, devolución no aprobada (**no se llama al proveedor**, no se guarda ni se publica), proveedor no disponible (no se guarda ni se publica) y conflicto de versión (no se publica);
  - la fábrica: elige bien y falla al crearse si falta o se repite un método;
  - el decorador: registra el timer con `success` y con `failure` (con un `SimpleMeterRegistry`) y deja pasar el resultado o el error sin cambiarlo;
  - el listener de Kafka: el mensaje de cada uno de los cuatro eventos y la clave; un fallo al enviar no se propaga;
  - el controlador: 200, 404, los dos 409 y el 503 (sin el mensaje interno);
  - el simulador: clave nueva, clave repetida (mismo `refundId`), sin clave → 400 y los modos de fallo.
- **Resiliencia** contra un servidor HTTP falso dentro del test (por ejemplo, `HttpServer` de reactor-netty, que ya está en el classpath), con tiempos cortos en la configuración del test:
  - un 500 y luego un 200 → éxito tras reintentar (2 llamadas, misma `Idempotency-Key`);
  - siempre lento → timeout en cada intento → 503 tras 3 intentos;
  - un 400 → no se reintenta (1 llamada) → 503;
  - tras bastantes fallos el circuito se abre y la siguiente llamada falla **sin llegar al servidor**.
- **IT en `returns-boot`** con Testcontainers (MongoDB **y Kafka** reales) y `WebTestClient`:
  - reembolsar una aprobada con tarjeta → 200 `REFUNDED`; en MongoDB, `status: REFUNDED` con el justificante; y en `returns.events`, un `ReturnRefunded` con la clave correcta;
  - con tarjeta regalo y con monedero → 200 sin llamar al proveedor;
  - reembolsar dos veces → 409 `INVALID_TRANSITION`; reembolsar una `REQUESTED` o `REJECTED` → 409 y el proveedor no recibe ninguna llamada;
  - id inexistente → 404; id que no es UUID → 400;
  - proveedor caído → 503, la devolución sigue `APPROVED` y no hay `ReturnRefunded` en Kafka; cuando vuelve, reembolsar → 200;
  - **dos reembolsos a la vez:** un 200 y un 409, el proveedor ve la misma clave y **el simulador paga una sola vez**;
  - los eventos de solicitar, aprobar y rechazar también llegan a `returns.events`;
  - los IT de las etapas anteriores siguen en verde (ahora la aplicación también necesita Kafka).
  - Cada test usa ids únicos.
- Los tests delicados se ven **fallar** antes de darlos por buenos (idempotencia, no reintentar un 4xx, circuito abierto, orden de los pasos).

## 9. Casos borde

- Reembolsar una `REQUESTED`, `REJECTED` o `REFUNDED` → 409 **sin** llamar al proveedor.
- El proveedor devuelve 200 con un `refundId` vacío o de 5 000 caracteres → no se acepta (`RefundReceipt` lo rechaza) → 503, y la devolución sigue `APPROVED`.
- El proveedor devuelve 200 con un cuerpo que no es JSON → 503.
- Un importe de 0,00 (no debería existir, pero `Money` lo permite) → se reembolsa normal; no se inventa una regla nueva.
- Configuración absurda (`max-attempts: 0`, `timeout: -1s`) → la aplicación no arranca, con un mensaje claro.
- Kafka caído al publicar → la petición responde bien y queda un `log.error`; el evento se pierde (Outbox).

## 10. Lo que queda fuera

- **Transactional Outbox:** se explica en la nota 03, no se implementa.
- Que el proveedor **rechace** un reembolso (tarjeta caducada...) con un error de negocio: aquí todo fallo del proveedor es 503.
- Que el simulador compruebe que una clave repetida trae el mismo importe (los proveedores reales responden un error si no).
- Reembolsos parciales o en varios pagos.
- Que alguien lea `returns.events` (otro servicio): aquí solo se escribe. El consumidor de `orders.delivered` es la etapa 4.
- Avro y *schema registry*: el mensaje va en JSON (etapa 5 opcional).
- Métricas del circuito con `resilience4j-micrometer` y un tablero.

## 11. Cuándo está terminada

- `.\mvnw.cmd -q clean verify` en verde con Docker Desktop arrancado.
- El `reviewer` da `APROBADO`.
- Prueba a mano con el perfil `local`: solicitar y aprobar en `order-1001` (tarjeta) → `refund` → 200 y otra vez → 409; el mensaje en `returns.events` (con `kafka-console-consumer.sh` dentro del contenedor); `failure-mode: ERROR` → varios 503 y el log del circuito abriéndose; `NONE` y esperar → vuelve a funcionar; `payments.refund` en `/actuator/metrics`.
- Tracker actualizado y nota `docs/aprendizaje/03-reembolso.md` con 5 preguntas de repaso.
