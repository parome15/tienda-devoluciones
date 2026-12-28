# Spec · Etapa 4 · Consumidor `OrderDelivered`

Fecha: 2026-12-27
Estado: **aprobada por Pau el 2026-12-27** (D1: consumidor reactivo)
Tier: **M/L** (crea el primer consumidor de Kafka, toca dominio, aplicación, `returns-api-async`, infraestructura y arranque)
Diseño de referencia: `docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md` (§5.2, §5.3 punto 4, §5.5 y §5.9)

## 1. Objetivo

Hasta ahora los pedidos solo existían porque el perfil `local` cargaba cuatro de ejemplo. En un e-commerce de verdad los pedidos los gestiona **otro servicio**, que avisa por Kafka cuando un pedido se entrega. En esta etapa el servicio de devoluciones **escucha el topic `orders.delivered`** y guarda o actualiza su copia del pedido.

Ideas nuevas de esta etapa:

- **Consumidor de Kafka** con Spring Cloud Stream (el binder que ya usamos para publicar).
- **Idempotencia del consumidor:** Kafka entrega *al menos una vez* (*at-least-once*); el mismo mensaje puede llegar dos veces, y procesarlo dos veces tiene que dejar el mismo resultado.
- **Reintentos y DLQ (*Dead Letter Queue*), programados a mano en un consumidor reactivo:** un mensaje que no se puede procesar no bloquea a los demás; tras los reintentos va a `orders.delivered.dlq`.
- **Errores que se reintentan y errores que no:** reintentar un JSON corrupto no sirve de nada; reintentar porque MongoDB ha tenido un corte, sí.

## 2. El mensaje (topic `orders.delivered`)

JSON, con **clave = id del pedido** (así todos los mensajes de un pedido van a la misma partición y se procesan en orden):

```json
{
  "orderId": "order-2001",
  "customerId": "customer-010",
  "lines": [
    { "productId": "sku-shoes-42", "name": "Zapatillas de running", "category": "FOOTWEAR",
      "quantity": 1, "unitPrice": { "amount": "59.90", "currency": "EUR" } }
  ],
  "paymentMethod": "CARD",
  "deliveredAt": "2026-12-27T10:15:30Z"
}
```

- El estado no viaja: todo lo que llega por este topic está **entregado** (`DELIVERED`).
- `deliveredAt` se **recorta a milisegundos** al recibirlo, porque MongoDB no guarda más precisión: si no, un mensaje repetido con microsegundos nunca sería "igual" (O2) y la versión subiría cada vez. *Cambio aprobado por Pau el 2026-12-27.*
- La `category` de cada línea se **pasa a mayúsculas** (`Locale.ROOT`) al recibirla, para que la regla R4 de categorías excluidas no se salte con `"hygiene"` o `"Hygiene"`. *Cambio aprobado por Pau el 2026-12-27 tras la revisión.*
- **Sin límites extra en la entrada** (decisión de Pau tras la revisión): no se limitan los dígitos, decimales ni la longitud del importe, y Jackson usa su configuración normal (no estricta). Ver los límites conocidos de §8.
- El importe va como **texto** (`"59.90"`), no como número, para que no pase por `double` y pierda céntimos.
- Un campo desconocido se ignora (el otro servicio puede añadir campos sin rompernos). Un campo obligatorio que falta o un valor imposible hace que el mensaje sea **inválido** (§4).

## 3. Caso de uso (`returns-application`, paquete `application.order`)

`RecordDeliveredOrderCommand(Order order)` y `RecordDeliveredOrderCommandHandler`, que devuelve `Mono<Void>`:

