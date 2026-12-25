# Etapa 0 · Esqueleto y harness — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Dejar un proyecto Maven multimódulo con arquitectura hexagonal que compila, arranca, levanta MongoDB y Kafka en Docker y pasa sus tests, junto con el AI Harness (instrucciones, 3 agentes, skills, tracker y gates) listo para la etapa 1.

**Architecture:** POM padre que hereda de `spring-boot-starter-parent` y agrupa 6 módulos (`returns-domain`, `returns-application`, `returns-infrastructure`, `returns-api-rest`, `returns-api-async`, `returns-boot`). La dirección de las dependencias se **fuerza en el build** con Maven Enforcer. El harness vive en `CLAUDE.md` y `.claude/`.

**Tech Stack:** Java 25 (Temurin 25.0.5), Maven Wrapper, Spring Boot **4.2.1**, Spring Cloud **2026.0.1**, WebFlux, Actuator, Testcontainers (MongoDB y Kafka), Docker Compose, JUnit 5, AssertJ.

**Spec:** `docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md` (§5.1, §5.7, §5.8 y etapa 0 de §5.9).

## Global Constraints

- Raíz del proyecto: `C:\Users\Usuario\Documents\tienda-devoluciones`. Todos los comandos se lanzan desde ahí, en PowerShell.
- Maven siempre mediante el wrapper: `.\mvnw.cmd`. Las propiedades `-D` con puntos van entre comillas (`"-Dalgo.con.puntos=valor"`).
- `groupId` `com.shop`, versión `0.1.0-SNAPSHOT`, paquete base `com.shop.returns`.
- Identificadores del código en inglés; documentación, comentarios y mensajes de commit en español.
- `returns-domain` no puede depender de Spring, MongoDB ni Kafka: solo de `reactor-core`.
- Tests unitarios `*Test` (Surefire, fase `test`); tests de integración `*IT` (Failsafe, fase `verify`), y solo en `returns-boot`.
- Nunca `.block()` en los tests.
- **Gate:** cada commit se hace solo con permiso de Pau. Mensaje de commit en español, terminando con `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Sin secretos en el repositorio.

## Review Focus

1. **Docker Desktop apagado al lanzar `verify`:** el IT debe fallar rápido con un mensaje claro, sin colgarse. La skill `build-and-test` comprueba `docker info` antes de lanzar los IT (Task 4) y el IT usa `@Testcontainers(disabledWithoutDocker = false)`, que hace que falle en lugar de saltarse el test sin avisar (Task 3).
2. **Saltos de línea de Windows en `mvnw`:** si git convierte el script `mvnw` a CRLF, deja de funcionar en Git Bash o Linux. `.gitattributes` fuerza `eol=lf` en `mvnw` y `eol=crlf` en `*.cmd` (Task 1).
3. **Un `JAVA_HOME` antiguo** (Pau tenía Java 18): el build debe fallar con un mensaje claro y no con errores raros de compilación. La regla `requireJavaVersion [25,)` va en el POM padre (Task 1).
4. **Puertos ocupados** (8080, 27017, 9092): los puertos de la aplicación y de Docker Compose se pueden cambiar con variables, y el README explica cómo (Tasks 2, 3 y 5).
5. **El dominio importa Spring por accidente:** Enforcer rompe el build. Se comprueba añadiendo la dependencia a propósito y viendo el fallo (Task 1).

---

### Task 1: Maven multimódulo con wrapper y reglas de dependencias

**Files:**
- Create: `pom.xml`, `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, `.gitignore`, `.gitattributes`
- Create: `returns-domain/pom.xml`, `returns-application/pom.xml`, `returns-infrastructure/pom.xml`, `returns-api-rest/pom.xml`, `returns-api-async/pom.xml`, `returns-boot/pom.xml`

**Interfaces:**
- Produces: artifactIds `returns-domain`, `returns-application`, `returns-infrastructure`, `returns-api-rest`, `returns-api-async` y `returns-boot`, con las dependencias de la tabla de abajo. El POM padre fija `java.version=25` y `spring-cloud.version=2026.0.1`, importa el BOM `spring-cloud-dependencies` en `<dependencyManagement>`, declara las versiones de los propios módulos y configura en `<pluginManagement>` Surefire (`**/*Test.java`) y Failsafe (`**/*IT.java`, objetivos `integration-test` y `verify`).

