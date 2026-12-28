# Tracker de hechos

Registro compartido por el orquestador y los agentes. Separa lo **comprobado** de lo **supuesto**, para que nadie construya sobre algo que no se ha visto funcionar.

| Estado | Significa | Requisito |
|---|---|---|
| `confirmed` | Lo hemos visto funcionar | Comando ejecutado y resultado real |
| `suspected` | Creemos que es así | Una razón, pero sin comprobar |
| `unproven` | No lo sabemos | Pendiente de comprobar |

Un hecho `suspected` o `unproven` nunca se usa como si fuera `confirmed`.

## Etapa 0 · Esqueleto y harness

| Hecho | Estado | Evidencia |
|---|---|---|
| El proyecto multimódulo compila con Java 25 y Spring Boot 4.2.1 | `confirmed` | `.\mvnw.cmd -q verify` → código 0 |
| `returns-domain` no puede depender de Spring (Maven Enforcer) | `confirmed` | Añadiendo `spring-context` al dominio: `validate` falla con "returns-domain no puede depender de Spring, MongoDB ni Kafka"; sin ella, pasa |
| El wrapper usa `JAVA_HOME` y falla con un mensaje claro si no es válido | `confirmed` | `JAVA_HOME=C:\no-existe` → "The JAVA_HOME environment variable is not defined correctly" |
| Un JDK anterior al 25 falla con "Este proyecto necesita Java 25" | `confirmed` | Con `JAVA_HOME` en el JDK 18.0.2.1: `validate` falla con "Este proyecto necesita Java 25. Revisa JAVA_HOME." |
| `mvnw` se puede ejecutar en Linux o Mac | `confirmed` | `git ls-files -s mvnw` → `100755` (antes `100644`, sin permiso de ejecución) |
| Kafka sigue `healthy` con otro puerto (`KAFKA_PORT=9095`) | `confirmed` | `docker compose ps`: `Up (healthy)`. La sospecha del revisor final no se reproduce |
| Actuator expone `liveness` y `readiness` en local (Spring Boot 4.2) | `confirmed` | `/actuator/health` → `groups: [liveness, readiness]`; `/actuator/health/liveness` y `/readiness` → 200 `UP` |
| MongoDB y Kafka con versiones fijas (`mongo:8`, `apache/kafka:4.4.0`) | `confirmed` | `docker compose ps`: los dos `healthy`; `ContainersSmokeIT` en verde |
| Todos los módulos tienen JUnit, AssertJ, BDDMockito y `StepVerifier` sin romper la regla del dominio | `confirmed` | Test temporal en `returns-domain`: sin las dependencias, "package org.assertj.core.api does not exist"; con ellas, `Tests run: 1, Failures: 0`. Test borrado después |
| La aplicación arranca y `/actuator/health` responde `UP` | `confirmed` | `HealthEndpointTest`: `Tests run: 1, Failures: 0`. Arranque real con el perfil `local`: "Netty started on port 8080", `status: UP` |
| Testcontainers levanta MongoDB 8 y Kafka | `confirmed` | `ContainersSmokeIT`: `Tests run: 1, Failures: 0, Errors: 0` |
| Sin Docker, los IT fallan rápido y con un mensaje claro | `confirmed` | Con Docker Desktop cerrado: falla en 12 s con "Could not find a valid Docker environment" |
| Simular "sin Docker" con un `DOCKER_HOST` inválido no sirve | `confirmed` | Testcontainers vuelve a la estrategia guardada en `~/.testcontainers.properties` (npipe) y el test pasa |
| `docker compose up -d` deja MongoDB y Kafka en `healthy` | `confirmed` | `docker compose ps`: los dos `Up (healthy)` en 13 s |
| Los agentes `implementer`, `tester` y `reviewer` se cargan en Claude Code | `confirmed` | Sesión nueva abierta en esta carpeta (2026-12-26): la herramienta Agent ofrece los tipos `implementer`, `tester` y `reviewer` con la descripción y las herramientas de su frontmatter (`reviewer`: solo Read, Grep y Glob) |
| Las skills `task-flow`, `build-and-test` y `new-use-case` se cargan en Claude Code | `confirmed` | Misma sesión: aparecen en la lista de skills y `task-flow` se invoca y devuelve su contenido |

## Etapa 1 · Solicitar devolución

| Hecho | Estado | Evidencia |
|---|---|---|
| La spec de la etapa 1 está aprobada | `confirmed` | Pau: "Apruebo la spec" (2026-12-26) |
| El código de producción de la etapa 1 compila, con los tests | `confirmed` | `.\mvnw.cmd -q test-compile` → `EXIT=0` (repetido por el orquestador después del `implementer`) |
| El dominio sigue sin Spring y no hay `.block()` en producción | `confirmed` | `grep` en `returns-*/src/main`: ningún `import org.springframework` en `returns-domain`, ningún `.block(`, un solo `subscribe(` (en `SampleOrdersLoader`) |
| `HealthEndpointTest` falla ahora sin MongoDB | `confirmed` | Lo vio el `implementer`: timeout de 5 s en `/actuator/health` con `Connection refused` en `localhost:27017` |
| `HealthEndpointTest` pasa a ser `HealthEndpointIT` con MongoDB de Testcontainers y pasa | `confirmed` | `HealthEndpointIT` en `failsafe-reports`: 0 fallos |
| Un `@Valid` sobre `Mono<...>`, un JSON mal formado y un `reason` desconocido dan 400 con Problem Details | `confirmed` | `ReturnControllerTest` y `RequestReturnIT` en verde |
| El índice de `returns.orderId` se crea en MongoDB | `confirmed` | `RequestReturnIT`; el mismo test, buscando el índice en `customerId`, falla |
| Los tests de la etapa 1 pasan: 131 unitarios y 23 IT | `confirmed` | `.\mvnw.cmd -q verify` → `EXIT=0` (repetido por el orquestador); la suma de `tests` en los `TEST-*.xml` de surefire y failsafe da 154 |
| Los tests delicados se han visto fallar antes de darlos por buenos | `confirmed` | El `tester` cambió la expectativa: día 30 → `expected: onError(); actual: onComplete()`; REJECTED → `Status expected:<422> but was:<201>`; importe → `expected 29.98 but was 29.97` |
| Spring 7 no incluye `"type": "about:blank"` en el Problem Details | `confirmed` | `RequestReturnIT` comprueba `doesNotExist`; según RFC 9457 §3.1.1, si falta, vale `about:blank` |
| El test del controlador está en `returns-boot` y no en `returns-api-rest` | `confirmed` | `returns-api-rest` no tiene `spring-test`; el `tester` no puede tocar el POM |
| Un `RequestReturnCommand` con un producto repetido que no pase por la API acabaría en 500 | `suspected` | Lo razona el `tester`; hoy no se puede reproducir por HTTP (la API da 400) |
| `install -DskipTests` sigue ejecutando los IT (Failsafe no respeta `skipTests`) | `confirmed` | `.\mvnw.cmd -pl returns-boot install -DskipTests`: Surefire dice "Tests are skipped", pero `failsafe:3.6.1:integration-test` ejecuta `Tests run: 23`. El `reviewer` decía que era falso leyendo el POM: rechazado con esta evidencia. Fuera del alcance de la etapa |
| R6 se puede saltar por desbordamiento de `int` (`quantity: 2147483647` con 1 unidad ya pedida) | `confirmed` | `ReturnableQuantityValidator.java:65` suma dos `int`; `jshell`: `Integer.MAX_VALUE + 1 > 3` → `false`. El contrato no tiene `maximum` en `quantity`. Hallazgo ALTA del `reviewer` |

