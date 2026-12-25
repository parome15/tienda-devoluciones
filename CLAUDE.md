# Servicio de devoluciones y reembolsos — instrucciones para Claude

Proyecto de práctica de Pau para prepararse una entrevista de trabajo como junior en un equipo de devoluciones y reembolsos de un e-commerce. Es un microservicio **Java 25 + Spring Boot WebFlux**, reactivo y orientado a eventos: los clientes solicitan devoluciones de pedidos entregados, el equipo de soporte las aprueba o rechaza, y las aprobadas se reembolsan al método de pago original.

- Diseño completo: `docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md`.
- **Pau está aprendiendo.** Explícale cada paso en español, con palabras sencillas, y relaciónalo con lo que le pueden preguntar en una entrevista. Nada de avanzar a la siguiente etapa sin que la anterior esté entendida.

## Arquitectura hexagonal

Las dependencias **solo apuntan hacia dentro**. `returns-domain` no conoce Spring, MongoDB ni Kafka; Maven Enforcer rompe el build si alguien lo intenta.

| Módulo | Contiene | Depende de |
|---|---|---|
| `returns-domain` | Entidades y value objects (`record`), eventos de dominio, excepciones y **ports** | solo `reactor-core` |
| `returns-application` | `*Command`/`*CommandHandler`, `*Query`/`*QueryHandler`, `*Validator`, `*Strategy`, `*Step` | domain, Spring (contexto y anotaciones) |
| `returns-infrastructure` | `*Adapter` de MongoDB, Kafka y pagos | domain, application |
| `returns-api-rest` | Contrato OpenAPI, controladores y errores HTTP | application |
| `returns-api-async` | Consumidores de Kafka | application |
| `returns-boot` | Arranque, configuración y **tests de integración** | todos |

Paquete base: `com.shop.returns`. Identificadores en inglés; comentarios, documentación y commits en español.

## Comandos (PowerShell, desde la raíz)

Los detalles están en la skill `build-and-test`. Lo más usado:

- Compilar un módulo: `.\mvnw.cmd -q -pl <módulo> -am compile`
- Tests unitarios: `.\mvnw.cmd -q test`
- Todo, con los tests de integración (Docker Desktop arrancado): `.\mvnw.cmd -q verify`
- Arrancar en local: `docker compose up -d` y después `.\mvnw.cmd -q install -DskipTests` y `.\mvnw.cmd -pl returns-boot spring-boot:run "-Dspring-boot.run.profiles=local"`

Las propiedades `-D` con puntos van **entre comillas** en PowerShell.

## Cómo se trabaja una tarea

El flujo completo está en la skill `task-flow`. Resumen:

- **Tier XS/S** (un arreglo pequeño): `implementer` → `tester` → `reviewer`.
- **Tier M/L** (una funcionalidad o una etapa): spec breve en `docs/specs/` aprobada por Pau → `implementer` → `tester` → `reviewer` → `.\mvnw.cmd verify` → aprobación de Pau.
- Si el `reviewer` dice `CAMBIOS NECESARIOS`, se vuelve al agente que corresponda. Como máximo 3 vueltas; después decide Pau.
- Cada hecho importante va al tracker `docs/harness/tracker.md`: `confirmed` solo con evidencia (comando y resultado real).
- Cada etapa termina con una nota en `docs/aprendizaje/` y preguntas de repaso para Pau.

## Gates: siempre con permiso de Pau

- `git commit` y `git push`.
- Cualquier cambio de diseño o de alcance respecto a la spec aprobada.
- Borrar datos, volúmenes de Docker o ramas.

## Reglas que no se negocian

- Nada de secretos ni credenciales en el código o en la configuración. `.env` no se lee ni se sube.
- Nunca `.block()`, ni en producción ni en los tests (en los tests, `StepVerifier`).
- "Debería funcionar" no vale: una tarea está terminada cuando se ha visto la salida real de los tests.
