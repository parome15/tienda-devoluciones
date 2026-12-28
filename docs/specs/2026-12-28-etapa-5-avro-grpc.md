# Spec · Etapa 5 · Avro con *schema registry* y un endpoint gRPC

Fecha: 2026-12-28
Estado: **aprobada por Pau el 2026-12-28** (D1: A, todo `returns.events` en Avro · D2: A, Confluent Schema Registry · D3: A, `GetReturn` y `ListOrderReturns`)
Tier: **M/L** (cambia el contrato de los eventos, añade un módulo nuevo, toca infraestructura, arranque, `docker-compose.yml` y los IT)
Diseño de referencia: `docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md` (§2, §5.5, §5.9 punto 5 y §7)

## 1. Objetivo

Es la etapa opcional del diseño. Tiene dos partes independientes:

1. **Avro con *schema registry*** para los eventos que publicamos en `returns.events`. Hoy van en JSON y nadie comprueba que el formato no cambie sin avisar. Con Avro, el formato es un **esquema** (`.avsc`) guardado en un registro central, y el registro **rechaza los cambios incompatibles** antes de que lleguen a Kafka.
2. **Un endpoint gRPC** de solo lectura para consultar devoluciones. Es un segundo adaptador de entrada al lado de la API REST, que usa **los mismos `QueryHandler`** sin tocar la capa de aplicación. Es la mejor demostración de para qué sirve la arquitectura hexagonal.

Ideas nuevas de esta etapa:

- **Serialización binaria con esquema** (Avro) frente a JSON.
- **Schema registry y compatibilidad de esquemas** (`BACKWARD`): qué cambios se pueden hacer sin romper a los consumidores.
- **Contract-first con Protocol Buffers** (`.proto`), igual que hicimos con OpenAPI.
- **gRPC:** HTTP/2, código generado, códigos de estado propios (`NOT_FOUND`, `INVALID_ARGUMENT`…).
- **Puente entre Reactor y gRPC** sin `.block()`.

## 2. Parte A · Avro en `returns.events`

### 2.1 Qué cambia y qué no

- **Cambia:** el valor de los mensajes de `returns.events` pasa de JSON a **Avro binario** con el formato de Confluent (un byte mágico, el id del esquema en el registro y los datos).
- **No cambia:**
  - la clave del mensaje (el id de la devolución, en bytes UTF-8), así que el orden por devolución se mantiene;
  - cuándo se publica (después de guardar en MongoDB) y qué pasa si falla el envío (`log.error` y no se propaga): el límite del Transactional Outbox sigue igual;
  - los eventos de dominio: `returns-domain` no se entera de Avro;
  - `orders.delivered` y `orders.delivered.dlq` siguen en JSON. Son el contrato del servicio de pedidos y no son nuestros (§9).

### 2.2 El esquema

Fichero `returns-infrastructure/src/main/avro/return-event.avsc`, con *namespace* `com.shop.returns.infrastructure.messaging.avro`. Copia los campos de `ReturnEventMessage` para que el contrato no cambie de significado:

| Campo | Tipo Avro | Obligatorio |
|---|---|---|
| `eventType` | `enum ReturnEventType { ReturnRequested, ReturnApproved, ReturnRejected, ReturnRefunded }` | sí |
| `returnId` | `string` | sí |
| `orderId` | `string` | sí |
| `refundAmount` | `["null", "string"]`, por defecto `null` | no |
| `currency` | `["null", "string"]`, por defecto `null` | no |
| `paymentMethod` | `["null", "string"]`, por defecto `null` | no |
| `refundReference` | `["null", "string"]`, por defecto `null` | no |
| `rejectionReason` | `["null", "string"]`, por defecto `null` | no |
| `occurredAt` | `string` (ISO-8601) | sí |

- El importe y la fecha siguen como texto, igual que en el JSON. Así no hay que elegir precisión ni escala (`decimal` de Avro las necesita fijas) y no se pierden los nanosegundos de la fecha. Es una decisión de Claude: se explica en la nota y queda como mejora posible (§9).
- `eventType` es un `enum`: un valor desconocido no se puede escribir.
- La clase Java (`SpecificRecord`) la genera el `avro-maven-plugin` al compilar, igual que openapi-generator genera los DTO.

### 2.3 Cómo se publica

- `ReturnEventMessage` (el record JSON) se sustituye por un mapper `ReturnEventAvroMapper` que convierte el `ReturnEvent` de dominio en el record Avro generado. Sigue siendo un `switch` con patrones sin `default`.
- Spring Cloud Stream con **codificación nativa** (`use-native-encoding: true` en el binding `returnEvents`): el binder no convierte nada, y el `KafkaAvroSerializer` de Confluent escribe los bytes y registra el esquema.
- Propiedades nuevas (en `application.yml`, sin secretos):
  - `schema.registry.url`, por defecto `http://localhost:8081`;
  - `auto.register.schemas: true` (§8, límite conocido);
  - tiempos máximos del cliente del registro, para que un registro caído no deje colgado el envío más que Kafka caído hoy (unos 3 segundos).
