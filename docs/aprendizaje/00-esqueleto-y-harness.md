# Etapa 0 · Esqueleto y harness

## Qué hemos construido

Un proyecto que **todavía no hace nada de negocio**, pero que ya tiene todo lo necesario para construirlo bien:

- Un proyecto **Maven multimódulo** con la arquitectura hexagonal, en el que **el build impide** que el dominio dependa de un framework.
- Una aplicación **Spring Boot WebFlux** que arranca sobre Netty y responde a `/actuator/health`.
- **MongoDB y Kafka en Docker**: con Docker Compose para probar a mano y con Testcontainers para los tests de integración.
- Un **AI Harness**: instrucciones, reglas por tipo de fichero, tres agentes, tres skills, un tracker y permisos.

## Conceptos

### Proyecto multimódulo, POM padre y BOM
- **Qué es:** un POM padre (`packaging: pom`) que no tiene código y agrupa varios módulos. En `<dependencyManagement>` fija las versiones una sola vez, e importa *BOMs* (listas de versiones compatibles), como el de Spring Cloud.
- **Por qué aquí:** seis módulos que comparten versiones. Si cada uno pusiera las suyas, acabarían chocando.
- **Frase para la entrevista:** *"El POM padre centraliza las versiones con `dependencyManagement` y BOMs; los módulos solo declaran qué usan. Así no hay conflictos de versiones entre módulos."*

### Maven Wrapper
- **Qué es:** los scripts `mvnw`/`mvnw.cmd`, que descargan y usan la versión exacta de Maven del proyecto (aquí, la 3.10.2).
- **Por qué aquí:** no tenías Maven instalado, y así todo el equipo y la CI usan la misma versión.
- **Frase para la entrevista:** *"Uso siempre el wrapper para que el build sea reproducible: misma versión de Maven en mi máquina, en la de mis compañeros y en CI."*

### `test` frente a `verify`: Surefire frente a Failsafe
- **Qué es:** Surefire ejecuta los `*Test` (unitarios, rápidos, sin nada externo) en la fase `test`, y si uno falla, el build se para ahí. Failsafe ejecuta los `*IT` (integración, con Docker) en dos pasos:
  1. El objetivo `integration-test` los ejecuta y **apunta** los fallos sin parar el build.
  2. Se ejecuta la fase `post-integration-test`, que es donde se limpia (parar servidores o contenedores).
  3. Solo entonces el objetivo `verify` hace fallar el build si hubo fallos.
- **Por qué aquí:** podemos pasar los unitarios en segundos (`mvnw test`) y dejar los lentos para cuando toca (`mvnw verify`).
- **Frase para la entrevista:** *"Separo unitarios e integración por nombre y por fase: `*Test` con Surefire en `test` y `*IT` con Failsafe en `verify`."*

### Arquitectura hexagonal protegida por el build
- **Qué es:** el dominio en el centro, sin depender de nada técnico; los detalles (MongoDB, Kafka, HTTP) en los bordes. **Maven Enforcer** rompe el build si el dominio depende de Spring, MongoDB o Kafka, también de forma transitiva.
- **Por qué aquí:** una regla que solo está en un documento acaba incumpliéndose. Lo vimos fallar a propósito.
- **Límite conocido:** de momento solo se protege el dominio. Nada impide que `api-rest` dependa de `infrastructure`.
- **Frase para la entrevista:** *"Las reglas de arquitectura conviene automatizarlas. Con Maven Enforcer el build falla si el dominio depende de un framework."*

### TDD: rojo → verde
- **Qué es:** escribir primero el test, **verlo fallar** y después escribir el código mínimo que lo hace pasar.
- **Por qué aquí:** `HealthEndpointTest` falló primero con *"Unable to find a @SpringBootConfiguration"*, y pasó después de crear `ReturnsApplication`.
- **La lección:** un test que nunca has visto fallar no demuestra nada. Lo vivimos dos veces: con la prueba del dominio, que "pasó" porque no había metido la dependencia, y con el `DOCKER_HOST` falso, que Testcontainers ignoró.
- **Frase para la entrevista:** *"Antes de fiarme de un test, lo veo fallar. Si nunca falla, no sé si prueba algo."*

### `@SpringBootApplication`, Netty y Actuator
- **Qué es:** `@SpringBootApplication` = `@SpringBootConfiguration` (que es un `@Configuration`) + `@EnableAutoConfiguration` + `@ComponentScan`. Con WebFlux, el servidor es **Netty** (*event loop*, no bloqueante). Actuator expone `/actuator/health` con los grupos `liveness` y `readiness`.
- **Por qué aquí:** la clase está en el paquete raíz `com.shop.returns`, para que el escaneo encuentre los beans de todos los módulos.
- **Frase para la entrevista:** *"Kubernetes usa liveness para decidir si reinicia el contenedor y readiness para decidir si le manda tráfico."*