| Módulo | Dependencias en la etapa 0 |
|---|---|
| `returns-domain` | `io.projectreactor:reactor-core` |
| `returns-application` | `returns-domain`, `org.springframework:spring-context` |
| `returns-infrastructure` | `returns-domain`, `returns-application` |
| `returns-api-rest` | `returns-application` |
| `returns-api-async` | `returns-application` |
| `returns-boot` | los cinco anteriores, `spring-boot-starter-webflux`, `spring-boot-starter-actuator`; tests: `spring-boot-starter-webflux-test` (o el starter de test que use Boot 4.2), `spring-boot-testcontainers`, `testcontainers-junit-jupiter`, `testcontainers-mongodb`, `testcontainers-kafka` |

Las dependencias de MongoDB, Kafka, OpenAPI, MapStruct y Resilience4j **no** se añaden en esta etapa: llegan con la etapa que las usa.

- [ ] **Step 1: Copiar el Maven Wrapper**

Descarga un proyecto vacío de `https://start.spring.io/starter.zip?type=maven-project&bootVersion=4.2.1&javaVersion=25` en el directorio temporal de la sesión, extráelo allí y copia **solo** `mvnw`, `mvnw.cmd` y `.mvn/` a la raíz del proyecto.

- [ ] **Step 2: Escribir `.gitattributes` y `.gitignore`**

`.gitattributes`: `* text=auto`, `mvnw text eol=lf`, `*.cmd text eol=crlf`.
`.gitignore`: `target/`, `.idea/`, `*.iml`, `.vscode/`, `.env`, `.env.*`, `*.log`.

- [ ] **Step 3: Escribir el POM padre y los 6 POM de módulo**

`<packaging>pom</packaging>` en el padre y `<modules>` en el orden de la tabla. Añade en el padre `maven-enforcer-plugin` con la regla `requireJavaVersion` (`[25,)`, mensaje: "Este proyecto necesita Java 25. Revisa JAVA_HOME."). En `returns-domain/pom.xml`, `maven-enforcer-plugin` con `bannedDependencies` que excluye `org.springframework*`, `org.mongodb*` y `org.apache.kafka*` (incluidas las transitivas) y el mensaje "returns-domain no puede depender de Spring, MongoDB ni Kafka (arquitectura hexagonal)". En `returns-boot`, `spring-boot-maven-plugin`. El parent de Spring Boot ya gestiona la versión de Lombok; se añade cuando haga falta.

- [ ] **Step 4: Comprobar que el build pasa**

Run: `.\mvnw.cmd -q verify`
Expected: termina sin errores (código 0). La primera vez descarga Maven y las dependencias.

- [ ] **Step 5: Comprobar que la regla del dominio funciona**

Añade temporalmente `spring-context` a `returns-domain/pom.xml`.
Run: `.\mvnw.cmd -q -pl returns-domain validate`
Expected: FALLA con el mensaje "returns-domain no puede depender de Spring...".
Quita la dependencia y vuelve a ejecutar el comando: ahora pasa.

- [ ] **Step 6: Comprobar el mensaje de la versión de Java**

Run: `$env:JAVA_HOME="C:\no-existe"; .\mvnw.cmd -q validate; $env:JAVA_HOME=[Environment]::GetEnvironmentVariable("JAVA_HOME","Machine")`
Expected: falla diciendo que no encuentra Java. Es suficiente para comprobar que el wrapper usa `JAVA_HOME`. La regla `requireJavaVersion` queda revisada en el paso 3.

- [ ] **Step 7: Commit (con permiso de Pau)**

```powershell
git add pom.xml mvnw mvnw.cmd .mvn .gitignore .gitattributes returns-*/pom.xml
git commit -m "Esqueleto Maven multimódulo con reglas de arquitectura"
```

---

### Task 2: Aplicación que arranca con endpoint de salud

**Files:**
- Create: `returns-boot/src/main/java/com/shop/returns/ReturnsApplication.java`
- Create: `returns-boot/src/main/resources/application.yml`
- Create: `returns-boot/src/main/resources/application-local.yml`
- Test: `returns-boot/src/test/java/com/shop/returns/HealthEndpointTest.java`

**Interfaces:**
- Consumes: el módulo `returns-boot` de Task 1.
- Produces: la clase `com.shop.returns.ReturnsApplication` (`@SpringBootApplication`), que escanea `com.shop.returns` y por tanto encontrará los beans de todos los módulos en las etapas siguientes; el perfil `local`, y el puerto `${SERVER_PORT:8080}`.

- [ ] **Step 1: Escribir el test que falla**

```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class HealthEndpointTest {

    @Autowired WebTestClient client;

    @Test
    void health_endpoint_reports_up() {
        client.get().uri("/actuator/health").exchange()
              .expectStatus().isOk()
              .expectBody().jsonPath("$.status").isEqualTo("UP");
    }
}
```