- La compatibilidad del *subject* `returns.events-value` es la del registro por defecto, **`BACKWARD`**: un consumidor con el esquema nuevo puede leer los mensajes escritos con el anterior.

### 2.4 Infraestructura local y de tests

- `docker-compose.yml`: servicio nuevo `schema-registry` (`confluentinc/cp-schema-registry` con versión fija), puerto `${SCHEMA_REGISTRY_PORT:-8081}`, conectado al Kafka que ya hay y con *healthcheck*.
- Tests de integración: `KafkaContainerSupport` arranca también un contenedor del registro en la misma red de Testcontainers que Kafka, y pasa su URL a Spring.
- Para leer los eventos a mano: `kafka-avro-console-consumer`, que viene en la imagen del registro.

## 3. Parte B · Endpoint gRPC de consulta

### 3.1 El contrato

Fichero `returns-api-grpc/src/main/proto/returns.proto` (paquete `shop.returns.v1`):

```proto
service ReturnQueryService {
  rpc GetReturn (GetReturnRequest) returns (ReturnResponse);
  rpc ListOrderReturns (ListOrderReturnsRequest) returns (ListOrderReturnsResponse);
}
```

- `GetReturnRequest { string return_id = 1; }`
- `ListOrderReturnsRequest { string order_id = 1; }`
- `ReturnResponse`: los mismos datos que devuelve `GET /returns/{id}` (los campos de `ReturnView`: id, pedido, estado, líneas, importe como texto y moneda, motivo de rechazo, justificante del reembolso y fecha de solicitud como texto ISO-8601). Los campos que no aplican quedan vacíos.
- `ListOrderReturnsResponse { repeated ReturnResponse returns = 1; }`
- El código Java lo genera `protobuf-maven-plugin` con el plugin de gRPC.

### 3.2 Comportamiento y errores

| Caso | REST hoy | gRPC |
|---|---|---|
| La devolución existe | 200 | `OK` con la devolución |
| No existe | 404 | `NOT_FOUND` |
| `return_id` que no es un UUID o vacío | 400 | `INVALID_ARGUMENT` |
| `order_id` vacío o en blanco | 200 con lista vacía | `INVALID_ARGUMENT` (`OrderId` no acepta un id en blanco; REST no lo comprueba, se apunta en el tracker) |
| Pedido sin devoluciones | 200 con lista vacía | `OK` con lista vacía |
| Error inesperado (MongoDB caído…) | 500 sin detalles | `INTERNAL` sin detalles internos, y `log.error` con la traza |

- El mensaje de los errores de cliente no lleva datos personales.
- Solo consultas. Solicitar, aprobar, rechazar y reembolsar siguen solo por REST (§9).

### 3.3 Cómo se implementa

- **Módulo nuevo `returns-api-grpc`**, que depende solo de `returns-application` (igual que `returns-api-rest`). Lo añade `returns-boot`.
- **Spring gRPC** (`org.springframework.grpc`, la versión compatible con Spring Boot 4.2) arranca un servidor gRPC con Netty en su propio puerto, `spring.grpc.server.port: ${GRPC_PORT:9090}`, al lado del de WebFlux (8080).
- El servicio llama a `GetReturnQueryHandler` y `ListOrderReturnsQueryHandler` y responde por el `StreamObserver` **suscribiéndose al `Mono`**: `onNext` y `onCompleted` en el éxito, `onError` con el `Status` en el fallo. Nunca `.block()`.
- La conversión de `ReturnView` a mensajes protobuf y de excepciones a `Status` va en clases pequeñas propias, con sus tests unitarios.
- *Reflection* de gRPC activada solo en el perfil `local`, para probar a mano con `grpcurl` sin tener el `.proto`.

## 4. D1 · ¿Qué hacemos con el topic `returns.events`?

- **A. Pasarlo entero a Avro** *(elegida por Pau)*. Es lo que se haría en un proyecto real antes de tener consumidores, y deja un solo contrato. Los IT de las etapas 3 y 4 que leen `returns.events` se adaptan para leer Avro.
- **B. Publicar en los dos formatos:** JSON en `returns.events` y Avro en un topic nuevo `returns.events.avro`. No rompe nada, pero duplica el código y el contrato, y la entrevista solo necesita uno.

## 5. D2 · ¿Qué *schema registry*?

- **A. Confluent Schema Registry** *(elegida por Pau)*. Es el más usado y el que sale en las entrevistas. La imagen es gratuita (Confluent Community License). Su serializador (`io.confluent:kafka-avro-serializer`) **no está en Maven Central**: hay que añadir el repositorio `https://packages.confluent.io/maven/` al POM.
- **B. Apicurio Registry** (Red Hat, licencia Apache 2). Todo está en Maven Central y entiende la API de Confluent, pero se usa menos.

