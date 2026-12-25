# Servicio de devoluciones y reembolsos

Proyecto de práctica: un microservicio **Java 25 + Spring Boot WebFlux**, reactivo y orientado a eventos, para gestionar las devoluciones y los reembolsos de una tienda online. Se construye por etapas, con un **AI Harness** de tres agentes (implementar → testear → revisar).

- Diseño: [`docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md`](docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md)
- Harness: [`CLAUDE.md`](CLAUDE.md), [`.claude/`](.claude) y el tracker [`docs/harness/tracker.md`](docs/harness/tracker.md)
- Notas de aprendizaje: [`docs/aprendizaje/`](docs/aprendizaje)

## Requisitos

- **JDK 25** (por ejemplo, Eclipse Temurin). Comprueba con `java -version` y que `JAVA_HOME` apunte a él.
- **Docker Desktop** arrancado, para los tests de integración y para ejecutar en local.
- No hace falta instalar Maven: se usa el wrapper `mvnw.cmd` (Windows) o `./mvnw` (Linux o Mac).

## Estructura (arquitectura hexagonal)

| Módulo | Contiene |
|---|---|
| `returns-domain` | Reglas de negocio y ports. Sin frameworks (el build lo comprueba) |
| `returns-application` | Casos de uso: commands, queries, validadores, estrategias y pasos |
| `returns-infrastructure` | Adapters de MongoDB, Kafka y del proveedor de pagos |
| `returns-api-rest` | API REST (contrato OpenAPI) |
| `returns-api-async` | Consumidores de Kafka |
| `returns-boot` | Arranque, configuración y tests de integración |

## Compilar y probar

Desde la raíz del proyecto, en PowerShell:

```powershell
.\mvnw.cmd -q test        # tests unitarios (*Test)
.\mvnw.cmd -q verify      # unitarios + integración (*IT, necesitan Docker)
```

Resultados en `<módulo>/target/surefire-reports` (unitarios) y `returns-boot/target/failsafe-reports` (integración).

## Ejecutar en local

```powershell
docker compose up -d                    # MongoDB y Kafka
.\mvnw.cmd -q install -DskipTests
.\mvnw.cmd -pl returns-boot spring-boot:run "-Dspring-boot.run.profiles=local"
```

Comprueba que está vivo: `Invoke-RestMethod http://localhost:8080/actuator/health` debe responder `status: UP`.

Para parar: detén la aplicación con `Ctrl+C` y ejecuta `docker compose down`.

### Si un puerto está ocupado

| Variable | Por defecto | Para |
|---|---|---|
| `SERVER_PORT` | 8080 | La aplicación |
| `MONGO_PORT` | 27017 | MongoDB en Docker Compose |
| `KAFKA_PORT` | 9092 | Kafka en Docker Compose |

Ejemplo: `$env:SERVER_PORT="8081"` antes de arrancar la aplicación, o `$env:MONGO_PORT="27018"; docker compose up -d`.

> En PowerShell, las propiedades `-D` con puntos van entre comillas: `"-Dspring-boot.run.profiles=local"`.
