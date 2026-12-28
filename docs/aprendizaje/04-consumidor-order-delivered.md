# Etapa 4 · Consumidor `OrderDelivered`

## Qué hemos construido

Hasta ahora los pedidos solo existían porque el perfil `local` cargaba cuatro de ejemplo. Ahora llegan como en un e-commerce de verdad: **otro servicio** los publica en Kafka cuando se entregan, y nosotros guardamos nuestra copia.

1. Un **consumidor reactivo** (`OrderDeliveredConsumer`, en `returns-api-async`) escucha el topic `orders.delivered`. Cada mensaje trae el pedido completo en JSON, con el id del pedido como clave.
2. El caso de uso `RecordDeliveredOrderCommand` guarda el pedido. Es **idempotente**: si llega el mismo pedido dos veces, la segunda no guarda nada y la versión no sube.
3. Un mensaje que no se puede procesar va a la **DLQ** `orders.delivered.dlq`, con el cuerpo original y unas cabeceras que explican por qué. El consumidor sigue con el siguiente.
4. Los errores se separan en dos tipos. Los **inválidos** (JSON roto, pedido sin líneas, un *tombstone*…) van directos a la DLQ. Los **temporales** (MongoDB caído, conflicto de versión, un intento que tarda más de 10 s) se reintentan 3 veces antes.
5. Al recibir el pedido, la fecha de entrega se recorta a milisegundos y las categorías se pasan a mayúsculas.
6. Los pedidos de ejemplo del perfil `local` también entran por el mismo caso de uso: solo hay una forma de guardar pedidos.

Pasó por los tres agentes en **dos vueltas**:
- El `tester` encontró un fallo: los *tombstones* se perdían sin llegar a la DLQ.
- El `reviewer` pidió cambios en la primera vuelta y tú decidiste qué hacer con cada punto.
- En la segunda vuelta, el `reviewer` dio `APROBADO`, con 4 hallazgos BAJA.

## Conceptos

### *At-least-once* e idempotencia del consumidor
- **Qué es:** Kafka garantiza normalmente que cada mensaje se entrega **al menos una vez**. Tras un reinicio o un rebalanceo, el mismo mensaje puede llegar otra vez. Por eso procesarlo dos veces tiene que dejar el mismo resultado.
- **Cómo lo hacemos:** el handler lee el pedido guardado y lo compara con el que llega, sin contar la versión. Si son iguales (O2), **no guarda nada**. Si son distintos (O3), lo sobrescribe y deja un `log.warn`, porque un pedido entregado no debería cambiar.
- **El detalle que lo rompía:** MongoDB guarda las fechas en milisegundos. Si `deliveredAt` llegaba con microsegundos, lo guardado nunca era "igual" a lo que llegaba, y cada repetición subía la versión. Por eso el mapper recorta la fecha a milisegundos.
- **Frase para la entrevista:** *"Kafka entrega al menos una vez, así que el consumidor tiene que ser idempotente. Para detectar un repetido comparo lo que llega con lo que la base de datos es capaz de guardar."*

### Clave del mensaje y orden
- Todos los mensajes de un pedido llevan como clave el `orderId`, así que van a la **misma partición**, y Kafka solo garantiza el orden dentro de una partición.
- El consumidor los procesa **de uno en uno** (`concatMap`), para no romper ese orden.

### Consumidor reactivo: la decisión D1
- Spring Cloud Stream permite un consumidor **imperativo** o uno **reactivo**. El imperativo habría necesitado un `.block()` para esperar al `Mono` del caso de uso, aunque a cambio el binder da gratis los reintentos y la DLQ.
- **Elegiste el reactivo** para no hacer excepciones a la regla. El precio: los reintentos (`Retry.backoff`) y la DLQ (`StreamBridge`) se programan a mano.
- Antes de escribir código, el `implementer` leyó el bytecode del binder 5.1.1 y confirmó tres cosas:
  - con una función reactiva, el binder **no** reintenta ni usa su DLQ;
  - el *offset* se confirma en cuanto el mensaje entra en el `Flux`;
  - **si un error llega al `Flux` principal, el binder solo lo registra y el consumidor deja de leer, sin avisar.**
- **Frase para la entrevista:** *"En un consumidor reactivo, un error que llega al `Flux` principal lo termina. Por eso cada mensaje tiene su propio `onErrorResume`, y todo va dentro de un `Mono.defer` para que ni siquiera leer la clave pueda escaparse."*

### DLQ: inválido o temporal
- **Inválido** (no se reintenta): reintentar un JSON roto da el mismo error todas las veces. Va directo a la DLQ con `x-dlq-reason: INVALID_MESSAGE`.
- **Temporal** (se reintenta): un corte de MongoDB, un conflicto de versión o un intento que pasa de `attempt-timeout` (10 s). Se hacen 3 intentos con espera creciente y, si fallan todos, el mensaje va a la DLQ con `RETRIES_EXHAUSTED`.
- **Qué lleva la DLQ:** el cuerpo **byte a byte** como llegó, la misma clave y las cabeceras `x-dlq-reason`, `x-dlq-exception` y `x-dlq-message`. Así, quien lo investigue tiene todo lo necesario para corregirlo y reprocesarlo.
- **El tiempo máximo por intento** evita que un MongoDB colgado deje la partición parada para siempre.