| El desbordamiento de R6 está corregido (resta en `long`) | `confirmed` | `huge_quantity_does_not_overflow_and_is_rejected`: antes del arreglo, `expected: onError(); actual: onComplete()`; después, verde |
| `quantity` > 99 da 400 sin llegar al handler | `confirmed` | `quantity_100_is_400` y `RequestReturnIT.quantity_100_is_400_and_nothing_is_stored`: antes del arreglo, 500 y 422; después, 400 |
| `RequestReturnCommand` rechaza un producto repetido; por HTTP sigue siendo 400 | `confirmed` | `command_rejects_repeated_product` (antes: "Expecting code to raise a throwable") y `repeated_product_is_400` en verde |
| `ReturnControllerTest` vive en `returns-api-rest` | `confirmed` | Movido; necesitó `spring-test` y `json-path` (scope test). Sin `json-path`: 16 errores `NoClassDefFoundError: com/jayway/jsonpath/...` |
| Toda la etapa 1 en verde tras la vuelta 2 | `confirmed` | `.\mvnw.cmd -q clean verify` → `EXIT=0`; surefire: domain 51, application 38, infrastructure 12, api-rest 31, boot 3; failsafe 24; 0 fallos y 0 errores |
| La API funciona a mano con el perfil `local` | `confirmed` | `docker compose up -d --wait` y `spring-boot:run` con `local`: "Cargados 4 pedidos de ejemplo". `POST /returns` de `order-1001` (zapatillas) → 201, `Location: /returns/{id}`, `refundAmount` 59.90 EUR; `order-1002` → 422 `RETURN_WINDOW_EXPIRED` en `application/problem+json`; 4 camisetas → 422 |

**Pendientes BAJA de la etapa 1** (no bloquean):
- El Problem Details de un error inesperado (500) no sale con el formato estándar: falta un `@ExceptionHandler` genérico.
- Las categorías excluidas distinguen mayúsculas; revisar en la etapa 4, cuando los pedidos lleguen de otro servicio.
- El evento se publica en `doOnNext` tras guardar; un listener que falle en la etapa 3 daría 500 con la devolución ya guardada (Outbox, etapa 3).
- La aserción de `errors` en `ReturnControllerTest:151-153` compara texto literal del JSON; mejor con `jsonPath` o deserializando.
- Saltar los IT necesita `-DskipITs` además de `-DskipTests`; el porqué no está claro. La instrucción de `CLAUDE.md` (`install -DskipTests`) ejecuta los IT y necesita Docker.
- `returns-api-rest` no tiene implementación de SLF4J en los tests ("No SLF4J providers were found"): los logs no se ven.

### Primera revisión del `reviewer` (etapa 1)

- **Vuelta 1:** `CAMBIOS NECESARIOS`, con 1 ALTA (desbordamiento en R6), 0 MEDIA y 6 BAJA:
  2. `ReturnControllerTest` está en `returns-boot`, no en `returns-api-rest`.
  3. `RequestReturnCommand` acepta productos repetidos si no pasa por la API (acabaría en 500).
  4. Falta `"type": "about:blank"` en el Problem Details, aunque es equivalente según la RFC.
  5. El evento se publica en `doOnNext`: un listener que falle en la etapa 3 daría un 500 con la devolución ya guardada.
  6. Las invariantes usan `IllegalArgumentException`; un error inesperado sale como 500 sin Problem Details.
  7. Las categorías excluidas distinguen mayúsculas.

  Rechazado con evidencia: "Failsafe respeta `-DskipTests`" (el `reviewer` lo retiró en la vuelta 2).
- **Pau decide:** corregir la ALTA con `maximum: 99` en `quantity` y las BAJA 2 y 3; aceptar la 4; las demás, al tracker.
- **Vuelta 2:** el `tester` escribe primero los 4 tests y los ve fallar; el `implementer` corrige; `clean verify` en verde. `reviewer`: `APROBADO`, con una BAJA (aserción de texto literal en `ReturnControllerTest`).

### Primera revisión del `reviewer` (etapa 0)

- **Vuelta 1:** `CAMBIOS NECESARIOS`, con 0 ALTA y 2 MEDIA:
  1. `CLAUDE.md` permitía `.block()` en los tests → corregido.
  2. Los módulos no tenían dependencias de test → añadidas en el POM padre.

  Se corrigió también, aunque era BAJA, que `CLAUDE.md` no mencionaba Spring en `returns-application`.
- **Vuelta 2:** `APROBADO`. Las dos MEDIA corregidas, sin efectos secundarios.
- **Hallazgos BAJA pendientes** (no bloquean):
  - El Enforcer solo protege `returns-domain`; nada impide que `application` o `api-*` dependan de `infrastructure`.
  - Las reglas de `settings.json` son de prefijo: `git -C . commit` no pide permiso, y `Read(./.env)` no impide leerlo por la terminal. Es un límite conocido del gate.
  - ~~`apache/kafka:latest` no es reproducible~~ → resuelto en la revisión final: `apache/kafka:4.4.0`.

### Revisión final de la rama `etapa-0` (revisor nuevo, sin contexto)

- **Corregido:**
  - `mvnw` sin permiso de ejecución;
  - Kafka con `latest`;
  - cuatro imprecisiones de la nota de aprendizaje (Failsafe, historia de KRaft, contenedores `static` compartidos y `@SpringBootConfiguration`).
