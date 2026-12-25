---
paths:
  - "returns-*/src/test/**"
---

# Reglas de los tests

## Unitarios (`*Test`, fase `test`)
- **Sin Spring**: `@ExtendWith(MockitoExtension.class)`, `@Mock` y la clase bajo prueba creada con `new` o `@InjectMocks`.
- Estilo BDD: `given(...)` / `then(...)` de BDDMockito y aserciones con AssertJ (`assertThat`).
- Flujos reactivos con `StepVerifier`, terminando siempre en `verify()`, `verifyComplete()` o `verifyError...()`. **Nunca `.block()`.**
- El dominio se prueba sin mocks: es Java puro.
- Un comportamiento por test. Nombre que lo describe: `rejects_return_after_30_days`.
- Cada regla de la spec tiene al menos un test del caso correcto y otro del caso de error.

## Integración (`*IT`, fase `verify`)
- Solo en `returns-boot`, con Testcontainers (MongoDB y Kafka reales) y `@Testcontainers(disabledWithoutDocker = false)`.
- Contenedores `static` compartidos por la clase; `@ServiceConnection` o `@DynamicPropertySource` para conectarlos.
- Comprueban de punta a punta: la petición HTTP con `WebTestClient`, lo guardado en MongoDB y los eventos emitidos a Kafka.
- Cada test deja los datos como los encontró o usa ids únicos, para no depender del orden.
