# Diseño · Tienda online con devoluciones y reembolsos

Fecha: 2026-12-25
Estado: borrador para aprobar

## 1. Intención y porqué

Pau ha pasado la primera entrevista para un puesto junior en el equipo de **devoluciones y reembolsos** de un e-commerce que trabaja con microservicios Java reactivos y orientados a eventos. Para la segunda entrevista quiere tener un nivel bueno de los conceptos, y la mejor forma es **haberlos usado**: montar un proyecto pequeño que se parezca al que tendrá en el trabajo y trabajar en él con un flujo de agentes de IA (AI Harness) como el que usa el equipo.

Éxito significa que Pau puede **explicar con sus palabras cada pieza del proyecto**, por qué está ahí y cómo se comprobó que funciona, y contar en la entrevista cómo trabajó con el flujo implementar → testear → revisar.

No se sabe el formato de la segunda entrevista, así que el proyecto cubre todos los temas de las guías de forma equilibrada.

Material de referencia (en `Descargas`, fuera del repositorio):

- `junior-interview-prep-guide.es.md`: stack, arquitectura hexagonal, CQRS, patrones, reactivo, testing.
- `junior-java-fp-maven-guide.es.md`: Java 11→25, programación funcional, Maven, colecciones.
- `junior-ai-harness-guide.es.md`: instructions, agents, skills, tiers, approval gates, tracker.

## 2. Objetivos, no-objetivos y anti-objetivos

**Objetivos**

- Un servicio que permita **solicitar, aprobar, rechazar y reembolsar devoluciones** de pedidos.
- Usar, en un contexto real y justificado, todo lo de las guías: Java 25 (records, sealed, switch con patrones, Optional, streams, inmutabilidad), Spring Boot WebFlux, Reactor, MongoDB reactivo con `@Version`, Kafka con Spring Cloud Stream y DLQ, OpenAPI contract-first, MapStruct, Lombok, Resilience4j, arquitectura hexagonal multimódulo, CQRS y los patrones Strategy, Chain of Responsibility, Pipeline, Observer, Factory y Decorator.
- Tests unitarios (`*Test`) con JUnit 5, BDDMockito, AssertJ y `StepVerifier`, y de integración (`*IT`) con Testcontainers (MongoDB y Kafka reales en Docker).
- Un AI Harness en el propio repositorio con tres agentes (implementador, tester, revisor de solo lectura), instrucciones, skills, dimensionado de tareas, approval gates y tracker.
- **Avanzar poco a poco y entendiendo cada paso.** Cada etapa termina con una explicación de lo construido y unas preguntas de repaso para Pau.

**No-objetivos**

- Interfaz web o móvil: el servicio se usa por HTTP (Postman, curl o el navegador para Swagger).
- Autenticación y seguridad.
- Pagos reales: el proveedor de pagos es un simulador.
- Despliegue en la nube.
- gRPC y Avro en el núcleo: quedan como etapa opcional al final (ver §7).

**Anti-objetivos** (aunque funcione, sería un fracaso):

- Código que Pau no sabe explicar.
- Complejidad que no aparece en las guías ni en una entrevista junior.
- Tests de integración que no tocan MongoDB y Kafka de verdad.
- Agentes que hacen commit, push o cambios irreversibles sin la aprobación de Pau.
- Secretos o credenciales en el repositorio.

## 3. Restricciones

- Windows 10 Home, PowerShell. Instalados y comprobados: JDK **Temurin 25.0.5**, **Docker Desktop 4.103** (motor 29.10, contenedor de prueba OK) y git.
- Maven no está instalado: se usa el **Maven Wrapper** (`mvnw.cmd`).
- Los tests de integración necesitan Docker Desktop arrancado.
- El proyecto vive en `C:\Users\Usuario\Documents\tienda-devoluciones`, en su propio repositorio git, separado de Upstar.
- Las explicaciones, la documentación y los comentarios van en español. **Los identificadores del código van en inglés** (`RequestReturnCommandHandler`, `OrderRepository`), como en las guías y en el código de la empresa. *Decisión de Claude; Pau puede cambiarla.*