- **Rechazado con evidencia:**
  - "liveness y readiness solo en Kubernetes": en Spring Boot 4.2 responden en local;
  - "Kafka unhealthy con otro puerto": no se reproduce.
- **Menores pendientes:**
  - `domain.md` dice que el build impide Lombok, pero el Enforcer no lo prohíbe;
  - el README usa el puerto 8080 fijo en el health check;
  - `returns-domain/pom.xml` empieza con BOM UTF-8.

## Etapa 2 · Aprobar, rechazar y consultar

| Hecho | Estado | Evidencia |
|---|---|---|
| La spec de la etapa 2 está aprobada | `confirmed` | Pau: "Apruebo la spec" (2026-12-26) |
| El código de producción de la etapa 2 compila | `confirmed` | `.\mvnw.cmd -q compile` → `EXIT=0` (repetido por el orquestador después del `implementer`, también tras el arreglo del motivo en blanco) |
| El dominio sigue sin Spring y no hay `.block()` en producción | `confirmed` | `grep` en `returns-*/src/main`: ningún `org.springframework` en `returns-domain`, ningún `.block(`, un solo `subscribe(` (el de `SampleOrdersLoader`, de la etapa 1) |
| Tres tests de la etapa 1 se rompen por los cambios de firma y la invariante de `rejectionReason` | `confirmed` | `implementer`: `test-compile` → salida 1 en `ReturnControllerTest` y `ReturnRestMapperTest`; `RepositoryAdaptersTest.finds_returns_of_an_order_in_any_status` → `IllegalArgumentException` (crea un `REJECTED` sin motivo). Los arregla el `tester` |
| Un motivo de rechazo hecho solo de U+2003 pasaba el `@Pattern` y acabaría en 500; corregido con `isBlank()` en `ReturnRestMapper` | `confirmed` | Lo vio el `implementer`. Test del controlador y del IT cambiados para esperar 500: `Status expected:<500 INTERNAL_SERVER_ERROR> but was:<400 BAD_REQUEST>`; restaurados, en verde |
| Los tests de la etapa 2 pasan: 259 unitarios y 78 IT | `confirmed` | `.\mvnw.cmd -q clean verify` → `EXIT=0` (repetido por el orquestador); suma de `TEST-*.xml`: surefire 259, failsafe 78, 0 fallos y 0 errores. Los `ERROR` del log son los de los tests del 500 genérico, esperados |
| Los tests delicados se han visto fallar | `confirmed` | Mutaciones del `tester`: 500 sin mensaje interno (`to contain: "s3cr3t"` falla), traducción de la excepción de versión (`but was: DataAccessResourceFailureException`), orden de la lista (`$[0].id expected:<…> but was:<…>`), concurrencia exigiendo `[200, 200]` (`Expecting actual: [200, 409]`) |
| Aprobar y rechazar a la vez: siempre un 200 y un 409, y MongoDB con el estado del ganador | `confirmed` | `@RepeatedTest(20)` en 5 ejecuciones del `tester`: 100/100; ganó aprobar 60 y rechazar 40; el perdedor recibió `VERSION_CONFLICT` 97 veces e `INVALID_TRANSITION` 3 |
| El 500 genérico no tapa el 404 de una ruta inexistente ni el 405 | `confirmed` | `ApiErrorsIT` (aplicación entera): ruta inexistente → 404; `DELETE /returns/{id}` y `GET /returns/{id}/approve` → 405 |
| Un motivo hecho solo de U+00A0 (o U+202F, U+2007) pasa la API y el dominio y queda como `REJECTED` con un motivo invisible | `confirmed` | `jshell`: para U+00A0, `@Pattern` → `true`, `isBlank()` → `false`, `strip()` no lo quita; `Character.isSpaceChar` → `true`. Hallazgo MEDIA (M1) del `reviewer` |
| `"  " + 500 caracteres + "  "` da 400 por HTTP aunque el dominio lo acepta | `suspected` | `@Size` mide antes del `strip()`; lo razona el `tester`. La API es más estricta, nunca da 500 |
| `UUID.fromString` acepta UUID "flojos" (`1-2-3-4-5`) | `confirmed` | `jshell`: `1-2-3-4-5 -> 00000001-0002-0003-0004-000000000005`. Que por HTTP dé 404 en vez de 400 sigue `suspected` (B4 del `reviewer`) |
| Un error a mitad de `GET /orders/{id}/returns` puede salir como 200 con el JSON cortado | `suspected` | El controlador devuelve el `Flux` en streaming y `handleUnexpected` no mira `isCommitted()` (B3 del `reviewer`). Sin reproducir |
| El arreglo de `isBlank()` en `ReturnRestMapper` lo hizo el `implementer`, no el `tester` | `confirmed` | El orquestador se lo encargó al `implementer` y lo compiló (`EXIT=0`) antes de lanzar al `tester` |
| B3 era real: con un documento corrupto después de uno válido, `GET /orders/{id}/returns` responde 200 y corta el JSON | `confirmed` | `CorruptReturnDocumentIT` (vuelta 2, antes del arreglo): `Status expected:<500> but was:<200 OK>`; respuesta cruda `200`, `transfer-encoding: chunked`, el array sin `]` y `PrematureCloseException` |
| `GET /returns/{id}` de un documento corrupto ya da 500 con Problem Details | `confirmed` | `getting_a_corrupt_document_is_500_problem_details` pasa antes del arreglo: B2 no se reproduce para la consulta de una sola devolución |
| M1 se reproduce de punta a punta: `{"reason":"\u00A0\u00A0"}` → 200 y la devolución queda rechazada | `confirmed` | `ApproveRejectReturnIT.reason_of_only_non_breaking_spaces_is_400_and_the_return_stays_requested`: `Status expected:<400 BAD_REQUEST> but was:<200 OK>`; 10 fallos en el dominio y 13 en api-rest con los tests nuevos |
| El `tester` no tocó `src/main` en la vuelta 2 | `confirmed` | `find returns-*/src/main returns-*/pom.xml -newer <spec editada antes de la vuelta>` → ningún fichero |
| M1, B3 y B6 corregidos; toda la etapa en verde tras la vuelta 2 | `confirmed` | `.\mvnw.cmd -q clean verify` → `EXIT=0` (repetido por el orquestador); surefire 282 y failsafe 83, 0 fallos y 0 errores. Los tests de la vuelta 2 que fallaban (M1 en dominio, mapper, controlador e IT; `CorruptReturnDocumentIT` de la lista) ahora pasan |
| El `implementer` no tocó `src/test` en la vuelta 2 | `confirmed` | `find returns-*/src/test -newer CorruptReturnDocumentIT.java` → ningún fichero |
| El `log.error` de las `ErrorResponse` 5xx (B6) se escribe | `unproven` | Sin test: no hay una petición HTTP normal que haga llegar una `ErrorResponse` 5xx a `handleUnexpected` |
| Algunos caracteres invisibles (U+200C, U+200D, U+2060, U+180E, U+00AD, U+3164, U+0085) siguen sin contar como "en blanco" | `confirmed` | `jshell`: para todos, `isWhitespace` → `false` e `isSpaceChar` → `false` (tipos 16 `FORMAT`, 5 y 15). Cumple la spec §2.1; cerrarlo sería un cambio de spec (B10) |
| La API de la etapa 2 funciona a mano con el perfil `local` | `confirmed` | `docker compose up -d --wait`, `install -DskipTests "-DskipITs"` y `spring-boot:run` con `local`: "Cargados 4 pedidos de ejemplo". `POST /returns` (camiseta de `order-1001`) → 201; `approve` → 200 `APPROVED`; otra vez → 409 `INVALID_TRANSITION` con `currentStatus: APPROVED`; `reject` de la aprobada → 409; `GET /returns/{id}` → 200; id inexistente → 404 "Devolución no encontrada"; `abc` → 400; `reject` con `"  Etiqueta arrancada  "` → 200 con el motivo recortado; `"\u00A0\u00A0"` → 400; `GET /orders/order-1001/returns` → 200 en orden; pedido inexistente → `[]`. Después, aplicación parada (puerto 8080 libre) y `docker compose stop` |
| El `requestedAt` de la respuesta de `POST /returns` lleva más decimales que el de `GET` | `confirmed` | A mano: POST `19:35:18.5052217Z`, GET `19:35:18.505Z`. MongoDB guarda milisegundos y el POST responde con el `Instant` del `Clock` antes de guardar. Viene de la etapa 1; BAJA, sin corregir |

