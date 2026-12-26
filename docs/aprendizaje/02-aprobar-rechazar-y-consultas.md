# Etapa 2 · Aprobar, rechazar y consultar devoluciones

## Qué hemos construido

El equipo de soporte ya puede **decidir** sobre una devolución, y cualquiera puede **consultarlas**.

1. `POST /returns/{id}/approve` y `POST /returns/{id}/reject` (con un motivo) pasan una devolución de `REQUESTED` a `APPROVED` o `REJECTED`. Cada uno es un *command* con su handler.
2. Si la devolución no está en `REQUESTED`, la respuesta es **409** `INVALID_TRANSITION`, con el estado actual.
3. Si dos peticiones la cambian a la vez, solo gana una: la otra recibe **409** `VERSION_CONFLICT` gracias a `@Version`.
4. `GET /returns/{id}` y `GET /orders/{id}/returns` son *queries*: handlers que solo leen, a través de un port que no tiene `save`.
5. Un error inesperado sale ahora como **500 con Problem Details**, sin el mensaje interno (era un pendiente de la etapa 1).

Pasó por los tres agentes en dos vueltas: el `reviewer` encontró un fallo MEDIA (motivos "invisibles") y, al escribir su test, salió a la luz otro (la lista cortada a medias).

## Conceptos

### Máquina de estados en el dominio
- **Qué es:** las transiciones permitidas (`REQUESTED → APPROVED | REJECTED`) viven en `ReturnRequest.approve()` y `reject(motivo)`. Cada una **devuelve un objeto nuevo** y conserva la `version`; si la transición no vale, lanza `InvalidReturnTransitionException`.
- **Por qué aquí:** el controlador y el handler no deciden qué estado puede pasar a cuál. Si mañana se añade `APPROVED → REFUNDED` (etapa 3), se cambia en un único sitio, y los tests del dominio lo prueban sin Spring ni base de datos.
- **¿Aprobar dos veces da 200 o 409?** Elegimos **409**: repetir una transición es una transición no permitida. La alternativa (200 *idempotente*: "ya estaba aprobada, todo bien") es razonable para reintentos de red; lo importante es decidirlo y documentarlo.
- **Frase para la entrevista:** *"Las reglas de estado viven en la entidad, que es inmutable: cada transición devuelve un objeto nuevo. Una transición no permitida es un 409 Conflict: la petición está bien formada, pero choca con el estado actual del recurso."*

### Bloqueo optimista con `@Version`
- **Qué es:** cada documento lleva un número de versión. Al guardar, Spring Data hace algo como "actualiza **si** la versión sigue siendo 0, y ponla a 1". Si otro proceso ya la cambió, no se actualiza nada y salta `OptimisticLockingFailureException`.
- **"Optimista"** porque no bloquea nada por adelantado: confía en que los choques son raros y los detecta al final. El *pesimista* bloquearía el documento al leerlo, y los demás esperarían.
- **Qué evita:** el *lost update* (actualización perdida). Sin `@Version`, dos personas que leen `REQUESTED` a la vez guardarían las dos, y la segunda pisaría la decisión de la primera sin que nadie se enterara.
- **El adapter traduce la excepción** a `ConcurrentReturnUpdateException`, del dominio, conservando la causa. Así ni el handler ni el controlador saben que hay MongoDB detrás.
- **No se reintenta:** al releer, la devolución ya no estaría en `REQUESTED` y saldría otro 409. Mejor decírselo al cliente.
- **Frase para la entrevista:** *"Con bloqueo optimista guardo con la versión que leí; si alguien se me adelantó, el guardado falla y devuelvo 409 en vez de pisar su cambio. Es lo mejor cuando los conflictos son raros, porque nadie espera a nadie."*

### `If-Match` y `ETag`: lo que no hicimos
- Hoy el 409 por versión solo aparece cuando dos peticiones **se cruzan en el servidor**, porque la versión que se compara es la que el propio servidor acaba de leer. El cliente no manda la versión que vio.
- **Por qué importa:** alguien abre la devolución, se va a comer y, al volver, decide con lo que tiene en pantalla. Si entretanto otra persona cambió algo que **no** es el estado (en la etapa 3 podría ser, por ejemplo, el importe), el servidor aceptará su decisión aunque la haya tomado con una foto vieja. Con las transiciones de esta etapa no pasa, porque cualquier cambio deja la devolución fuera de `REQUESTED` y el servidor responde 409 `INVALID_TRANSITION`.
- **La solución estándar de HTTP:** el `GET` devuelve la versión en la cabecera `ETag`, y el cliente la manda de vuelta en `If-Match`. Si no coincide, **412 Precondition Failed**. Queda fuera de esta etapa (§10 de la spec).
- **Frase para la entrevista:** *"Para que el bloqueo optimista proteja también al usuario que decide con datos viejos, expongo la versión como `ETag` y exijo `If-Match` en las escrituras."*