| # | Situación | Qué hace |
|---|---|---|
| O1 | El pedido no existe | Lo guarda (versión `null`: lo crea). |
| O2 | El pedido existe y es **igual** al que llega (mismos datos, sin contar la versión) | **No guarda nada.** Es un mensaje repetido: no se toca la base de datos ni sube la versión. |
| O3 | El pedido existe y es **distinto** | Lo sobrescribe con la versión guardada (*upsert*), como hace hoy `SampleOrdersLoader`, y registra un `log.warn` con el id, porque un pedido entregado no debería cambiar. |
| O4 | Alguien guarda el mismo pedido entre que lo leemos y lo guardamos | El bloqueo optimista falla (`OptimisticLockingFailureException`). Es un error **reintentable**: al reintentar se vuelve a leer y se aplica O2 u O3. |

- **Por qué O2 no guarda:** así "procesar dos veces deja el mismo resultado" se cumple de verdad, también en la versión. Es lo que el IT comprueba.
- O3 es *last-writer-wins*: gana el último mensaje. No se comprueba si el cambio deja devoluciones ya pedidas por encima de lo comprado (ver §8, fuera de alcance).
- `SampleOrdersLoader` pasa a usar este mismo handler, para que solo haya una forma de guardar pedidos.

## 4. Consumidor (`returns-api-async`, paquete `api.async`)

**Decisión D1, tomada por Pau el 2026-12-27: consumidor reactivo (opción B).** Se mantiene la regla "nunca `.block()`" sin excepciones. A cambio, los reintentos y la DLQ se programan a mano, y la posible pérdida de un mensaje si la app se cae a mitad se documenta como límite conocido (§4.3).

- `OrderDeliveredMessage`: un `record` con los campos de §2 (es el DTO de entrada, no el modelo de dominio).
- `OrderDeliveredMapper`: traduce el mensaje a `Order` (estado `DELIVERED`, versión `null`). Si un dato es inválido, el constructor de `Order`/`OrderLine`/`Money` ya lanza `IllegalArgumentException` o `NullPointerException`.
- `OrderDeliveredConsumer`: un bean de función reactiva de Spring Cloud Stream, `Function<Flux<Message<byte[]>>, Mono<Void>>`, con el binding `orderDelivered-in-0` → destino `orders.delivered`, grupo `returns-service`.
  - Recibe los **bytes** y convierte el JSON él mismo (con el `ObjectMapper` de Spring), así un JSON corrupto falla en **ese** mensaje y no en la conversión del binder.
  - Procesa los mensajes **uno detrás de otro** (`concatMap`), para respetar el orden de cada partición.
  - **Cada mensaje lleva su propio manejo de errores** (`onErrorResume` dentro del `concatMap`): un error nunca llega al `Flux` principal. Si llegara, Spring Cloud Stream daría el `Flux` por terminado y el consumidor dejaría de leer. Este es el punto más delicado de la etapa.

### 4.1 Reintentos y DLQ, a mano

| Tipo de error | Ejemplos | Reintentos | Destino final |
|---|---|---|---|
| **Mensaje inválido** (no reintentable) | JSON corrupto, falta un campo, un pedido sin líneas, cantidad 0, importe negativo, moneda inventada | **Ninguno** | `orders.delivered.dlq` enseguida |
| **Fallo temporal** (reintentable) | MongoDB caído un momento, conflicto de versión (O4) | 3 intentos en total con `Retry.backoff` (espera inicial 500 ms, crece al doble) y solo para estos errores (`filter`) | Si los 3 fallan, `orders.delivered.dlq` |

- Qué es "inválido": el error de convertir el JSON y las `IllegalArgumentException`/`NullPointerException` del mapper. Todo lo demás se considera temporal.
- La DLQ se envía con `StreamBridge` por el binding de salida `orderDeliveredDlq` → destino `orders.delivered.dlq`, con:
  - el **cuerpo original** (los mismos bytes que llegaron) y la misma clave;
  - cabeceras `x-dlq-reason` (`INVALID_MESSAGE` o `RETRIES_EXHAUSTED`), `x-dlq-exception` (la clase) y `x-dlq-message` (el mensaje del error, recortado a 500 caracteres).