- [ ] **Step 2: Ejecutarlo y ver que falla**

Run: `.\mvnw.cmd -q -pl returns-boot -am test "-Dtest=HealthEndpointTest" "-Dsurefire.failIfNoSpecifiedTests=false"`
Expected: FALLA porque no encuentra una clase `@SpringBootConfiguration`.

- [ ] **Step 3: Crear `ReturnsApplication` y `application.yml`**

`application.yml`: `spring.application.name: returns-service`, `server.port: ${SERVER_PORT:8080}`, `management.endpoints.web.exposure.include: health,info`. `application-local.yml` queda vacío, con un comentario que explica que ahí irá la configuración de desarrollo (datos de ejemplo y simulador de pagos).

- [ ] **Step 4: Ejecutar el test y ver que pasa**

Mismo comando que el paso 2. Expected: PASS.

- [ ] **Step 5: Arrancar la aplicación de verdad**

Run: `.\mvnw.cmd -q install -DskipTests` y después, en segundo plano, `.\mvnw.cmd -pl returns-boot spring-boot:run "-Dspring-boot.run.profiles=local"`
Comprueba: `Invoke-RestMethod http://localhost:8080/actuator/health` devuelve `status: UP`. Después detén la aplicación.

- [ ] **Step 6: Commit (con permiso de Pau)**

```powershell
git add returns-boot/src
git commit -m "Aplicación Spring Boot con endpoint de salud"
```

---

### Task 3: MongoDB y Kafka en Docker (Compose para local, Testcontainers para los IT)

**Files:**
- Create: `docker-compose.yml`
- Test: `returns-boot/src/test/java/com/shop/returns/ContainersSmokeIT.java`

**Interfaces:**
- Consumes: las dependencias de test de Testcontainers de `returns-boot` (Task 1).
- Produces: los servicios de Compose `mongodb` (imagen `mongo:8`, puerto `${MONGO_PORT:27017}`) y `kafka` (imagen `apache/kafka` en modo KRaft con un solo nodo, puerto `${KAFKA_PORT:9092}`, con *advertised listener* `localhost`), cada uno con *healthcheck*. Y el patrón de IT que copiarán las etapas siguientes: una clase `*IT` con `@Testcontainers` y contenedores `@Container static`.

- [ ] **Step 1: Escribir el IT de humo**

```java
@Testcontainers(disabledWithoutDocker = false)
class ContainersSmokeIT {

    @Container static MongoDBContainer mongo = new MongoDBContainer("mongo:8");
    @Container static KafkaContainer kafka = new KafkaContainer("apache/kafka:latest");

    @Test
    void mongo_and_kafka_start() {
        assertThat(mongo.isRunning()).isTrue();
        assertThat(kafka.isRunning()).isTrue();
        assertThat(mongo.getReplicaSetUrl()).startsWith("mongodb://");
        assertThat(kafka.getBootstrapServers()).isNotBlank();
    }
}
```

(Usa las clases de los paquetes de Testcontainers 2.x: `org.testcontainers.mongodb.MongoDBContainer` y `org.testcontainers.kafka.KafkaContainer`.)

- [ ] **Step 2: Ejecutar los IT**

Run: `docker info --format "{{.ServerVersion}}"` (debe responder con una versión) y después `.\mvnw.cmd -q -pl returns-boot -am verify`
Expected: PASS. En el log de Failsafe aparece `ContainersSmokeIT` con `Tests run: 1, Failures: 0`.

- [ ] **Step 3: Comprobar que falla bien sin Docker**

Cierra Docker Desktop y lanza el mismo `verify`.
Expected: FALLA en poco tiempo con un mensaje de Testcontainers sobre que no encuentra un entorno Docker válido. Vuelve a abrir Docker Desktop.

- [ ] **Step 4: Escribir `docker-compose.yml` y probarlo**

Run: `docker compose up -d` y después `docker compose ps`
Expected: `mongodb` y `kafka` en estado `healthy`. Luego `docker compose down`.

- [ ] **Step 5: Commit (con permiso de Pau)**

```powershell
git add docker-compose.yml returns-boot/src/test
git commit -m "MongoDB y Kafka con Docker Compose y Testcontainers"
```

---

### Task 4: AI Harness

**Files:**
- Create: `CLAUDE.md`
- Create: `.claude/settings.json`
- Create: `.claude/rules/domain.md`, `.claude/rules/production-code.md`, `.claude/rules/tests.md`
- Create: `.claude/agents/implementer.md`, `.claude/agents/tester.md`, `.claude/agents/reviewer.md`
- Create: `.claude/skills/task-flow/SKILL.md`, `.claude/skills/build-and-test/SKILL.md`, `.claude/skills/new-use-case/SKILL.md`
- Create: `docs/harness/tracker.md`