## 4. Enfoques considerados

### A. Infraestructura para MongoDB y Kafka

| Enfoque | Ventajas | Inconvenientes |
|---|---|---|
| **Docker real: Docker Compose en local y Testcontainers en los IT** ✅ | Igual que el equipo; lo que funciona en el IT funciona de verdad | Requiere Docker arrancado; los IT tardan más |
| Embebidos (Mongo embebido y `EmbeddedKafka`) | Sin Docker | Diferente de cómo trabaja el equipo; algunos comportamientos no son idénticos |
| Solo dobles en memoria | Muy rápido | No se aprende nada de MongoDB ni de Kafka |

**Elegido: Docker real.** Ya está instalado y es lo que piden las guías.

### B. Forma del AI Harness

| Enfoque | Ventajas | Inconvenientes |
|---|---|---|
| **Subagentes de Claude Code en `.claude/agents/`, orquestados por la sesión principal** ✅ | Cada rol tiene su contexto limpio y sus permisos; el revisor puede ser realmente de solo lectura | Hay que escribir bien cada agente |
| Un único prompt que hace todo | Sencillo | Es justo lo que la guía del harness dice que hay que evitar |
| Scripts externos que llaman a la API | Muy controlable | Mucho trabajo y fuera del flujo diario |

**Elegido: subagentes de Claude Code.**

### C. Orden de construcción

| Enfoque | Ventajas | Inconvenientes |
|---|---|---|
| **Rebanadas verticales: cada caso de uso de punta a punta** ✅ | En cada etapa hay algo que funciona y se puede probar; se ve el flujo entero muchas veces | La primera rebanada es la más costosa |
| Capa a capa (todo el dominio, luego todo application...) | Ordenado | Durante mucho tiempo no hay nada que se pueda ejecutar |

**Elegido: rebanadas verticales.**

## 5. Lo decidido sobre el cómo

### 5.1 Módulos Maven (arquitectura hexagonal)

POM padre con `<modules>`, `<dependencyManagement>` y el `parent` de Spring Boot. Las dependencias solo apuntan hacia dentro:

| Módulo | Contiene | Depende de |
|---|---|---|
| `returns-domain` | Entidades, value objects, eventos de dominio, excepciones de dominio y **ports** (interfaces) | Solo `reactor-core` (los ports devuelven `Mono`/`Flux`). **Nada de Spring, MongoDB ni Kafka** |
| `returns-application` | Commands, Queries y sus Handlers, validadores (Chain of Responsibility), estrategias de reembolso (Strategy + Factory), pasos del reembolso (Pipeline) y publicación de eventos de dominio (Observer con `ApplicationEventPublisher`) | domain, Spring (contexto y anotaciones) |
| `returns-infrastructure` | Adapters de MongoDB reactivo (documentos, `@Version`, mappers MapStruct), productor de Kafka (Spring Cloud Stream), cliente del proveedor de pagos (WebClient + Resilience4j) y el listener de eventos de Spring que reenvía a Kafka | domain, application |
| `returns-api-rest` | Contrato OpenAPI, interfaces y DTOs generados (contract-first), controladores, mappers DTO↔command/view y gestión de errores HTTP | application |
| `returns-api-async` | Consumidor de Kafka `OrderDelivered`, con DLQ | application |
| `returns-boot` | `@SpringBootApplication`, configuración, perfiles, simulador del proveedor de pagos (perfil `local`), datos de ejemplo y los **tests de integración** | todos |

Paquete base: `com.shop.returns`.

### 5.2 Dominio