- Cada mensaje que va a la DLQ deja un `log.error` con la clave y el motivo, **sin** volcar el cuerpo entero.
- El envío a `StreamBridge` es bloqueante por dentro (como en la etapa 3), así que va en `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`.
- Después de mandar un mensaje a la DLQ, **el consumidor sigue con el siguiente**. Esto es lo que comprueba el IT de la DLQ.

### 4.2 Si falla el propio envío a la DLQ

Si Kafka no acepta el mensaje en la DLQ (por ejemplo, está caído), se registra un `log.error` con la clave y el consumidor **sigue**: ese mensaje se pierde. Se elige seguir antes que parar todo el consumidor por un mensaje.

### 4.3 Límites conocidos (van a la nota 04)

- **Pérdida posible al caerse la app:** con una función reactiva, el *offset* del mensaje puede confirmarse antes de que termine de procesarse. Si la app se cae justo entonces, al volver no se reprocesa. Es *at-most-once* en ese caso concreto, a cambio de no bloquear nunca un hilo.
- Pendiente de confirmar en la primera tarea del `implementer`, con la documentación o el código del binder 5.1.1: que con funciones reactivas el binder no aplica sus reintentos ni su DLQ, y cuándo confirma el *offset*. Si resulta distinto de lo que dice esta spec, se para y se le cuenta a Pau antes de seguir.

## 5. Por qué B y no A (para la nota 04)

La alternativa era un `Consumer` imperativo con un único `.block()`: el binder habría dado los reintentos, la DLQ y *at-least-once* con solo configuración, y no habría bloqueado Netty (el hilo es del consumidor de Kafka). Pau ha preferido no hacer excepciones a la regla. Las dos opciones son defendibles en una entrevista; lo importante es saber qué se gana y qué se pierde con cada una.

## 6. Configuración (`returns-boot`)

- `spring.cloud.function.definition: orderDelivered`
- Binding `orderDelivered-in-0`: destino `orders.delivered`, grupo `returns-service`, `content-type: application/octet-stream` (llegan bytes) y los reintentos del binder desactivados (`max-attempts: 1`), porque se hacen a mano.
- Binding `orderDeliveredDlq`: destino `orders.delivered.dlq`, con los mismos timeouts acotados de productor que `returnEvents`.
- Propiedades propias validadas al arrancar, **solo** contra ceros, negativos y nulos (sin topes por arriba, decisión de Pau): `orders.consumer.max-attempts: 3`, `orders.consumer.initial-backoff: 500ms` y `orders.consumer.attempt-timeout: 10s`.
- **Tiempo máximo por intento** (`attempt-timeout`, aprobado por Pau tras la revisión): cada llamada al handler lleva `timeout`; si se pasa, cuenta como error **temporal** (se reintenta y, si se agotan los intentos, va a la DLQ con `RETRIES_EXHAUSTED`). Así un MongoDB colgado no para la partición para siempre.
- El arranque **no** espera a que exista el topic: si Kafka está caído, la API REST sigue funcionando y el consumidor se conecta cuando Kafka vuelve.

## 7. Tests (del `tester`)

- **Unitarios:**
  - el handler: O1, O2 (comprueba que **no** se llama a `save`), O3 y O4 se propaga;
  - el consumidor, con `StepVerifier` y un `Flux` de mensajes: válido, inválido, temporal que se arregla y temporal que no; los inválidos no se reintentan, a la DLQ va el cuerpo original con sus cabeceras, y un error en un mensaje no corta el `Flux`;
  - si falla el envío a la DLQ, el consumidor sigue;
  - las propiedades `orders.consumer.*` rechazan valores absurdos;
  - el mapper: el caso feliz y cada dato inválido (sin líneas, cantidad 0, importe negativo o con 3 decimales, moneda inventada, campos nulos, `deliveredAt` nulo, producto repetido);
  - `SampleOrdersLoader` sigue cargando los 4 pedidos.
