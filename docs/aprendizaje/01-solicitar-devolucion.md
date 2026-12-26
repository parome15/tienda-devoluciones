# Etapa 1 · Solicitar una devolución

## Qué hemos construido

La **primera rebanada vertical**: un cliente pide la devolución de productos de un pedido entregado con `POST /returns`, y la petición atraviesa todas las capas hasta MongoDB.

1. La API comprueba la **forma** de la petición (contrato OpenAPI) y la convierte en un `RequestReturnCommand`.
2. El handler carga el pedido y pasa la **cadena de validadores** (reglas R1–R6 de la spec).
3. Si todo está bien, crea la `ReturnRequest` en estado `REQUESTED`, con el importe calculado con los precios del pedido, y la guarda en MongoDB.
4. Publica el evento de dominio `ReturnRequested` y responde **201** con `Location: /returns/{id}`.
5. Si algo falla, responde con **Problem Details**: 400 (petición mal formada), 404 (no existe el pedido) o 422 (regla de negocio incumplida, con la propiedad `rule`).

Es la primera etapa que pasó por los tres agentes: `implementer` → `tester` → `reviewer`, en dos vueltas.

## Conceptos

### Records inmutables y value objects
- **Qué es:** `Order`, `ReturnRequest`, `Money`, `OrderId`... son `record`: sus campos no cambian. El constructor compacto valida (no hay un `Money` negativo ni un pedido `DELIVERED` sin fecha). Las listas se copian con `List.copyOf`, para que nadie las modifique desde fuera.
- **Por qué aquí:** un objeto que no puede estar en un estado inválido no hay que volver a comprobarlo en cada sitio. Y un objeto inmutable se puede compartir entre hilos sin miedo, algo importante en WebFlux, donde una petición puede saltar de hilo.
- **`Money` con `BigDecimal`:** `double` guarda los decimales en binario y no puede representar exactamente la mayoría: en Java, `0.1 + 0.2` da `0.30000000000000004`. Con `BigDecimal` no hay sorpresas, y además fijamos 2 decimales.
- **Frase para la entrevista:** *"Modelo las entidades como records inmutables que se validan al construirse: si el objeto existe, es válido. Para el dinero, `BigDecimal` en un value object, nunca `double`."*

### Ports y adapters (arquitectura hexagonal)
- **Qué es:** el dominio define la interfaz que necesita (`ReturnRepositoryPort.findByOrderId(OrderId)`), en su idioma y devolviendo `Mono`/`Flux`. La infraestructura la implementa (`ReturnRepositoryAdapter`) con un `ReactiveMongoRepository`, un `ReturnDocument` y un mapper de **MapStruct**.
- **Por qué aquí:** los validadores no saben que existe MongoDB. En sus tests unitarios el port es un mock de BDDMockito, y si un día cambiamos de base de datos, solo cambia el adapter.
- **Frase para la entrevista:** *"El handler depende de un port, no de MongoDB. El adapter traduce entre el documento de la base de datos y el objeto de dominio."*

### Chain of Responsibility con Reactor
- **Qué es:** cada regla vive en su `*Validator`, que devuelve `Mono<Void>`: vacío si pasa, `Mono.error(...)` si no. Spring inyecta la lista ordenada por `@Order` y el handler los encadena con `then(Mono.defer(...))`. **El primer error corta la cadena**: los validadores siguientes no se ejecutan.
- **El orden importa:** primero lo barato (el estado del pedido, la fecha, la categoría) y al final R6, que necesita leer de MongoDB las otras devoluciones del pedido.
- **Por qué `Mono.defer`:** sin él, el validador se *construiría* al montar la cadena. Con `defer`, solo se ejecuta si llega su turno.
- **Frase para la entrevista:** *"Cada regla de negocio es un validador independiente que se prueba solo. Se encadenan y cortan en el primer fallo, y añadir una regla es añadir una clase."*

### CQRS: el command
- **Qué es:** `RequestReturnCommand` es un `record` con lo que pide el cliente, y `RequestReturnCommandHandler` es quien cambia el estado. Las *queries* (leer una devolución, listar las de un pedido) llegan en la etapa 2, con sus `*View`.
- **Defensa en profundidad:** el command rechaza un producto repetido en su constructor, aunque la API ya lo pare con un 400. Así la capa de aplicación se defiende sola, venga el command de HTTP o, en el futuro, de Kafka.