- `Order`: id, customerId, líneas (`OrderLine`: productId, name, category, quantity, unitPrice), status (`CREATED`, `DELIVERED`), deliveredAt, paymentMethod (`CARD`, `GIFT_CARD`, `WALLET`) y version.
- `ReturnRequest`: id, orderId, líneas (`ReturnLine`: productId, quantity, reason), status, refundAmount, rejectionReason, version.
- Estados de la devolución: `REQUESTED → APPROVED | REJECTED`, y `APPROVED → REFUNDED`. Una transición no permitida lanza una excepción de dominio.
- **Inmutabilidad:** las entidades y los value objects son `record`. Cambiar de estado devuelve un objeto nuevo (`returnRequest.approve()` devuelve otro `ReturnRequest`).
- Value objects: `Money` (BigDecimal + moneda), ids tipados (`OrderId`, `ReturnId`).
- Eventos de dominio como `sealed interface ReturnEvent` con `ReturnRequested`, `ReturnApproved`, `ReturnRejected` y `ReturnRefunded`, tratados con `switch` con patrones.
- **De dónde vienen los pedidos:** este servicio no crea pedidos; los recibe de otro servicio (ver §5.5). El evento `OrderDelivered` trae **el pedido completo** (id, customerId, líneas con precio y categoría, paymentMethod y deliveredAt), y el servicio guarda o actualiza su copia (*upsert*). En el perfil `local` se cargan además unos pedidos de ejemplo. *Decisión de Claude.*
- **Reglas para solicitar una devolución**, cada una en su validador:
  1. El pedido existe y está entregado.
  2. Han pasado como mucho 30 días desde la entrega.
  3. Las cantidades no superan lo comprado, contando lo ya pedido en otras devoluciones en estado `REQUESTED`, `APPROVED` o `REFUNDED` (las `REJECTED` no cuentan).
  4. El producto no es de una categoría excluida (lista configurable, por ejemplo `HYGIENE`, `DIGITAL`).
- **La cadena de validadores corta en el primer fallo** (`Mono.error`): se rechaza **la solicitud entera** con un 422 que indica la regla incumplida. No hay devoluciones parciales. *Decisión de Claude: es lo más sencillo y es como lo muestra la guía.*
- El importe del reembolso es la suma de cantidad × precio unitario de las líneas devueltas.
- **Límite conocido (documentado, no resuelto):** si llegan dos solicitudes **a la vez** para el mismo pedido, las dos pueden pasar la regla 3. Se explica en la nota de aprendizaje como material de entrevista (soluciones: `@Version` en el pedido o un bloqueo por pedido). *Decisión de Claude.*

### 5.3 Casos de uso (CQRS)

**Commands** (cambian estado):

1. `RequestReturnCommand`: ejecuta la cadena de validadores, guarda la devolución en `REQUESTED` y publica `ReturnRequested`.
2. `ApproveReturnCommand` y `RejectReturnCommand` (con motivo): cambio de estado con bloqueo optimista.
3. `RefundReturnCommand`: Pipeline de pasos: comprobar que está aprobada → ejecutar el reembolso con la **estrategia** del método de pago (tarjeta original mediante el proveedor de pagos, tarjeta regalo o monedero; las dos últimas solo se registran) → marcar `REFUNDED` → publicar `ReturnRefunded`.
   - **Sin reembolsos dobles:** cada llamada al proveedor de pagos lleva una **clave de idempotencia** (el id de la devolución). El simulador la recuerda: si recibe la misma clave dos veces, responde con el resultado de la primera y no vuelve a pagar. Así un reintento tras un timeout no cobra dos veces. *Decisión de Claude.*
4. `RecordDeliveredOrderCommand`: lo lanza el consumidor de Kafka y guarda o actualiza el pedido. Es **idempotente**: procesar dos veces el mismo mensaje deja el mismo resultado.

**Queries** (solo lectura, devuelven *view objects*):

- `GetReturnQuery` → `ReturnView`.
- `ListOrderReturnsQuery` → `Flux<ReturnView>`.

### 5.4 API REST (contract-first)

El fichero OpenAPI es la fuente de verdad; las interfaces y los DTOs se generan en la compilación (openapi-generator, modo reactivo).