### Primera revisión del `reviewer` (etapa 2)

- **Vuelta 1:** `CAMBIOS NECESARIOS`, con 0 ALTA, 1 MEDIA y 9 BAJA:
  - M1. Un motivo hecho solo de espacios no separables (U+00A0, U+202F, U+2007) se acepta: la devolución queda rechazada para siempre con un motivo invisible.
  - B1. `@Size` mide antes del `strip()` y en unidades UTF-16.
  - B2. Un documento de MongoDB que el dominio no acepta da 500 en su `GET`, en la lista del pedido y en cada `POST /returns` de ese pedido.
  - B3. Un error a mitad de la lista puede salir como 200 con el JSON cortado.
  - B4. Spring acepta UUID "flojos" y daría 404 en vez de 400.
  - B5. El `orderId` del `GET` no tiene límites en el contrato.
  - B6. Las `ErrorResponse` 5xx no van al log.
  - B7. Un cuerpo enorme en `/reject` está sin probar.
  - B8. Un `System.out.println` en `ApproveRejectReturnIT:425` y un test de eventos con cuatro comprobaciones.
  - B9. Falta la nota de aprendizaje (se escribe al final).
- **Pau decide** (2026-12-26): corregir M1 (una sola definición de "en blanco" en el dominio), B3 (`collectList()` en la lista) con un IT de B2 que lo demuestre, B6 (log de las `ErrorResponse` 5xx) y B8 (quitar el `println`). B1, B4, B5 y B7 quedan pendientes; B9 se hace al cerrar la etapa. Aclaraciones añadidas a la spec (§2.1 y §6).

### Segunda revisión del `reviewer` (etapa 2)

- **Vuelta 2:** `APROBADO`. M1, B3, B6 y B8 (`println`) corregidos; "en blanco" vive en un solo sitio (`ReturnRequest.isBlankRejectionReason`) y el mapper lo reutiliza. 0 ALTA, 0 MEDIA.
- **Pendientes BAJA de la etapa 2** (no bloquean):
  - B1. `@Size` mide antes del recorte y en unidades UTF-16 (300 emojis dan 400).
  - B2. Un documento corrupto hace fallar con 500 cada `POST /returns` de su pedido (R6 lee todas sus devoluciones); sin test.
  - B4. UUID "flojos" (`1-2-3-4-5`) darían 404 en vez de 400 por HTTP.
  - B5. El `orderId` de `GET /orders/{id}/returns` no tiene límites en el contrato.
  - B7. Un motivo de 1 MB en `/reject` está sin probar.
  - B8 (2.º punto). `ReturnDecisionEventsTest:54-73` hace cuatro comprobaciones por test.
  - B10. Caracteres invisibles de formato (U+2060, U+200D...) siguen contando como texto.
  - B11. El log de las `ErrorResponse` 5xx no tiene test (se puede con `OutputCaptureExtension` llamando al handler directamente).
  - B12. Tres comentarios de tests siguen hablando de `isBlank()`.
  - B13. Orden de imports en `CorruptReturnDocumentIT`.
- **Cierre:** nota `docs/aprendizaje/02-aprobar-rechazar-y-consultas.md` con 5 preguntas de repaso (B9 resuelto). Commit, fusión en `main` y push: pendientes de la decisión de Pau.

## Etapa 3 · Reembolso