### Observer: `ApplicationEventPublisher`
- **Qué es:** el handler publica `ReturnRequested` y no sabe quién lo escucha. En esta etapa nadie lo escucha; en la etapa 3 un listener de infraestructura lo enviará a Kafka.
- **Riesgo que vio el `reviewer`:** el evento se publica después de guardar. Si en el futuro un listener síncrono lanza una excepción, la devolución ya estará guardada y el cliente recibirá un 500. Y si se publica en Kafka y Kafka está caído, el evento se pierde. La solución profesional es el patrón **Transactional Outbox** (etapa 3).

### Contract-first con OpenAPI y los códigos HTTP
- **Qué es:** primero se escribe `returns-api.yaml`; openapi-generator genera la interfaz reactiva y los DTOs en cada compilación, y el controlador la implementa. El contrato es la fuente de verdad: si no coinciden, no compila.
- **400, 404 o 422:**
  - **400:** la petición está mal formada y se sabe sin mirar la base de datos (falta un campo, `quantity: 0` o `100`, un `reason` que no existe). La para Bean Validation, que el generador saca del contrato (`@Max(99)`).
  - **404:** el recurso del que hablas no existe (el pedido).
  - **422:** la petición está bien formada, pero incumple una regla de negocio (plazo vencido, categoría excluida...).
- **Problem Details (RFC 9457):** un formato estándar de error (`title`, `status`, `detail` y propiedades propias, como `rule`), con `Content-Type: application/problem+json`. Spring 7 omite `"type": "about:blank"` porque es el valor por defecto.
- **Frase para la entrevista:** *"Con contract-first, el contrato OpenAPI manda: genero la interfaz y los DTOs, así el código no se aparta del contrato. Los errores van con Problem Details: 400 de forma, 404 de existencia y 422 de negocio."*

### `@Version` y el *upsert* de los datos de ejemplo
- **Qué es:** `@Version` es el bloqueo optimista. Cada documento lleva un número de versión, y al guardar Spring Data comprueba que nadie lo ha cambiado entretanto.
- **La trampa:** con versión `null`, Spring Data cree que el documento es nuevo y hace un *insert*. Al arrancar por segunda vez daría "clave duplicada". Por eso el cargador lee primero el pedido y copia su versión.
- **Lo veremos de verdad en la etapa 2,** con el `409` al aprobar dos veces la misma devolución.

### Un `Mono` no hace nada hasta que alguien se suscribe
- **Qué es:** en WebFlux, quien se suscribe a la cadena que devuelve el controlador es el propio framework. Pero el cargador de datos de ejemplo escucha `ApplicationReadyEvent`, que es un método `void`: alguien tiene que llamar a `subscribe()`.
- **Cómo se hizo:** la cadena vive en `Mono<Long> load()`, que se prueba con `StepVerifier`, y hay **un único** `subscribe()` en todo el código, con log de éxito y de error. Nunca `.block()`.

### El tiempo como dependencia: `Clock`
- **Qué es:** la hora no sale de `Instant.now()`, sino de un `Clock` inyectado.
- **Por qué aquí:** el límite de los 30 días se prueba con una hora fija: el día 30 exacto vale y 30 días y 1 segundo, no. Con la hora real, el test pasaría o fallaría según el día.

### El desbordamiento de enteros (el hallazgo del `reviewer`)
- **Qué pasó:** R6 hacía `pedida + ya pedida > comprada` con `int`. Un `int` no pasa de 2.147.483.647, y si le sumas 1 da la vuelta y sale −2.147.483.648, sin ningún error. Con 1 camiseta ya pedida, pedir `2147483647` dejaba la suma en negativo, la regla la daba por buena y se guardaba un reembolso de unos 21.000 millones de euros.
- **Por qué nadie lo vio:** los 154 tests solo usaban cantidades normales. Los tests prueban lo que se te ocurre; la revisión encuentra lo que no se te ocurrió.
- **El arreglo, en dos capas:**
  1. En el contrato, `maximum: 99`: una cantidad absurda da 400 en la puerta.
  2. En la regla, comparar sin sumar: `pedida > comprada − ya pedida`, en `long`. Con `Math.addExact` tampoco desbordaría, pero lanzaría una excepción que llegaría como **500**, y el error es del cliente: le toca un 422.