| Método y ruta | Respuesta |
|---|---|
| `POST /returns` | 201 creada · 400 datos inválidos · 404 pedido no encontrado · 422 regla de negocio incumplida |
| `GET /returns/{id}` | 200 · 404 |
| `GET /orders/{id}/returns` | 200 |
| `POST /returns/{id}/approve` | 200 · 404 · 409 transición no permitida o conflicto de versión |
| `POST /returns/{id}/reject` | 200 · 404 · 409 |
| `POST /returns/{id}/refund` | 200 · 404 · 409 · 503 proveedor de pagos no disponible (circuit breaker abierto) |

Los errores se devuelven con el formato estándar *Problem Details*.

### 5.5 Eventos (Kafka con Spring Cloud Stream, mensajes JSON)

- **Salida:** topic `returns.events`. El Handler publica el evento de dominio con `ApplicationEventPublisher`, y un listener de infraestructura lo envía a Kafka (Observer).
- **Entrada:** topic `orders.delivered`, con el pedido completo, que dispara `RecordDeliveredOrderCommand`. Si un mensaje no se puede procesar tras los reintentos (por ejemplo, JSON corrupto o un pedido sin líneas, es decir, un *poison message*), va a `orders.delivered.dlq`. El IT de la DLQ envía un mensaje así y comprueba que acaba en la DLQ y que el consumidor sigue procesando los siguientes.
- **Límite conocido (documentado, no resuelto):** el evento se publica después de guardar en MongoDB. Si Kafka está caído en ese momento, el evento se pierde. La solución profesional es el patrón **Transactional Outbox**; se explica en la nota de aprendizaje de la etapa 3 como material de entrevista, pero no se implementa. *Decisión de Claude.*

### 5.6 Resiliencia

El cliente del proveedor de pagos usa WebClient con **timeout**, **reintentos** y **circuit breaker** (Resilience4j). En el perfil `local`, el simulador puede configurarse para fallar y así ver abrirse el circuito.

### 5.7 Testing

- **Unitarios** (`*Test`, fase `test`): dominio sin mocks; handlers, validadores, estrategias y pasos con BDDMockito, AssertJ y `StepVerifier`. Nunca `.block()` en los tests.
- **Integración** (`*IT`, fase `verify`, Failsafe) en `returns-boot`: Testcontainers con MongoDB y Kafka. Se comprueba lo guardado en la base de datos, los eventos emitidos a Kafka, el consumidor con la DLQ y el `409` por versión. Con `WebTestClient`.
- `docker-compose.yml` en la raíz para levantar MongoDB y Kafka en local y probar a mano.

### 5.8 AI Harness

| Pieza | Dónde | Qué hace |
|---|---|---|
| Instrucciones generales | `CLAUDE.md` | Producto, arquitectura y sus reglas, comandos, tiers y gates |
| Instrucciones por tipo de fichero | `.claude/rules/*.md` con `paths` | Reglas que se cargan solas según el fichero: dominio, código de producción y tests |
| Agente **implementador** | `.claude/agents/implementer.md` | Lee la documentación y el código existente, implementa el alcance aprobado y devuelve los ficheros cambiados y la evidencia (compilación) |
| Agente **tester** | `.claude/agents/tester.md` | Escribe y ejecuta los tests unitarios y de integración. Solo toca `src/test`: es una regla de su prompt y **el revisor comprueba** que no ha tocado nada fuera de esa carpeta. Un subagente no puede limitarse por carpetas solo con su lista de herramientas; para forzarlo de verdad haría falta un *hook*, que se deja como mejora posible. *Decisión de Claude.* Devuelve los resultados reales de Maven |
| Agente **revisor** | `.claude/agents/reviewer.md` | **Solo lectura** (Read, Grep y Glob). Revisa el cambio contra las reglas y la arquitectura. Su veredicto es `APROBADO` o `CAMBIOS NECESARIOS`, con hallazgos ordenados por gravedad |
| Orquestador | La sesión principal de Claude Code, siguiendo la skill `task-flow` | Aclara la tarea, la dimensiona (XS/S o M/L), reparte el trabajo a los agentes y repite implementador → tester → revisor hasta `APROBADO` (máximo 3 vueltas; después decide Pau) |
| Skills | `.claude/skills/` | `task-flow` (el flujo y los tiers), `build-and-test` (comandos de `mvnw` por módulo y por test) y `new-use-case` (checklist para añadir un caso de uso) |
| Tracker | `docs/harness/tracker.md` | Por tarea, hechos `confirmed` (con su evidencia) frente a `suspected`/`unproven` |
| Approval gates | `.claude/settings.json` y `CLAUDE.md` | Commit y push siempre piden permiso; leer `.env` está denegado |