| Hecho | Estado | Evidencia |
|---|---|---|
| La spec de la etapa 3 está aprobada | `confirmed` | Pau: "Apruebo la spec" (2026-12-27), en esta sesión |
| En `main` (`1017837`) no había nada de Kafka ni del cliente de pagos | `confirmed` | `git ls-files` y `grep` de `kafka`, `stream`, `resilience` y `webclient`: solo `docker-compose.yml`, los POM y `ContainersSmokeIT` |
| Spring Cloud 2026.0.1 es compatible con Spring Boot 4.2.1 | `confirmed` | El POM de `spring-cloud-dependencies:2026.0.1` declara `spring-boot.version` 4.2.1 (lo leyó el `implementer`); el proyecto compila con el binder de Kafka |
| El código de producción de la etapa 3 compila y los 282 unitarios anteriores siguen en verde | `confirmed` | `.\mvnw.cmd -q test` → `EXIT=0` (repetido por el orquestador); suma de `tests` en los `TEST-*.xml` de Surefire: 282, 0 fallos |
| El binder de Kafka no toma el broker de `@ServiceConnection`: hace falta `spring.kafka.bootstrap-servers` | `suspected` | El `implementer` lo deduce del bytecode de `KafkaBinderConfigurationProperties` |
| Los IT anteriores fallarán si no levantan Kafka (el envío es `sync: true`) | `suspected` | Razonamiento del `implementer`; sin ejecutar |
| El binder de Kafka no toma el broker de `@ServiceConnection`; con `spring.kafka.bootstrap-servers` en `@DynamicPropertySource`, sí | `confirmed` | IT temporal del `tester`: el `AdminClient` iba al contenedor y el `producer-1` a `localhost:9092` (`sent=false` en 41 s); con la propiedad, los IT reciben los mensajes |
| Sin Kafka en los IT, los de las etapas 1 y 2 fallan | `confirmed` | `clean verify` antes de tocar los tests: Failsafe 83, 14 errores (`Timeout on blocking read for 5000000000 NANOSECONDS`). Con `KafkaContainerSupport`, pasan |
| Tests de la etapa 3, vuelta 1: Surefire 450/0/0 y Failsafe 125 con 1 fallo (`KafkaDownIT`) | `confirmed` | `.\mvnw.cmd -q clean verify` del `tester` → salida 1; el orquestador sumó los `*.txt`: surefire 450/0/0, failsafe 125/1/0 |
| Con Kafka caído, `POST /returns` responde 201 pero tarda 60 s (el `AdminClient` del binder no está acotado) | `confirmed` | `KafkaDownIT`: `Expecting actual: 1M0.2287182S` (límite 15 s). En el log, el aprovisionamiento del topic reintenta ~60 s. Fallo del código de producción → al `implementer` |
| El `tester` no tocó `src/main` ni los POM | `confirmed` | `find returns-*/src/main returns-*/pom.xml pom.xml -newer KafkaContainerSupport.java` → ningún fichero |
| Los tests delicados se han visto fallar | `confirmed` | Mutaciones del `tester`: no reintentar un 4xx (`Expected size: 3 but was: 1`), circuito abierto (`Expected size: 6 but was: 5`), idempotencia, clave de Kafka en unitario e IT, orden de los pasos, invariante de `refund`, 503 sin mensaje interno, el simulador paga una vez (`expected: 2 but was: 1`) |
| Con Kafka caído, `POST /returns` responde en ~3 s (antes 60 s) | `confirmed` | `implementer`, vuelta 1: `binder.configuration` con `default.api.timeout.ms` 3000 y `request.timeout.ms` 2000, y `binding-retry-interval` 5. `KafkaDownIT` en verde (`Tests run: 1, Failures: 0`); en su log, de `12:51:24.735` a `12:51:28.035` |
| Cuando Kafka vuelve, los eventos siguientes llegan a `returns.events` | `confirmed` | Prueba manual del `implementer` con contenedores temporales: tras arrancar Kafka, el reintento crea el binding y `kafka-dump-log.sh` muestra el `ReturnApproved` con la clave del returnId. El `ReturnRequested` enviado con Kafka caído se perdió (Outbox) |
| Toda la etapa en verde tras la vuelta 1 del `implementer` | `confirmed` | `.\mvnw.cmd -q clean verify` → `EXIT=0`; el orquestador sumó los informes: surefire 450/0/0 y failsafe 125/0/0 |
| El `implementer` no tocó `src/test` en la vuelta 1 | `confirmed` | `find returns-*/src/test -type f -newer docs/harness/tracker.md` (escrito justo antes de pasarle el fallo) → ningún fichero |
| La API de la etapa 3 funciona a mano con el perfil `local` | `confirmed` | `docker compose up -d --wait`, `install -DskipTests "-DskipITs"` y `spring-boot:run` con `local`: "Cargados 4 pedidos de ejemplo". `POST /returns` (camiseta de `order-1001`) → 201; `approve` → 200; `refund` → 200 `REFUNDED` con `refund.reference` `rf_…` en 164 ms; otra vez → 409 `INVALID_TRANSITION` con `currentStatus: REFUNDED`; en `returns.events`, `ReturnRequested`, `ReturnApproved` y `ReturnRefunded` en orden con la clave del returnId (`kafka-console-consumer.sh`). Simulador en `ERROR` sobre una aprobada de la etapa 2: 503 en 437 ms, 216 ms y 16 ms; log `CLOSED -> OPEN`; sigue `APPROVED`. `NONE` y 11 s: `OPEN -> HALF_OPEN` y 200 `REFUNDED`. `/actuator/metrics/payments.refund`: `COUNT` 5, 3 con `outcome:failure`. Simulador directo: misma clave dos veces → mismo `refundId` y log "no se paga otra vez"; sin clave → 400. Después, aplicación parada (puerto 8080 libre) y `docker compose stop` |
| En MongoDB local, `order-1001` ya no tiene unidades libres de camisetas ni de zapatillas | `confirmed` | A mano: `POST /returns` → 422 `QUANTITY_EXCEEDED` ("ya hay 3 en otras devoluciones"). Son datos de las etapas anteriores; la prueba del circuito usó una devolución `APPROVED` que ya existía |
| `clean verify` final de la etapa 3 en verde | `confirmed` | `.\mvnw.cmd -q clean verify` lanzado por el orquestador → `EXIT=0`; informes de las 13:07: surefire 450/0/0 y failsafe 125/0/0 |

### Revisión del `reviewer` (etapa 3)

- **Vuelta 1:** `APROBADO`, con 0 ALTA, 0 MEDIA y 10 BAJA. El orquestador comprobó B1 y B4 en el código.
- **Pendientes BAJA de la etapa 3** (no bloquean):
  - B1. Un 200 del proveedor con un `refundId` vacío o de 5 000 caracteres cuenta como `success` en `payments.refund` y en el circuito, aunque el cliente recibe 503: la validación está en `CardRefundStrategy`, fuera del decorador (`confirmed` leyendo `PaymentProviderMetricsDecorator.java:43` y `CardRefundStrategy.java:42-47`).
  - B2. Las llamadas canceladas no se miden (no hay `doOnCancel`).
  - B3. El tope de 10 000 claves del simulador no es exacto con concurrencia, y la `Idempotency-Key` no tiene límite de longitud y se escribe en el log tal cual.
  - B4. `failure-rate-threshold: NaN` pasa la validación (`confirmed` leyendo `PaymentProviderProperties.java:61`: las dos comparaciones con `NaN` dan `false`).
  - B5. `RefundReceipt` usa `isBlank()`: acepta referencias de U+200B o U+00A0 y caracteres de control.
  - B6. Con el circuito abierto, cada 503 escribe un `warn` con la traza completa.
  - B7. `.then()` sobra en `ReturnEventPublisher`, y el resto de la cadena sigue en `boundedElastic`.
  - B8. `PROVIDER_SECRET` en `ReturnRefundControllerTest` imita una clave de Stripe (`sk_live_…`).
  - B9. `KafkaDownIT` no comprueba que el `log.error` lleve el id de la devolución (sí lo hace el unitario del listener).
  - B10. Sin test de un documento `REFUNDED` sin `refund` o con un `refund.method` desconocido.
