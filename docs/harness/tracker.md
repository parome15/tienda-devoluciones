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