### CQRS (ligero)
- **Qué es:** *Command Query Responsibility Segregation*. Los casos de uso que **cambian** datos (`ApproveReturnCommandHandler`, `RejectReturnCommandHandler`) están separados de los que **leen** (`GetReturnQueryHandler`, `ListOrderReturnsQueryHandler`, en el paquete `application.query`).
- **La separación se nota en el tipo:** las queries dependen de `ReturnQueryPort`, que solo tiene `findById` y `findByOrderId`. Aunque alguien quisiera, desde una query **no se puede escribir**: no hay método para hacerlo. Es también el principio de *segregación de interfaces* (la I de SOLID).
- **"Ligero"** porque lectura y escritura comparten la colección `returns`. El CQRS "completo" tendría un modelo de lectura propio (otra colección o una vista ya preparada para pantalla), actualizado con eventos. Aquí no compensa: es más complejo y la lectura dejaría de estar al día al instante (*consistencia eventual*).
- **Frase para la entrevista:** *"Separo commands y queries en handlers distintos, y las queries usan un port de solo lectura. No he separado la base de datos porque no hacía falta, pero con esta separación podría hacerlo sin tocar los commands."*

### Un `Flux` en streaming y el JSON cortado (el hallazgo B3)
- **Qué pasó:** `GET /orders/{id}/returns` devolvía el `Flux` tal cual, y WebFlux lo envía **por trozos**: la cabecera `200 OK` sale con la primera devolución. Con un documento corrupto en segundo lugar, el error llegaba cuando el 200 ya se había enviado. El servidor no puede "desenviar" la cabecera, así que corta la conexión: el cliente recibe `[{...}` sin `]` (`PrematureCloseException`).
- **Cómo se vio:** el `tester` escribió `CorruptReturnDocumentIT` **antes** del arreglo y guardó la respuesta cruda: `200`, `transfer-encoding: chunked`, el array a medias. Con una sola devolución (`GET /returns/{id}`) no pasaba: no hay streaming, y el error llega antes de responder.
- **El arreglo:** `collectList()`. Se reúne la lista entera y después se responde; si algo falla, el `@ExceptionHandler` aún puede responder un 500 con Problem Details. Un pedido tiene pocas devoluciones, así que no cuesta nada.
- **Frase para la entrevista:** *"Con un `Flux` en streaming, la cabecera sale con el primer elemento; un error después ya no puede ser un 500. Para listas pequeñas, `collectList()`; para listas grandes, streaming, pero aceptando que el error llegue como conexión cortada."*

### Validar lo mismo en dos capas (los hallazgos del motivo "en blanco")
- **El problema:** el contrato OpenAPI (`@Pattern`), el mapper de la API y el dominio comprobaban "el motivo no está en blanco"... y cada uno entendía otra cosa por "espacio":
  - el `\s` de las expresiones regulares de Java solo ve espacio, tabulador y saltos de línea;
  - `String.isBlank()` usa `Character.isWhitespace`, que incluye U+2003 (espacio largo) pero **excluye a propósito** U+00A0 (el espacio "sin salto" que pega Word);
  - `Character.isSpaceChar` sí incluye U+00A0.
- **Las consecuencias:** un motivo de U+2003 pasaba el contrato y el dominio lo rechazaba con `IllegalArgumentException` → **500** (lo vio el `implementer`). Un motivo de U+00A0 pasaba **todo** → 200 y una devolución rechazada para siempre con un motivo invisible (lo vio el `reviewer`, hallazgo MEDIA).
- **El arreglo:** **una sola definición** en el dominio, `ReturnRequest.isBlankRejectionReason`, que cuenta como espacio lo que dicen `isWhitespace` **o** `isSpaceChar`, más los de ancho cero (U+200B, U+FEFF). El mapper de la API la reutiliza; no la copia. Además, el recorte de los extremos usa la misma regla y recorre por *code points*, para no partir un emoji (que en Java ocupa dos `char`).
- **Lo que queda:** caracteres de "formato" como U+2060 siguen contando como texto (B10). Cerrarlo del todo sería cambiar la spec; está en el tracker.
- **Frase para la entrevista:** *"Si una regla se valida en dos capas, las dos tienen que usar la misma definición: la regla vive en el dominio y la API la reutiliza. Si no, lo que una deja pasar, la otra lo convierte en un 500."*

### El 500 genérico sin filtrar datos
- **Qué es:** un `@ExceptionHandler(Exception.class)` en `ApiExceptionHandler` convierte lo imprevisto en un 500 con Problem Details: `title` "Error interno" y un `detail` fijo. El mensaje de la excepción **no** va al cliente (podría llevar una URL de conexión, un nombre de clase...); va al log, con la traza, el método y la ruta, sin el cuerpo de la petición.
- **No tapa los errores de Spring:** Spring elige el `@ExceptionHandler` cuyo tipo está **más cerca** de la excepción. `ServerWebInputException` (400), `ResponseStatusException` (404 de ruta inexistente), `MethodNotAllowedException` (405)... tienen su método en la clase padre, así que `Exception.class` solo recibe el resto. `ApiErrorsIT` lo demuestra con la aplicación entera.
- **Frase para la entrevista:** *"Un error 500 le dice al cliente que algo ha ido mal, no por qué: el detalle va al log. Si no, regalas información sobre tu sistema a quien la busque."*