- **Integración** (`returns-boot`, Testcontainers con Kafka y MongoDB):
  - un mensaje válido acaba como pedido en MongoDB, y después se puede pedir una devolución de ese pedido por la API (de punta a punta);
  - el **mismo mensaje dos veces** deja el pedido igual y con la **misma versión**;
  - un mensaje **inválido** (JSON corrupto y pedido sin líneas) acaba en `orders.delivered.dlq`, **sin reintentos**, y un mensaje válido enviado después se procesa;
  - un fallo temporal se reintenta (por ejemplo, un `OrderRepositoryPort` falso que falla la primera vez) y el pedido acaba guardado;
  - un fallo temporal que no se arregla agota los 3 intentos, acaba en la DLQ con `x-dlq-reason: RETRIES_EXHAUSTED`, y el consumidor sigue;
  - después de varios errores seguidos, el consumidor **sigue vivo** (el `Flux` no se ha terminado);
  - los IT de las etapas anteriores siguen en verde.

## 8. Casos borde

- **Mensaje sin clave** o con una clave distinta del `orderId`: se procesa igual (manda el `orderId` del cuerpo) y se registra un `log.warn`.
- **Mensaje muy grande** (miles de líneas): el límite lo pone Kafka (`max.message.bytes`, 1 MB por defecto); no añadimos otro.
- **Textos absurdos** (un `customerId` de 10 000 caracteres): el dominio de hoy no limita la longitud. Propongo **no** añadir límites en esta etapa y apuntarlo como pendiente; si prefieres limitarlos, es un cambio de dominio pequeño.
- **Fecha de entrega en el futuro**: se guarda tal cual; la regla de los 30 días seguirá funcionando. Se apunta como pendiente.

- **Límites conocidos por no limitar la entrada** (decisión de Pau, 2026-12-27):
  - un importe con un exponente enorme (del estilo de `"1E500000000"`) hace que `Money` calcule un número gigantesco al normalizar la escala. La aplicación puede quedarse sin memoria, y un `OutOfMemoryError` es un error fatal que ningún `onErrorResume` atrapa: puede llegar al `Flux` principal y **dejar el consumidor parado en silencio**. (Con exponentes aún mayores puede que `BigInteger` falle antes con `ArithmeticException` y el mensaje vaya a la DLQ como inválido; no se ha probado, a propósito);
  - Jackson no estricto: `"quantity": 1.5` se guarda como `1` sin avisar. (Un JSON con basura detrás **sí** se rechaza: Jackson 3 lo hace por defecto y Spring Boot no lo cambia, comprobado con un IT);
  - un importe de más de 34 cifras significativas pasa el mapper, pero MongoDB no lo puede guardar (`Decimal128`): se trata como fallo temporal, se intenta 3 veces y va a la DLQ con `RETRIES_EXHAUSTED` en vez de `INVALID_MESSAGE`. No se pierde, pero el motivo despista. *Decisión de Claude, delegada por Pau el 2026-12-28, para ser coherente con no limitar la entrada;*
  - sin topes en `orders.consumer.*`, una configuración con muchos intentos o esperas largas puede superar `max.poll.interval.ms` (5 min) y provocar un rebalanceo.

## 9. Lo que queda fuera

- Comprobar que un pedido sobrescrito (O3) no deja devoluciones por encima de lo comprado.
- Reprocesar mensajes de la DLQ (en la nota 04 se explica cómo se haría).
- Avro y *schema registry* (etapa 5, opcional).
- Un endpoint para crear pedidos: siguen llegando solo por Kafka (y los de ejemplo en `local`).

## 10. Cuándo está terminada

- `.\mvnw.cmd -q clean verify` en verde, con los IT de §7.
- `reviewer` en `APROBADO`.
- Prueba a mano con el perfil `local`: publicar un pedido con `kafka-console-producer.sh`, verlo en MongoDB, pedir una devolución de él; publicar uno inválido y verlo en `orders.delivered.dlq`.
- Nota `docs/aprendizaje/04-consumidor-order-delivered.md` con 3–5 preguntas de repaso, y el tracker actualizado.
