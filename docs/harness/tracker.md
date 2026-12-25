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
| Un JDK anterior al 25 falla con "Este proyecto necesita Java 25" | `unproven` | La regla `requireJavaVersion [25,)` está en el POM padre, pero no se ha probado con un JDK antiguo |
| Todos los módulos tienen JUnit, AssertJ, BDDMockito y `StepVerifier` sin romper la regla del dominio | `confirmed` | Test temporal en `returns-domain`: sin las dependencias, "package org.assertj.core.api does not exist"; con ellas, `Tests run: 1, Failures: 0`. Test borrado después |
| La aplicación arranca y `/actuator/health` responde `UP` | `confirmed` | `HealthEndpointTest`: `Tests run: 1, Failures: 0`. Arranque real con el perfil `local`: "Netty started on port 8080", `status: UP` |
| Testcontainers levanta MongoDB 8 y Kafka | `confirmed` | `ContainersSmokeIT`: `Tests run: 1, Failures: 0, Errors: 0` |
| Sin Docker, los IT fallan rápido y con un mensaje claro | `confirmed` | Con Docker Desktop cerrado: falla en 12 s con "Could not find a valid Docker environment" |
| Simular "sin Docker" con un `DOCKER_HOST` inválido no sirve | `confirmed` | Testcontainers vuelve a la estrategia guardada en `~/.testcontainers.properties` (npipe) y el test pasa |
| `docker compose up -d` deja MongoDB y Kafka en `healthy` | `confirmed` | `docker compose ps`: los dos `Up (healthy)` en 13 s |
| Los agentes `implementer`, `tester` y `reviewer` se cargan en Claude Code | `unproven` | Pendiente de comprobar con `/agents` al abrir una sesión en esta carpeta |

### Primera revisión del `reviewer` (etapa 0)

- **Vuelta 1:** `CAMBIOS NECESARIOS`, con 0 ALTA y 2 MEDIA:
  1. `CLAUDE.md` permitía `.block()` en los tests → corregido.
  2. Los módulos no tenían dependencias de test → añadidas en el POM padre.

  Se corrigió también, aunque era BAJA, que `CLAUDE.md` no mencionaba Spring en `returns-application`.
- **Vuelta 2:** `APROBADO`. Las dos MEDIA corregidas, sin efectos secundarios.
- **Hallazgos BAJA pendientes** (no bloquean):
  - El Enforcer solo protege `returns-domain`; nada impide que `application` o `api-*` dependan de `infrastructure`.
  - Las reglas de `settings.json` son de prefijo: `git -C . commit` no pide permiso, y `Read(./.env)` no impide leerlo por la terminal. Es un límite conocido del gate.
  - `apache/kafka:latest` no es reproducible; conviene fijar la versión.