## 6. D3 · ¿Qué expone gRPC?

- **A. Las dos consultas, `GetReturn` y `ListOrderReturns`** *(elegida por Pau)*. Reutiliza los handlers sin tocar la aplicación, y enseña un RPC con un resultado y otro con lista.
- **B. Solo `GetReturn`.** Menos trabajo, pero apenas cambia: la mayor parte del coste es montar gRPC.
- **C. Consultas y comandos.** Habría que decidir cómo se manda la versión para el `409` y cómo se traducen todas las excepciones. Es mucho trabajo para una etapa opcional.

## 7. Tests

**Unitarios** (en el módulo de cada clase):

- `ReturnEventAvroMapper`: los cuatro eventos, con los campos opcionales a `null` donde no aplican.
- Conversor de `ReturnView` a protobuf: todos los campos, con y sin reembolso y con y sin rechazo.
- Traducción de excepciones a `Status`: `ReturnNotFoundException` → `NOT_FOUND`, id inválido → `INVALID_ARGUMENT`, cualquier otra → `INTERNAL` sin el mensaje interno.
- El servicio gRPC con los handlers simulados (BDDMockito) y un `StreamObserver` de prueba: un `onNext` y un `onCompleted` en el éxito, solo `onError` en el fallo.

**De integración** (`returns-boot`, Testcontainers con MongoDB, Kafka y el registro):

- Solicitar, aprobar y reembolsar una devolución publica tres eventos que se leen con `KafkaAvroDeserializer`, en orden, con la clave correcta y los campos correctos.
- El esquema queda registrado en el *subject* `returns.events-value` con compatibilidad `BACKWARD`.
- **Evolución de esquemas,** contra el registro real:
  - un esquema con un campo opcional nuevo (con valor por defecto) es compatible;
  - con `BACKWARD` **no** son compatibles: añadir un campo obligatorio sin valor por defecto, cambiar `orderId` a `int` y quitar un símbolo del `enum`;
  - quitar `returnId` **sí** es compatible con `BACKWARD` (el lector nuevo ignora el campo que ya no existe) y **no** con `FORWARD`. *Corregido el 2026-12-28: la primera versión de la spec decía que quitarlo no era compatible con `BACKWARD`, y el registro real demuestra lo contrario.*
- Registro caído: la petición REST sigue respondiendo a tiempo (como con Kafka caído en la etapa 3) y se registra el `log.error`.
- gRPC con un canal real contra el servidor del test (puerto aleatorio): `GetReturn` encontrado, `NOT_FOUND`, `INVALID_ARGUMENT`, y `ListOrderReturns` con varias devoluciones y vacía.
- Los IT que leían `returns.events` en JSON pasan a leer Avro y siguen en verde.

## 8. Casos borde y límites conocidos

- **Registro caído al publicar:** el serializador no puede obtener el id del esquema y el envío falla. Igual que con Kafka caído, se registra y **el evento se pierde** (mismo límite del Outbox). El cliente del registro guarda en caché el id, así que si el registro cae después del primer envío, se sigue publicando.
- **`auto.register.schemas: true`:** la aplicación registra el esquema al primer envío. En producción se suele poner a `false` y registrar el esquema desde CI, para que nadie cambie el contrato sin revisión. Se explica en la nota.
- **gRPC sin seguridad (texto plano, sin TLS ni autenticación),** igual que la API REST de este proyecto. Queda fuera (§9).
- **`return_id` muy largo o con caracteres raros:** se rechaza como `INVALID_ARGUMENT` porque no es un UUID. `order_id` no tiene límite de longitud, igual que en REST y en el consumidor de la etapa 4.
- **Puerto 9090 ocupado:** se puede cambiar con `GRPC_PORT`.
- **Cancelación del cliente gRPC:** si el cliente cancela, la suscripción al `Mono` se cancela también, para no seguir consultando MongoDB para nadie.

## 9. Fuera de alcance

- Avro en `orders.delivered` y en la DLQ (son del servicio de pedidos).
- Importe como `decimal` y fecha como `timestamp` lógicos de Avro.
- Comandos por gRPC, *streaming* de gRPC, TLS y autenticación.
- Un consumidor nuestro de `returns.events`.
- Registrar el esquema desde CI.

## 10. Hecho cuando

- `.\mvnw.cmd -q verify` en verde, con los tests nuevos vistos fallar con una mutación.
- `reviewer` en `APROBADO`.
- Prueba a mano en local: `docker compose up -d` con el registro, eventos leídos con `kafka-avro-console-consumer`, el esquema consultado en `http://localhost:8081/subjects`, y `grpcurl` contra `GetReturn` y `ListOrderReturns`.
- Nota `docs/aprendizaje/05-avro-grpc.md` con sus preguntas de repaso, y el tracker al día.