**Interfaces:**
- Consumes: los comandos y las rutas de Tasks 1–3.
- Produces: los nombres de agente `implementer`, `tester` y `reviewer`; las skills `task-flow`, `build-and-test` y `new-use-case`; el formato del tracker; y el veredicto del revisor, exactamente `APROBADO` o `CAMBIOS NECESARIOS`. La etapa 1 usará todos estos nombres.

Contenido que cada fichero **debe** recoger (la redacción la decide quien lo escribe; todo en español salvo los nombres técnicos):

- **`CLAUDE.md`:** qué es el servicio (un párrafo); la tabla de módulos y la regla de que las dependencias apuntan hacia dentro; los comandos de `build-and-test`; los tiers XS/S y M/L de §5.8 del diseño; los gates (commit y push siempre con permiso de Pau; nada de secretos; nunca `.block()` fuera de tests); que el flujo de cada tarea está en la skill `task-flow`; y que las explicaciones a Pau van en español y paso a paso.
- **`.claude/settings.json`:** `permissions.ask` con `Bash(git commit:*)`, `Bash(git push:*)`, `PowerShell(git commit:*)` y `PowerShell(git push:*)`; `permissions.deny` con `Read(./.env)`, `Read(./.env.*)`, `Bash(*mvnw* deploy*)` y `PowerShell(*mvnw* deploy*)`.
- **`.claude/rules/domain.md`** (`paths: returns-domain/**`): solo Java y Reactor; entidades y value objects como `record`; cambios de estado que devuelven un objeto nuevo; excepciones de dominio propias; los ports son interfaces que devuelven `Mono`/`Flux`.
- **`.claude/rules/production-code.md`** (`paths: returns-*/src/main/**`): inyección por constructor con `@RequiredArgsConstructor` y campos `final`; beans *stateless*; nada de `.block()`; `map` para transformaciones síncronas y `flatMap` para encadenar operaciones asíncronas; código bloqueante solo con `subscribeOn(Schedulers.boundedElastic())`; nombres `*Command`, `*CommandHandler`, `*Query`, `*QueryHandler`, `*Port`, `*Adapter`, `*Validator`, `*Strategy` y `*Step`; nada de `catch` vacíos.
- **`.claude/rules/tests.md`** (`paths: returns-*/src/test/**`): `*Test` unitarios sin Spring, con `@ExtendWith(MockitoExtension.class)`, BDDMockito (`given`/`then`), AssertJ y `StepVerifier` terminado en `verify*()`; `*IT` solo en `returns-boot`, con Testcontainers; un comportamiento por test, con nombres que lo describen.
- **`.claude/agents/implementer.md`:** frontmatter `name: implementer`, una `description` que diga cuándo usarlo y `tools: Read, Grep, Glob, Edit, Write, Bash, PowerShell`. En el cuerpo:
  - Lee primero la spec de la tarea, las reglas y el código vecino.
  - Implementa **solo** el alcance aprobado y no escribe tests (solo los adapta si un cambio rompe la compilación).
  - Termina compilando con `.\mvnw.cmd -q -pl <módulo> -am compile`.
  - Responde con: ficheros cambiados, la salida real de la compilación y las dudas `suspected`.
- **`.claude/agents/tester.md`:** `name: tester`, mismas herramientas. En el cuerpo:
  - Solo crea o modifica ficheros bajo `src/test/`.
  - Escribe un test por cada regla de la spec, incluidos los casos de error.
  - Ejecuta los tests unitarios del módulo y, si hay IT, `verify` en `returns-boot`.
  - Responde con la salida real de Maven (número de tests, fallos) y, si encuentra un fallo del código de producción, lo describe **sin arreglarlo**.
- **`.claude/agents/reviewer.md`:** `name: reviewer`, `tools: Read, Grep, Glob` (**solo lectura**). Recibe la lista de ficheros cambiados y la spec. Revisa:
  - que el cambio cumple la spec;
  - las reglas de `.claude/rules/` y la dirección de las dependencias entre módulos;
  - que el tester no ha tocado nada fuera de `src/test/`;
  - que no hay secretos;
  - que cada regla tiene su test.

  Responde con hallazgos ordenados por gravedad (`ALTA`, `MEDIA`, `BAJA`), cada uno con su fichero y línea, y una última línea con exactamente `VEREDICTO: APROBADO` o `VEREDICTO: CAMBIOS NECESARIOS`.