**Tiers**
- **XS/S** (un arreglo pequeño): implementador → tester → revisor, sin spec.
- **M/L** (una funcionalidad): spec breve en `docs/specs/` aprobada por Pau → implementador → tester → revisor → verificación con `mvnw verify` → aprobación de Pau.

### 5.9 Etapas

**Nivel de detalle del plan:** la etapa 0 se planifica tarea a tarea. Cada etapa siguiente empieza con su propia **spec breve** en `docs/specs/` (tier M/L del harness), que Pau aprueba antes de que trabajen los agentes. Así el plan no hace el trabajo de los agentes y cada etapa se diseña con lo aprendido en la anterior. *Decisión de Claude.*

Cada etapa termina con: los tests en verde (`mvnw verify`), el revisor en `APROBADO`, una nota en `docs/aprendizaje/NN-<tema>.md` que explica lo construido con sus conceptos, y 3–5 preguntas de entrevista para que Pau las responda.

0. **Esqueleto y harness.** POM padre, módulos vacíos, wrapper, `docker-compose.yml`, una aplicación que arranca y un endpoint de salud; `CLAUDE.md`, reglas, agentes, skills, tracker y settings. Esta etapa la monta la sesión principal: aún no hay nada que los agentes puedan construir.
1. **Solicitar devolución**, de punta a punta: dominio, cadena de validadores, adapter de MongoDB, contrato OpenAPI, controlador, errores, datos de ejemplo, tests unitarios e IT. **Es la primera etapa que pasa por los tres agentes.**
2. **Aprobar y rechazar con `@Version`, más las queries**: CQRS y el `409`.
3. **Reembolso**: Pipeline, Strategy + Factory, Resilience4j, evento `ReturnRefunded` en Kafka (Observer) y Decorator para logs y métricas del cliente de pagos.
4. **Consumidor `OrderDelivered`**: idempotencia y DLQ.
5. *(Opcional)* Avro con *schema registry* y un endpoint gRPC.

## 6. Lo que queda a criterio de quien lo construya

- Versiones exactas: la última estable de Spring Boot compatible con Java 25 y la de Spring Cloud correspondiente (consultar start.spring.io), y las versiones de MapStruct, Lombok, Resilience4j, openapi-generator y Testcontainers que sean compatibles entre sí.
- La forma exacta de los prompts de los agentes, siempre que respeten los roles y permisos de §5.8.
- Nombres de clases y paquetes dentro de cada módulo, siguiendo el estilo de las guías (`*Command`, `*CommandHandler`, `*Query`, `*QueryHandler`, `*Port`, `*Adapter`, `*Validator`, `*Strategy`, `*Step`).
- Los datos de ejemplo (pedidos de demostración que se cargan en el perfil `local`).
- Cómo se simula el proveedor de pagos, siempre que pueda configurarse para fallar.

## 7. Notas

- **gRPC y Avro** se dejan para el final porque suman mucha configuración (schema registry, ficheros `.proto`, plugins) a costa de lo esencial. Si la entrevista se acerca y no ha dado tiempo, basta con conocer la teoría que viene en las guías.
- El ritmo lo marca Pau: antes de cada etapa, la sesión explica qué se va a construir y por qué, y no se pasa a la siguiente hasta que la anterior está entendida.