- **Cierre:** nota `docs/aprendizaje/03-reembolso.md` con 5 preguntas de repaso. Commit, fusión en `main` y push: pendientes de la decisión de Pau.

## Etapa 4 · Consumidor `OrderDelivered`

| Hecho | Estado | Evidencia |
|---|---|---|
| Spec `docs/specs/2026-12-27-etapa-4-consumidor-order-delivered.md` aprobada | confirmed | Pau, en el chat: "Apruebo la spec" (2026-12-27) |
| D1: consumidor reactivo, sin `.block()`, reintentos y DLQ a mano | confirmed | Pau, en el chat: "B: reactivo" |
| Con funciones reactivas el binder 5.1.1 no aplica sus reintentos ni su DLQ, y el offset se confirma al entrar el mensaje en el Flux (at-most-once ante una caída) | confirmed | `implementer`, con `javap -c -p` sobre los jars 5.1.1: `FunctionConfiguration$FunctionToDestinationBinder`, `IntegrationReactiveUtils.adaptSubscribableChannelToPublisher` y `KafkaMessageChannelBinder.createConsumerEndpointCaptureHelper` |
| Si un error llega al Flux principal, el binder solo lo registra y el consumidor deja de leer | confirmed | Mismo bytecode: `doOnError(log)` + `subscribe()`, sin volver a suscribirse |
| Código de producción compila y los unitarios siguen en verde | confirmed | Orquestador: `.\mvnw.cmd -q test` → EXIT=0, surefire 450/0/0/0; `grep` de `.block(`/`toFuture`/`join()` en `src`: ninguno |
| Un tombstone no termina el Flux: el mensaje válido siguiente se procesa | confirmed | `tester`: `OrderDeliveredConsumerIT` (tombstone + válido) en verde |
| **Fallo:** un tombstone se reintenta como temporal (`ClassCastException` con `KafkaNull`) y se pierde sin llegar a la DLQ | confirmed | `tester`: IT con binder real; log `motivo RETRIES_EXHAUSTED, error java.lang.ClassCastException` y después `Error inesperado`. Va al `implementer` |
| Tests del `tester`, vuelta 1 | confirmed | Orquestador, sumando `target/*-reports/*.txt` (23:00–23:02): surefire 581/0/0/0, failsafe 150/0/0/0 |
| El `tester` no dejó cambios en `src/main` | confirmed | Orquestador: `cmp` de los 7 ficheros de producción contra la copia previa: iguales; `grep` de restos de mutaciones: ninguno |
| Mutaciones M1–M6 vistas fallar (O2, inválido sin reintentos, Flux vivo, recorte a ms, cabeceras DLQ, temporales) | confirmed | `tester`, logs `scratchpad/M*.log`; M3 hace fallar 7/8 IT de errores porque el consumidor deja de leer |
| `deliveredAt` con microsegundos rompe la idempotencia (MongoDB guarda milisegundos) | confirmed (corregido) | Pau: "Sí, recorta". `tester`: IT `the_same_message_with_microseconds_twice_keeps_the_same_version_and_milliseconds` en verde; mutación M4 lo hace fallar |
| Corrección del tombstone: cualquier payload que no sea `byte[]` es inválido y va a la DLQ sin reintentos; un tombstone sale como tombstone | confirmed | `implementer` (solo `OrderDeliveredConsumer.java`; `find src/test -newer`: vacío). `tester`: IT lee la DLQ real, valor null, 1 mensaje, `INVALID_MESSAGE`; mutación T1 (cast antiguo) hace fallar 3 unitarios y 1 IT |
| Tests tras la vuelta 1 | confirmed | Orquestador, sumando los informes (23:10–23:12): surefire 584/0/0/0, failsafe 151/0/0/0; `cmp` de los 7 ficheros de producción contra `backup2`: iguales |
| `reviewer`, vuelta 1: CAMBIOS NECESARIOS (0 ALTA, 2 MEDIA, 13 BAJA) | confirmed | Informe del `reviewer`. MEDIA 1: límites no pedidos en mapper, propiedades y Jackson. MEDIA 2: categorías con mayúsculas se saltan R4 (pendiente de la etapa 1, `ReturnPolicy.java:23`, comprobado por el orquestador) |
| Decisiones de Pau sobre la revisión | confirmed | Pau, en el chat: quitar todos los límites no pedidos, incluidos los dígitos del importe y el JSON estricto, aun avisado del riesgo de memoria con `1E999999999` y del truncado de `1.5` (spec §8, límites conocidos); normalizar la categoría en el mapper; arreglar en esta vuelta robustez y logs, IT sin contextos zombis, timeout por intento, y comentarios y tests de logs |
| Vuelta 2 del `implementer`: límites quitados, categoría en mayúsculas, `attempt-timeout`, `Mono.defer`, logs sin datos | confirmed | `find src/test -newer`: vacío; `grep` de `toUpperCase(Locale.ROOT)`, `.timeout(`, `Mono.defer` |
| Vuelta 2 del `tester` | confirmed | Orquestador, sumando los informes (23:59–00:01): surefire 615/0/0/0, failsafe 156/0/0/0; `cmp` de 9 ficheros de producción contra `backup3`: iguales; mutaciones U1, U2, T2, D1, L1 y L2 vistas fallar |
| Contextos zombis eliminados: solo los IT del consumidor lo arrancan | confirmed | `tester`, logs de `verify`: suscripciones a `orders.delivered` 10 → 1; miembros del grupo `returns-service` 9 → 1 |
| Basura detrás del JSON se rechaza con la configuración de Spring | confirmed | `tester`: IT con el `JsonMapper` del contexto → DLQ `INVALID_MESSAGE`, `MismatchedInputException`. Spec §8 corregida |
| Un importe de más de 34 cifras pasa el mapper, falla al guardar (`Decimal128`) y se reintenta como temporal hasta la DLQ con `RETRIES_EXHAUSTED` | confirmed | `tester`, IT exploratorio con 39 dígitos: 3 `save`, `ConversionFailedException`. Pau: "Lo que tu creas que es mejor" → límite conocido (spec §8), sin cambio de código |
| IT del límite de 34 cifras (3 `save`, DLQ `RETRIES_EXHAUSTED`, el siguiente se procesa) | confirmed | `tester`: mutación (rechazar >34 cifras) hace fallar el test nuevo (`expected: 3 but was: 0`). Orquestador: surefire 615/0/0/0, failsafe 157/0/0/0; `cmp` contra `backup3`: iguales |
| `reviewer`, vuelta 2: **APROBADO** (0 ALTA, 0 MEDIA, 4 BAJA) | confirmed | Informe del `reviewer`: MEDIA 1–2 y BAJA 3–15 de la vuelta 1 resueltos (BAJA 8 queda para la prueba a mano); `auto-startup` apagado solo en los IT |

