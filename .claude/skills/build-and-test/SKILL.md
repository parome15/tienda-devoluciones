---
name: build-and-test
description: Comandos de Maven de este proyecto (compilar, ejecutar tests, tests de integración, arrancar en local, árbol de dependencias). Úsalo antes de lanzar cualquier build o test.
---

# Build y tests

Siempre desde la raíz del proyecto, en PowerShell y con el wrapper `.\mvnw.cmd` (no hace falta tener Maven instalado).

> **PowerShell y `-D`:** las propiedades con puntos van **entre comillas**: `"-Dspring-boot.run.profiles=local"`. Sin comillas, PowerShell las parte por el punto.

| Para qué | Comando |
|---|---|
| Compilar un módulo y lo que necesita | `.\mvnw.cmd -q -pl returns-application -am compile` |
| Tests unitarios de todo | `.\mvnw.cmd -q test` |
| Tests unitarios de un módulo | `.\mvnw.cmd -q -pl returns-domain -am test` |
| Un solo test | `.\mvnw.cmd -q -pl returns-application -am test "-Dtest=RequestReturnCommandHandlerTest" "-Dsurefire.failIfNoSpecifiedTests=false"` |
| Todo, con los tests de integración | `.\mvnw.cmd -q verify` (antes, comprueba Docker; ver abajo) |
| Reanudar un build que falló en un módulo | `.\mvnw.cmd -q install -rf :returns-infrastructure` |
| Ver de dónde viene una dependencia | `.\mvnw.cmd -q -pl returns-boot dependency:tree` |
| Generar código (OpenAPI) antes de abrir el IDE | `.\mvnw.cmd -q compile` |

## Tests de integración: antes, Docker

```powershell
docker info --format "{{.ServerVersion}}"
```

Si da error, Docker Desktop está apagado: los `*IT` fallarán con *"Could not find a valid Docker environment"*. Pide a Pau que lo abra; no lo arranques ni lo pares tú.

## Arrancar la aplicación en local

```powershell
docker compose up -d
.\mvnw.cmd -q install -DskipTests
.\mvnw.cmd -pl returns-boot spring-boot:run "-Dspring-boot.run.profiles=local"
```

Comprueba con `Invoke-RestMethod http://localhost:8080/actuator/health`. Para pararlo todo, detén la aplicación y ejecuta `docker compose down`.

**Puertos ocupados:** cambia `SERVER_PORT`, `MONGO_PORT` o `KAFKA_PORT` (por ejemplo `$env:SERVER_PORT="8081"` antes de arrancar).

## Dónde mirar los resultados
- Unitarios: `<módulo>/target/surefire-reports/*.txt`
- Integración: `returns-boot/target/failsafe-reports/*.txt`

Una tarea solo está verde si has **leído** el resultado: código de salida 0 y `Failures: 0, Errors: 0`.