### Un test de concurrencia que no depende de la suerte
- **El test:** `approving_and_rejecting_at_the_same_time_only_one_wins` lanza "aprobar" y "rechazar" a la vez con `WebClient` y `Mono.zip`, y comprueba con `StepVerifier` (sin `.block()`): **exactamente un 200 y un 409**, y que MongoDB tiene el estado del ganador.
- **Por qué es estable:** no comprueba **quién** gana ni **qué** 409 recibe el otro, solo lo que siempre es verdad. Se repitió 100 veces sin un fallo: ganó aprobar 60 veces y rechazar 40; el perdedor recibió `VERSION_CONFLICT` 97 veces (las dos leyeron `REQUESTED`: `@Version` salvó la situación) e `INVALID_TRANSITION` 3 (la segunda leyó cuando la primera ya había guardado).
- **El test determinista va aparte:** otro IT lee dos copias de la misma devolución por el port, guarda la primera y comprueba que la segunda da `ConcurrentReturnUpdateException`. Ese no depende de cómo se crucen los hilos.
- **Frase para la entrevista:** *"Para la concurrencia hago dos tests: uno determinista, que provoca el conflicto paso a paso, y otro de carrera real que comprueba solo los invariantes, repetido muchas veces."*

### El harness en esta etapa
- **Spec antes que código, y aclaraciones con tu permiso:** las dos aclaraciones de la vuelta 2 (qué es "en blanco" y el `collectList()`) se escribieron en la spec con fecha y tu aprobación.
- **TDD en la vuelta 2:** el `tester` escribió primero los tests de M1 y B3 y los vio fallar (`expected:<400> but was:<200 OK>`; `expected:<500> but was:<200 OK>`); después el `implementer` corrigió. Un test, el de `GET /returns/{id}` corrupto, **pasó antes del arreglo**: demostró que esa parte de B2 no era un fallo.
- **El orquestador comprueba, no se fía:** repitió cada `clean verify`, sumó los tests de los informes, confirmó con `jshell` los hallazgos del Unicode y del UUID y comprobó con `find` que cada agente se quedó en su carpeta.
- **`unproven` también es una respuesta:** que el log de las `ErrorResponse` 5xx se escriba (B6) no tiene test, y el tracker lo dice.

## Cómo se comprobó

| Qué | Cómo | Resultado |
|---|---|---|
| Todo | `.\mvnw.cmd -q clean verify` | `EXIT=0`: 282 unitarios y 83 IT, 0 fallos |
| Transiciones y 409 | `ApproveRejectReturnIT` con MongoDB real | 200, 404, 400 y 409 `INVALID_TRANSITION`; `version: 1` en MongoDB |
| Bloqueo optimista | Dos copias por el port + carrera HTTP ×100 | `ConcurrentReturnUpdateException`; siempre un 200 y un 409 |
| Queries | `ReturnQueriesIT` | Orden por `requestedAt` y por id; `[]` si no hay o no existe el pedido |
| Motivos "invisibles" | Tests con U+2003, U+00A0, U+202F, U+200B... antes y después del arreglo | 200 → 400 |
| Lista con un documento corrupto | `CorruptReturnDocumentIT`, antes y después del arreglo | 200 cortado → 500 con Problem Details |
| A mano | Perfil `local` | `approve` 200; otra vez 409; `GET` 200; motivo `\u00A0\u00A0` → 400 |
| Harness | `reviewer`, 2 vueltas | `CAMBIOS NECESARIOS` → `APROBADO` |

Detalle de cada hecho: [`docs/harness/tracker.md`](../harness/tracker.md).

## Preguntas de repaso

Contesta con tus palabras, como si estuvieras en la entrevista. Después las corregimos juntos.

1. ¿Qué es el bloqueo optimista? ¿Qué problema evita en nuestra API y qué responde el servicio cuando lo detecta? ¿En qué se diferencia del bloqueo pesimista y cuándo elegirías cada uno?
2. Aprobar una devolución que ya está aprobada da 409. ¿Por qué 409 y no 400 o 422? ¿Qué ventajas tendría responder 200 (idempotente)?
3. ¿Qué es CQRS? ¿Cómo lo hemos aplicado aquí y por qué decimos que es "ligero"? ¿Qué ganarías y qué perderías con un modelo de lectura separado?
4. Explica por qué la lista de devoluciones de un pedido con un documento corrupto respondía 200 con el JSON cortado, y por qué `GET /returns/{id}` no tenía ese problema. ¿Cómo se arregló?
5. Un motivo de rechazo hecho solo de espacios "sin salto" (U+00A0) se aceptaba. ¿Por qué no lo paraba `isBlank()`? ¿Por qué el arreglo pone la definición de "en blanco" en el dominio y no en la API?