### Revisión del `reviewer` (etapa 4): pendientes BAJA

- B1. Una categoría con espacios (`" hygiene "`) se sigue saltando R4: el mapper no hace `strip()`. Cambiaría la spec: lo decide Pau.
- B2. El límite de §8 de los importes enormes contaba solo "sin memoria": se ha reescrito en la spec con la consecuencia real (un `OutOfMemoryError` puede parar el consumidor en silencio).
- B3. Un timeout en el último intento puede mandar a la DLQ un pedido que sí se guardó; reprocesarlo es inofensivo (O2). Va a la nota 04.
- B4. `RecordDeliveredOrderCommandHandlerLogTest` desengancha el appender sin `stop()`; solo higiene.

| Hecho (cierre de la etapa 4) | Estado | Evidencia |
|---|---|---|
| `clean verify` final en verde | confirmed | Orquestador: `.\mvnw.cmd -q clean verify` → EXIT=0; informes 08:38–08:40: surefire 615/0/0/0, failsafe 157/0/0/0 |
| Prueba a mano, perfil `local`: pedido por Kafka, idempotencia, recorte de fecha y mayúsculas | confirmed | `order-2001` enviado 2 veces con `kafka-console-producer.sh`: un solo "Pedido order-2001 registrado"; en MongoDB `version: 0`, `deliveredAt` `...30.123Z`, categorías `FOOTWEAR`/`HYGIENE` |
| Prueba a mano: inválidos a la DLQ | confirmed | `kafka-console-consumer.sh` sobre `orders.delivered.dlq`: `order-2002` (sin líneas, `IllegalArgumentException`) y `order-2003` (no JSON, `StreamReadException`), los dos `INVALID_MESSAGE` y con el cuerpo original |
| Prueba a mano: R4 con un pedido de Kafka | confirmed | `POST /returns` del jabón → 422 `EXCLUDED_CATEGORY`; de las zapatillas → 201 |
| Prueba a mano: el consumidor se conecta cuando Kafka vuelve (BAJA 8 de la vuelta 1) | confirmed | `docker compose stop kafka` 15 s: `GET /orders/order-2001/returns` → 200; `start`: log `partitions assigned: [orders.delivered-0]`, y `order-2004` publicado después queda guardado (`version: 0`) |
| Al arrancar en `local`, los pedidos de ejemplo 1001, 1002 y 1004 dan el `log.warn` de O3 | confirmed | Log de arranque: su `deliveredAt` es "ahora − N días", así que cambia en cada arranque. Es lo esperado (se sobrescriben), no un fallo |
| App y contenedores parados al terminar | confirmed | `Stop-Process` del PID 50788 (8080 libre) y `docker compose stop` |
| Nota `docs/aprendizaje/04-consumidor-order-delivered.md` con 5 preguntas | confirmed | Escrita por el orquestador |

## Etapa 5 · Avro con *schema registry* y gRPC