- **Frase para la entrevista:** *"Cuando una suma usa datos del cliente, pienso en el desbordamiento. Lo limito en el contrato y, además, escribo la comparación para que no pueda desbordar."*

### Límite conocido: dos solicitudes a la vez
- **Qué pasa:** si llegan dos solicitudes del mismo pedido a la vez, las dos pueden leer "0 unidades ya pedidas" antes de que la otra se guarde, y pasar R6 las dos.
- **No se resuelve en esta etapa** (§10 de la spec). Soluciones posibles: `@Version` en el pedido, para que la segunda escritura falle, o un bloqueo por pedido.
- **Frase para la entrevista:** *"Comprobar y después guardar no es atómico: entre las dos cosas puede colarse otra petición. Es una *race condition*, y se resuelve con bloqueo optimista o con una operación atómica en la base de datos."*

### Testing por capas
| Qué | Herramienta | Sin |
|---|---|---|
| Dominio | JUnit + AssertJ | Mocks: es Java puro |
| Validadores y handler | BDDMockito + `StepVerifier` | Spring y base de datos |
| Controlador | `WebTestClient.bindToController` | El contexto de Spring Boot |
| De punta a punta | Testcontainers (MongoDB real) + `WebTestClient` | Nada simulado |

- **Dependencias transitivas:** al mover `ReturnControllerTest` a `returns-api-rest`, 16 tests dieron `NoClassDefFoundError`. `json-path` llegaba a `returns-boot` "de regalo", dentro del starter de test de Spring Boot; en el otro módulo hubo que pedirla. `mvnw dependency:tree` enseña de dónde llega cada librería.

### El harness en esta etapa
- **Spec antes que código:** la escribió el orquestador y la aprobaste tú. Los cambios posteriores (`maximum: 99`) también pasaron por ti y quedaron anotados en la spec.
- **El `reviewer` encontró lo que 154 tests no vieron** (el desbordamiento), y también **se equivocó** una vez: dijo, leyendo el POM, que `-DskipTests` salta los IT. Ejecutándolo se vio que no. Un hallazgo se comprueba antes de aceptarlo, venga de quien venga.
- **TDD en la vuelta 2:** el `tester` escribió primero los 4 tests de los arreglos y los vio fallar (500 y 422 en vez de 400, `onComplete` en vez de `onError`); después el `implementer` arregló el código y se pusieron en verde.

## Cómo se comprobó

| Qué | Cómo | Resultado |
|---|---|---|
| Todo | `.\mvnw.cmd -q clean verify` | `EXIT=0`: 135 unitarios y 24 IT, 0 fallos |
| Las reglas R1–R6 | `RequestReturnIT` con MongoDB real | 201, 404 y un 422 por regla, sin guardar nada si falla |
| El límite de 30 días | `Clock` fijo | El día 30 vale; 30 días y 1 segundo, no |
| El desbordamiento | Test con `Integer.MAX_VALUE`, antes y después del arreglo | Pasaba la regla → ahora 422 |
| A mano | Perfil `local` y `POST /returns` | `order-1001`: 201 con 59,90 €; `order-1002`: 422 `RETURN_WINDOW_EXPIRED` |
| Harness | `reviewer`, 2 vueltas | `CAMBIOS NECESARIOS` → `APROBADO` |

Detalle de cada hecho: [`docs/harness/tracker.md`](../harness/tracker.md).

## Preguntas de repaso

Contesta con tus palabras, como si estuvieras en la entrevista. Después las corregimos juntos.

1. Las reglas de negocio están en cuatro validadores encadenados. ¿Qué patrón es? ¿Por qué R6 va la última? ¿Qué ganas frente a un único método con muchos `if`?
2. ¿Qué diferencia hay entre un 400, un 404 y un 422? Pon un ejemplo de cada uno con nuestra API.
3. Explica el fallo que encontró el `reviewer` con `quantity: 2147483647`. ¿Por qué se arregló en dos sitios? ¿Por qué no se usó `Math.addExact`?
4. ¿Por qué el validador del plazo usa un `Clock` inyectado y no `Instant.now()`? ¿Cómo se prueba el día 30?
5. Si dos clientes piden a la vez la devolución de la última camiseta de un pedido, ¿qué puede pasar? ¿Cómo lo arreglarías?