### *Tombstones* y los genéricos de Java
- Un *tombstone* es un mensaje de Kafka con valor `null`. Se usa para "borrar" una clave en topics compactados.
- El binder lo entrega como `KafkaNull`, no como `byte[]`, aunque la función diga `Message<byte[]>`. Los genéricos de Java se borran en ejecución, así que el tipo no lo comprueba nadie.
- **El fallo que encontró el `tester`:** el cast a `byte[]` daba `ClassCastException`, que se trataba como error temporal. Se hacían 3 reintentos, y al construir el mensaje de la DLQ volvía a fallar. Al final el mensaje se perdía.
- **La corrección:** si el payload no es `byte[]`, es inválido. En la DLQ, un *tombstone* sale como *tombstone*, y un IT lo comprueba leyendo la DLQ real.

### Logs sin datos personales
- Los logs llevan la clave y la clase del error, nunca el cuerpo del mensaje, porque puede llevar datos del cliente.
- La red de seguridad registra la traza **sin los mensajes de error**, porque el de Jackson puede incluir trozos del JSON.
- Las claves se limpian de caracteres de control antes de escribirlas en el log, para que un mensaje malicioso no pueda falsificar líneas del log.

### Límites conocidos (decididos por ti)
- **Pérdida posible al caerse la app (*at-most-once* en ese caso):** con el consumidor reactivo, el *offset* se confirma antes de procesar el mensaje. Si la app se cae justo en ese momento, el mensaje no se vuelve a procesar.
- **Sin límites extra en la entrada.** Tiene tres consecuencias:
  - `"quantity": 1.5` se guarda como `1` sin avisar;
  - un importe con un exponente enorme puede agotar la memoria, y un `OutOfMemoryError` no lo atrapa nadie: **puede parar el consumidor**;
  - un importe de más de 34 cifras no cabe en `Decimal128`, así que se reintenta como temporal y acaba en la DLQ con un motivo que despista (`RETRIES_EXHAUSTED`).
- **Un timeout en el último intento** puede mandar a la DLQ un pedido que sí se había guardado. Reprocesarlo no hace daño, porque se detecta como repetido (O2).
- **Cómo se reprocesaría la DLQ** (no está hecho): una herramienta lee `orders.delivered.dlq`, alguien corrige el problema y se vuelven a publicar los mensajes en `orders.delivered`. Como el consumidor es idempotente, publicar de más no hace daño.

### El harness en esta etapa
- **Mutaciones:** el `tester` rompió a propósito cada pieza clave (O2, el filtro de reintentos, el `onErrorResume`, el recorte de la fecha, las mayúsculas, el `timeout`, el `Mono.defer`, los logs) y vio fallar los tests. Después dejó cada fichero idéntico a la copia, comprobado con `cmp`.
- **Contextos "zombis":** Spring guarda en caché los contextos de los IT de otras etapas, y esos contextos seguían escuchando `orders.delivered` con su MongoDB ya parado. Ahora el consumidor solo arranca en los IT que lo prueban: se pasó de 10 suscripciones a 1.
- **Decisiones que te tocaban a ti:** la regla del `.block()`, quitar los límites y el recorte de la fecha. Ninguna se tomó sin tu sí.

## Cómo se comprobó

| Qué | Cómo | Resultado |
|---|---|---|
| Todo | `.\mvnw.cmd -q clean verify` | `EXIT=0`: 615 unitarios y 157 IT, 0 fallos |
| Mismo mensaje dos veces | `OrderDeliveredConsumerIT`, también con microsegundos | Versión 0 las dos veces |
| Inválidos a la DLQ sin reintentos | `OrderDeliveredErrorsIT` con topics propios | 1 mensaje en la DLQ, mismos bytes y clave, `INVALID_MESSAGE` |
| El consumidor no se para | 7 errores seguidos y después un mensaje válido | El válido se guarda; con la mutación del `onErrorResume`, 7 de 8 IT fallan |
| *Tombstone* | IT que lee la DLQ real | Llega con valor `null`, una sola vez |
| Categoría en minúsculas | IT de punta a punta | `"hygiene"` → `POST /returns` da 422 `EXCLUDED_CATEGORY` |
| A mano | Perfil `local` con `kafka-console-producer.sh` | `order-2001` enviado dos veces: guardado una vez, versión 0, categorías en mayúsculas y fecha recortada a `.123Z`. Pedido sin líneas y texto que no es JSON: los dos en `orders.delivered.dlq` con sus cabeceras. Jabón → 422; zapatillas → 201. Kafka parado 15 s: la API responde 200; al volver, el consumidor recupera la partición y guarda `order-2004` |
| Harness | `reviewer`, 2 vueltas | Vuelta 1: `CAMBIOS NECESARIOS` (2 MEDIA). Vuelta 2: `APROBADO`, 4 BAJA |

Detalle de cada hecho: [`docs/harness/tracker.md`](../harness/tracker.md).

## Preguntas de repaso

Contesta con tus palabras, como si estuvieras en la entrevista. Después las corregimos juntos.

1. ¿Qué significa que Kafka entregue *at-least-once*? ¿Cómo hemos hecho idempotente el consumidor, y por qué hacía falta recortar la fecha a milisegundos?
2. ¿Qué es una DLQ? ¿Por qué un JSON corrupto va directo a la DLQ y un corte de MongoDB se reintenta antes? ¿Qué lleva el mensaje de la DLQ y para qué sirve cada parte?
3. Compara el consumidor imperativo con el reactivo: qué se gana y qué se pierde con cada uno (el `.block()`, los reintentos, la DLQ y el momento en que se confirma el *offset*). ¿Por qué el reactivo puede perder un mensaje si la app se cae?
4. ¿Qué pasa en un consumidor reactivo si un error llega al `Flux` principal? ¿Qué hemos hecho para que no ocurra, y cómo lo comprobó el `tester`?
5. ¿Qué es un *tombstone*? ¿Por qué nuestro consumidor lo perdía aunque la función decía `Message<byte[]>`, y cómo se corrigió?