| Hecho | Estado | Evidencia |
|---|---|---|
| Spec `docs/specs/2026-12-28-etapa-5-avro-grpc.md` aprobada por Pau | confirmed | Pau en esta sesión, el 2026-12-28: «Sí, las tres A» |
| D1: `returns.events` pasa entero a Avro; `orders.delivered` y su DLQ siguen en JSON | confirmed | Decisión de Pau (D1 = A) |
| D2: Confluent Schema Registry, con el repositorio de Confluent en el POM | confirmed | Decisión de Pau (D2 = A) |
| D3: gRPC solo de consulta, `GetReturn` y `ListOrderReturns`, en el módulo nuevo `returns-api-grpc` | confirmed | Decisión de Pau (D3 = A) |
| Avro, `kafka-avro-serializer` y Spring gRPC tienen versiones compatibles con Spring Boot 4.2.1 y Kafka 4.x | unproven | Lo comprueba el `implementer` antes de escribir código |
| Versiones: avro 1.12.2, kafka-avro-serializer 8.4.1 (imagen cp-schema-registry 8.4.1), Spring gRPC 1.1.2 y grpc-java 1.84.1 ya gestionados por Boot 4.2.1; kafka-clients 4.4.0 | confirmed | `implementer`: maven-metadata de Central y de packages.confluent.io, `spring-boot-dependencies-4.2.1.pom` y árbol de dependencias de `returns-boot` |
| Código de producción compila | confirmed | Orquestador: `.\mvnw.cmd -q "-Dmaven.test.skip=true" install` → EXIT=0; `returns-domain` y `returns-application` sin cambios; ningún `.block(`/`toFuture`/`join()` en `src/main` |
| La propiedad del puerto es `spring.grpc.server.port` (la spec decía `grpc.server.port`) | confirmed | `implementer`: `spring-configuration-metadata.json` de `spring-boot-grpc-server-4.2.1`; spec corregida |
| REST `GET /orders/{id}/returns` con id en blanco da 200 con lista vacía; gRPC da `INVALID_ARGUMENT` | suspected | Lo dice el `implementer`; la spec decía 400 para REST y se ha corregido. Pendiente de que lo confirme el `tester` |
| `ReturnEventKafkaListenerTest` deja de compilar (usaba `ReturnEventMessage`) | confirmed | `implementer`: `testCompile` falla en las líneas 71 y 144; lo reescribe el `tester` |
| La skill `build-and-test` sugiere `SERVER_PORT=8081`, que ahora usa el registro | suspected | Lo dice el `implementer`; pendiente de decidir |
| Tests de la vuelta 1 del `tester`: 692 unitarios y 185 IT nuevos o adaptados; 9 mutaciones restauradas (`cmp` igual) | confirmed | `tester`; el orquestador comprueba con `cmp` que los 15 ficheros de producción siguen idénticos a la copia `backup5` |
| **Fallo:** ningún evento llega a `returns.events`. `KafkaAvroSerializer` → `SpecificData.getClass` → `SecurityException: Forbidden ...ReturnEventRecord` (Avro 1.12 solo carga clases de paquetes de confianza) | confirmed | `tester`: `ReturnEventAvroSerializerTest` 3 errores; con `-Dorg.apache.avro.SERIALIZABLE_PACKAGES=...avro` 3/3 en verde y los IT de eventos en verde. `verify` EXIT=1. Vuelve al `implementer` |
| La spec §7 decía que quitar `returnId` no es compatible con `BACKWARD`: es falso (sí lo es; no lo es con `FORWARD`) | confirmed | `tester`, contra el registro real; spec corregida |
| Timeouts del cliente del registro sin el prefijo `schema.registry.` funcionan | confirmed | `SchemaRegistryDownIT`: 201 en 2061 ms; con la mutación sin `http.read.timeout.ms`, 60,8 s |
| REST con id de pedido en blanco da 200 `[]`; gRPC `INVALID_ARGUMENT` | confirmed | `GrpcQueriesIT` |
| Cancelación del cliente gRPC probada solo en unitarios | unproven | Sin IT con canal real |
| Arreglo: `ReturnEventAvroMapper` añade al `ClassSecurityValidator` global de Avro un predicado que solo confía en el paquete `...messaging.avro` | confirmed | `implementer`: `.\mvnw.cmd -q -pl returns-infrastructure test` 83/0/0 sin `-DargLine` |
| `verify` completo con el arreglo | confirmed | Orquestador: `.\mvnw.cmd -q verify` → EXIT=0; informes: surefire 692/0/0/0, failsafe 185/0/0/0 |
| Al final del `verify` sale «Surefire is going to kill self fork JVM. The exit has elapsed 30 seconds after System.exit(0)»: una JVM de test tarda en cerrarse (¿hilos de gRPC o Kafka?) | suspected | Salida del `verify`; no hace fallar el build |
| Revisión del `reviewer` (etapa 5), vuelta 1 | confirmed | **APROBADO**, 0 ALTA, 0 MEDIA, 6 BAJA |
| El aviso «kill self fork JVM» lo causa el cierre lento de los grupos de Netty del driver de MongoDB en los contextos en caché, no gRPC | confirmed | `reviewer`: volcado `returns-boot/target/failsafe-reports/2026-12-28T12-22-50_962-jvmRun1.dump` (`MongoReactiveAutoConfiguration$NettyDriverMongoClientSettingsBuilderCustomizer.destroy`) |

### Revisión del `reviewer` (etapa 5): pendientes BAJA

- **B1.** Ningún test comprueba que una clase de fuera del paquete Avro siga rechazada (una mutación `type -> true` no se detectaría). El validador es global y se activa al cargar `ReturnEventAvroMapper`.
- **B2.** `ReturnQueryGrpcService`: si `onCompleted` lanzara, el `onError` posterior fallaría y la excepción acabaría en `onErrorDropped`. Muy improbable.
- **B3.** `ListOrderReturns` usa `collectList()` sin tope: con muchísimas devoluciones se pasaría de los 4 MB por defecto del cliente gRPC (`RESOURCE_EXHAUSTED`). Límite conocido.
- **B4.** `docker-compose.yml`: si se cambia `SCHEMA_REGISTRY_PORT`, hay que cambiar también `SCHEMA_REGISTRY_URL`; el comentario no lo dice.
- **B5.** La caché de contextos de Spring en los IT alarga el cierre (aviso de Surefire); se podría limitar con `spring.test.context.cache.maxSize`.
- **B6.** La skill `build-and-test` sugiere `SERVER_PORT=8081`, que ahora usa el registro.
| Healthcheck del registro con `curl`: la imagen 8.4.1 no trae `curl`, `wget` ni `nc` (solo `bash`, `python3` y `java`), y el contenedor quedaba `unhealthy` | confirmed | Orquestador: `docker inspect` → exit 127 «curl: command not found»; `command -v` dentro del contenedor |
| Arreglo XS: healthcheck con `python3` y `urllib` contra `/subjects`; aviso de `SCHEMA_REGISTRY_URL` en la cabecera (B4) | confirmed | `implementer`: `docker compose up -d --wait schema-registry` EXIT=0 y `healthy`; sale 1 con 404 y con puerto cerrado. `reviewer` XS: **APROBADO** (BAJA: `wget`/`nc` sin comprobar → comprobado por el orquestador) |
| Prueba a mano: pedido `order-5001` por `orders.delivered`; devolución solicitada, aprobada y reembolsada (201, 200, 200) y otra rechazada (200) | confirmed | Orquestador, perfil `local` |
| El registro tiene el subject `returns.events-value`, versión 1, con compatibilidad `BACKWARD` | confirmed | `curl localhost:8081/subjects`, `/versions` y `/config` |
| `kafka-avro-console-consumer` lee los 5 eventos en Avro, en orden, con el returnId como clave y los opcionales a `null` | confirmed | Orquestador, desde el contenedor del registro |
| gRPC en el 9090: `GetReturn` (reembolsada y rechazada), `NOT_FOUND`, `INVALID_ARGUMENT`, `ListOrderReturns` con 2, con 0 y en blanco (`INVALID_ARGUMENT`) | confirmed | Orquestador: cliente Java de prueba con el stub generado (no hay `grpcurl` instalado) |
| Con el registro parado **después** del primer envío, se sigue publicando: el serializador tiene en caché el id del esquema | confirmed | Orquestador: POST → 201 en 15 ms y el evento aparece en `returns.events` |
| La *reflection* de gRPC en el perfil `local` se registra, pero no se ha probado con `grpcurl` | unproven | Log: «Registered gRPC service: grpc.reflection.v1.ServerReflection» |
| Después del `verify` solo ha cambiado `docker-compose.yml` (no lo usan los tests: usan Testcontainers) | confirmed | Orquestador: el `verify` EXIT=0 sigue valiendo para el código |
| Contenedores parados al terminar la prueba a mano | confirmed | `docker compose stop`; `docker compose ps -a`: los tres `Exited` |
| Nota `docs/aprendizaje/05-avro-grpc.md` con 5 preguntas de repaso | confirmed | Escrita por el orquestador |