### Docker Compose frente a Testcontainers
- **Qué es:** los dos levantan contenedores. Compose lo hace a mano, para desarrollar, y los datos persisten entre arranques. Testcontainers lo hace desde el propio test: cada ejecución empieza con contenedores nuevos y vacíos, y al terminar se borran.
- **Ojo:** con contenedores `static`, como los nuestros, **todos los tests de una clase comparten el mismo contenedor**, así que los datos de un test siguen ahí en el siguiente. Por eso cada test usa ids únicos o limpia lo que crea.
- **Reproducible de verdad:** solo si la versión de la imagen está fija (`mongo:8`, `apache/kafka:4.4.0`). Con `latest`, otro día podría descargarse otra versión.
- **Por qué aquí:** los IT tocan un MongoDB y un Kafka **reales**; un sustituto en memoria podría comportarse distinto que producción.
- **Frase para la entrevista:** *"Con Testcontainers cada ejecución levanta dependencias reales y limpias, así que el test es reproducible en cualquier máquina y en CI."*

### Kafka en modo KRaft
- **Qué es:** KRaft es el modo en el que Kafka se coordina solo, sin **ZooKeeper**. Existe desde Kafka 2.8 y está listo para producción desde la 3.3; **Kafka 4.0 eliminó ZooKeeper**, así que ahora KRaft es obligatorio. Un nodo puede ser a la vez `broker` (guarda los mensajes) y `controller` (coordina el clúster).

### Las piezas del AI Harness
| Pieza | Para qué |
|---|---|
| `CLAUDE.md` | Lo que el agente debe saber siempre: arquitectura, comandos y gates |
| `.claude/rules/` | Reglas que solo se cargan al tocar ciertos ficheros, para no saturar el contexto |
| `.claude/agents/` | Roles separados con permisos mínimos: implementer, tester y reviewer (**solo lectura**) |
| `.claude/skills/` | Procedimientos que se cargan cuando la tarea los necesita |
| Tracker | Separar lo `confirmed` (con evidencia) de lo `suspected`/`unproven` |
| `settings.json` | *Approval gates*: commit y push siempre preguntan; `.env` y `deploy` prohibidos |

- **Por qué el revisor es de solo lectura:** si pudiera modificar, tendería a "arreglar" en lugar de señalar, y nadie revisaría su arreglo. Además, no ha visto cómo se escribió el código, así que no tiene el sesgo del autor.
- **Lo que pasó de verdad:** en la vuelta 1, el revisor encontró **dos fallos que el autor no había visto** (`CLAUDE.md` permitía `.block()` en los tests, y faltaban las dependencias de test en los módulos). Se corrigieron y en la vuelta 2 dio `APROBADO`.
- **Límites conocidos:** los permisos son por prefijo (`git -C . commit` se los saltaría), y "el tester solo toca `src/test`" es una regla de su prompt que vigila el revisor; para forzarlo de verdad haría falta un *hook*.
- **Frase para la entrevista:** *"Separar quién implementa de quién revisa evita el sesgo de confirmación. Un revisor de solo lectura con contexto limpio encuentra fallos que el autor no ve."*

## Cómo se comprobó

| Qué | Cómo | Resultado |
|---|---|---|
| Compila | `.\mvnw.cmd -q verify` | Código 0 |
| Regla del dominio | Añadir Spring al dominio a propósito | Falla con el mensaje de la regla |
| La aplicación arranca | `HealthEndpointTest` y arranque real | `UP` en `/actuator/health` |
| MongoDB y Kafka | `ContainersSmokeIT` y `docker compose ps` | Test verde y servicios `healthy` |
| Sin Docker | Cerrando Docker Desktop | Falla en 12 s con un mensaje claro |
| Harness | `reviewer`, 2 vueltas | `CAMBIOS NECESARIOS` → `APROBADO` |

Detalle de cada hecho: [`docs/harness/tracker.md`](../harness/tracker.md).

## Preguntas de repaso

Contesta con tus palabras, como si estuvieras en la entrevista. Después las corregimos juntos.

1. Tenemos seis módulos. ¿Para qué sirve el POM padre? ¿Qué pasaría si cada módulo pusiera sus propias versiones de las librerías?
2. ¿Qué diferencia hay entre `mvnw test` y `mvnw verify` en este proyecto? ¿Por qué no lo metemos todo en `test`?
3. El dominio no puede depender de Spring. ¿Por qué es importante en una arquitectura hexagonal? ¿Y por qué es mejor que lo compruebe el build en lugar de un documento?
4. ¿Por qué usamos Testcontainers con un MongoDB real en lugar de un Mongo falso en memoria? ¿Qué inconveniente tiene?
5. En el harness, ¿por qué el revisor solo puede leer? Cuenta lo que pasó en la primera revisión de esta etapa.