- **`.claude/skills/task-flow/SKILL.md`:** el flujo de §5.8 del diseño, paso a paso:
  1. Aclarar la tarea y dimensionarla (XS/S o M/L).
  2. En M/L, escribir la spec en `docs/specs/` y pedir la aprobación de Pau.
  3. `implementer`, luego `tester`, luego `reviewer`.
  4. Si el veredicto es `CAMBIOS NECESARIOS`, se pasan los hallazgos al `implementer` (o al `tester` si son de tests) y se repite. Como máximo 3 vueltas; después decide Pau.
  5. Verificación final con `.\mvnw.cmd verify`.
  6. Apuntar los hechos en el tracker.
  7. Resumen para Pau y petición de permiso para el commit.
- **`.claude/skills/build-and-test/SKILL.md`:** los comandos de compilar un módulo (`-pl <módulo> -am`), ejecutar un test (`"-Dtest=Clase"` con `"-Dsurefire.failIfNoSpecifiedTests=false"`), `verify` con los IT (comprobando antes `docker info`), reanudar con `-rf :<módulo>`, `dependency:tree` y arrancar con el perfil `local`. Con la nota de las comillas en PowerShell.
- **`.claude/skills/new-use-case/SKILL.md`:** checklist en orden: dominio (record o regla) → port → command o query con su handler → validador o estrategia si aplica → adapter → endpoint o listener → tests unitarios de cada pieza → IT de punta a punta → nota en `docs/aprendizaje/`.
- **`docs/harness/tracker.md`:** una cabecera que explica los estados `confirmed` (con evidencia: comando y resultado), `suspected` y `unproven`, más una sección `## Etapa 0` con los hechos confirmados de Tasks 1–3 (comandos y resultados reales).

- [ ] **Step 1: Escribir los ficheros del harness**

- [ ] **Step 2: Comprobar que los agentes y las skills se cargan**

Run: `claude agents` (o, si ese comando no existe en la versión instalada, abre una sesión de Claude Code en la carpeta y escribe `/agents`).
Expected: aparecen `implementer`, `tester` y `reviewer` como agentes del proyecto.

- [ ] **Step 3: Primera revisión real con el `reviewer`**

Lanza el agente `reviewer` con la lista de ficheros de Tasks 1–4 y la spec de diseño como referencia.
Expected: un informe con el formato de hallazgos y una última línea `VEREDICTO: ...`. Si es `CAMBIOS NECESARIOS`, corrige los hallazgos `ALTA` y `MEDIA` y repite (máximo 3 vueltas). Anota el resultado en el tracker.

- [ ] **Step 4: Commit (con permiso de Pau)**

```powershell
git add CLAUDE.md .claude docs/harness
git commit -m "AI Harness: instrucciones, agentes, skills, tracker y gates"
```

---

### Task 5: README, nota de aprendizaje y preguntas de repaso

**Files:**
- Create: `README.md`
- Create: `docs/aprendizaje/00-esqueleto-y-harness.md`

**Interfaces:**
- Consumes: todo lo anterior.
- Produces: el formato de las notas de aprendizaje que seguirán las etapas siguientes: qué hemos construido → conceptos (cada uno con "qué es", "por qué aquí" y "frase para la entrevista") → cómo se comprobó → preguntas de repaso.

- [ ] **Step 1: Escribir el `README.md`**

Requisitos (JDK 25 y Docker Desktop arrancado); cómo compilar, ejecutar los tests y los IT; cómo arrancar con `docker compose up -d` y el perfil `local`; cómo cambiar los puertos (`SERVER_PORT`, `MONGO_PORT`, `KAFKA_PORT`); la estructura de módulos; y un enlace al diseño y al harness.

- [ ] **Step 2: Escribir la nota de aprendizaje**

Conceptos que debe cubrir: proyecto multimódulo, POM padre y `dependencyManagement`/BOM; Maven Wrapper; las fases `test` y `verify` (Surefire frente a Failsafe, `*Test` frente a `*IT`); arquitectura hexagonal y por qué el Enforcer la protege; Docker Compose frente a Testcontainers; Actuator y el health check; las piezas del harness (instrucciones, rules, agents, skills, tracker y gates) y por qué el revisor es de solo lectura. Al final, **5 preguntas de entrevista** para Pau, sin las respuestas: las corregimos juntos.

- [ ] **Step 3: Verificación final**

Run: `.\mvnw.cmd -q verify` (con Docker Desktop arrancado)
Expected: termina sin errores, con `HealthEndpointTest` y `ContainersSmokeIT` en verde.

- [ ] **Step 4: Commit (con permiso de Pau)**

```powershell
git add README.md docs/aprendizaje
git commit -m "README y nota de aprendizaje de la etapa 0"
```
