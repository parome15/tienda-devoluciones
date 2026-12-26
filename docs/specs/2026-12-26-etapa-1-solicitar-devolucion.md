# Spec · Etapa 1 · Solicitar una devolución

Fecha: 2026-12-26
Estado: **aprobada por Pau el 2026-12-26**
Tier: **M/L** (toca los seis módulos y crea el primer contrato de la API)
Diseño de referencia: `docs/superpowers/specs/2026-12-25-tienda-devoluciones-design.md` (§5.2, §5.3, §5.4 y §5.9)

## 1. Objetivo

Que un cliente pueda **pedir la devolución** de productos de un pedido entregado con `POST /returns`. El servicio comprueba las reglas de negocio con una cadena de validadores, guarda la devolución en MongoDB en estado `REQUESTED`, calcula el importe a reembolsar y publica el evento de dominio `ReturnRequested`.

Es la primera rebanada vertical: atraviesa todas las capas, de la petición HTTP a la base de datos, y es la primera que pasa por los tres agentes.

## 2. Modelo de dominio que se crea (`returns-domain`)

Todo con `record`, inmutable y validado en el constructor compacto.

- **Value objects:** `OrderId` (texto no vacío), `ReturnId` (UUID; `ReturnId.newId()`), `ProductId` (texto no vacío) y `Money` (`BigDecimal` con 2 decimales + moneda; `add`, `multiply(int)`, `zero(moneda)`). En esta etapa la moneda es siempre `EUR`.
- **`Order`**: `id`, `customerId`, `lines` (`OrderLine`: `productId`, `name`, `category`, `quantity` ≥ 1, `unitPrice`), `status` (`CREATED`, `DELIVERED`), `deliveredAt` (`Instant`, obligatorio si está `DELIVERED`), `paymentMethod` (`CARD`, `GIFT_CARD`, `WALLET`) y `version`.
- **`ReturnRequest`**: `id`, `orderId`, `lines` (`ReturnLine`: `productId`, `quantity` ≥ 1, `reason`), `status`, `refundAmount`, `rejectionReason` (vacío en esta etapa), `requestedAt` y `version`.
  - Se crea con una fábrica `ReturnRequest.request(...)` que la deja en `REQUESTED`.
  - `ReturnStatus` tiene ya los cuatro estados (`REQUESTED`, `APPROVED`, `REJECTED`, `REFUNDED`), pero las transiciones se programan en la etapa 2.
- **`ReturnReason`** (enum): `DAMAGED`, `WRONG_ITEM`, `NOT_AS_DESCRIBED`, `NO_LONGER_NEEDED`, `OTHER`.
- **Evento:** `sealed interface ReturnEvent` con un único caso por ahora, `ReturnRequested(returnId, orderId, refundAmount, occurredAt)`. Los otros tres casos llegan con sus etapas.
- **Excepciones de dominio:** `OrderNotFoundException` y `ReturnRuleViolationException`, que lleva un **código de regla** (enum `ReturnRule`) y un mensaje que explica qué ha fallado.
- **Ports:**
  - `OrderRepositoryPort`: `Mono<Order> findById(OrderId)` y `Mono<Order> save(Order)` (este último lo usan los datos de ejemplo y, en la etapa 4, el consumidor de Kafka).
  - `ReturnRepositoryPort`: `Mono<ReturnRequest> save(ReturnRequest)` y `Flux<ReturnRequest> findByOrderId(OrderId)`.

## 3. Reglas de negocio

Se comprueban **en este orden** (primero lo barato, al final lo que necesita leer otras devoluciones). La cadena **corta en el primer fallo** y se rechaza la solicitud entera: no hay devoluciones parciales.

| # | Regla | Si falla | Código de regla |
|---|---|---|---|
| R1 | El pedido existe | 404 | — (`OrderNotFoundException`) |
| R2 | El pedido está entregado (`DELIVERED`) | 422 | `ORDER_NOT_DELIVERED` |
| R3 | Han pasado **como mucho 30 días** desde la entrega. El día 30 todavía vale: se acepta si `ahora ≤ deliveredAt + 30 días` | 422 | `RETURN_WINDOW_EXPIRED` |
| R4 | Ningún producto es de una categoría excluida. La lista se configura en `returns.excluded-categories` (por defecto `HYGIENE` y `DIGITAL`) | 422 | `EXCLUDED_CATEGORY` |
| R5 | Cada producto de la solicitud está en el pedido | 422 | `PRODUCT_NOT_IN_ORDER` |
| R6 | Para cada producto, cantidad pedida + cantidad ya pedida en otras devoluciones `REQUESTED`, `APPROVED` o `REFUNDED` ≤ cantidad comprada. Las `REJECTED` no cuentan | 422 | `QUANTITY_EXCEEDED` |

- R1 y R2 van en un mismo validador (`OrderDeliveredValidator`): los dos miran el pedido. R5 y R6 van en `ReturnableQuantityValidator`. R3 es `ReturnWindowValidator` y R4 `ExcludedCategoryValidator`. Cuatro validadores, como dice el diseño.
- **Importe del reembolso:** suma de `cantidad × precio unitario` de las líneas devueltas, con el precio del pedido (nunca uno que mande el cliente).
- **La hora** se obtiene de un `Clock` inyectado, para que los tests puedan fijarla y probar el día 30 y el 31.

## 4. Caso de uso (`returns-application`)

- `RequestReturnCommand(orderId, lines)` y `RequestReturnCommandHandler`:
  1. carga el pedido (`switchIfEmpty` → `OrderNotFoundException`);
  2. pasa la cadena de validadores (Chain of Responsibility: cada `ReturnRequestValidator` devuelve `Mono<Void>` y se encadenan con `then`);
  3. crea la `ReturnRequest` con su importe y la guarda;
  4. publica `ReturnRequested` con `ApplicationEventPublisher` (Observer);
  5. devuelve un `ReturnView` con lo guardado.
- **En esta etapa nadie escucha el evento.** Se comprueba en los tests unitarios que se publica. El reenvío a Kafka llega en la etapa 3, como dice el diseño.

## 5. Persistencia (`returns-infrastructure`)

- `OrderDocument` (colección `orders`) y `ReturnDocument` (colección `returns`), con `@Id` y `@Version`.
- Mappers de **MapStruct** entre documento y dominio.
- `OrderRepositoryAdapter` y `ReturnRepositoryAdapter`, que implementan los ports con `ReactiveMongoRepository`.
- Índice en `returns.orderId`, porque R6 busca las devoluciones de un pedido.

## 6. API REST (`returns-api-rest`)

**Contract-first:** primero `returns-api.yaml` (OpenAPI 3) y, en la compilación, openapi-generator genera la interfaz reactiva y los DTOs. El controlador implementa esa interfaz.

### `POST /returns`

Petición:

```json
{
  "orderId": "order-1001",
  "lines": [
    { "productId": "sku-shoes-42", "quantity": 1, "reason": "DAMAGED" }
  ]
}
```

| Respuesta | Cuándo | Cuerpo |
|---|---|---|
| **201 Created** | Solicitud aceptada. Cabecera `Location: /returns/{id}` | `ReturnResponse`: `id`, `orderId`, `status` (`REQUESTED`), `lines`, `refundAmount` (`{ "amount": "59.90", "currency": "EUR" }`), `requestedAt` |
| **400 Bad Request** | JSON mal formado; falta `orderId`; `lines` vacía o con más de 50; `quantity` < 1 o > 99; `reason` desconocido; el mismo `productId` dos veces en la solicitud | Problem Details |
| **404 Not Found** | R1 | Problem Details |
| **422 Unprocessable Content** | R2–R6 | Problem Details con la propiedad `rule` (el código de la tabla) |

**Errores con Problem Details (RFC 9457),** con un `@RestControllerAdvice`. Ejemplo:

```json
{
  "type": "about:blank",
  "title": "Regla de devolución incumplida",
  "status": 422,
  "detail": "El pedido order-1001 se entregó hace 31 días y el plazo es de 30",
  "rule": "RETURN_WINDOW_EXPIRED"
}
```

Spring 7 omite `"type"` cuando vale `about:blank`; según la RFC 9457 (§3.1.1) significa lo mismo, así que se acepta así (decisión de Pau tras la revisión, 2026-12-26).

`GET /returns/{id}` todavía **no existe** (llega en la etapa 2 con las queries), aunque `Location` ya apunte a esa ruta.

## 7. Arranque y datos de ejemplo (`returns-boot`)

- Configuración de MongoDB con variable de entorno y valor por defecto para local: `${MONGODB_URI:mongodb://localhost:27017/returns}`. Sin credenciales en el `.yml`.
- `returns.excluded-categories` en `application.yml`.
- Un bean `Clock` (`Clock.systemUTC()`).
- **Solo en el perfil `local`**, un cargador de datos de ejemplo que guarda (con *upsert*, así se puede arrancar dos veces) estos pedidos, con fechas relativas a hoy:

| Pedido | Para probar |
|---|---|
| `order-1001`: entregado hace 5 días, zapatillas (×1) y camisetas (×3), pagado con `CARD` | El caso feliz y `QUANTITY_EXCEEDED` (pedir 4 camisetas) |
| `order-1002`: entregado hace 45 días | `RETURN_WINDOW_EXPIRED` |
| `order-1003`: `CREATED`, sin entregar | `ORDER_NOT_DELIVERED` |
| `order-1004`: entregado hace 2 días, con un cepillo de dientes (`HYGIENE`) | `EXCLUDED_CATEGORY` |

## 8. Tests (del `tester`)

- **Unitarios:** el dominio sin mocks (`Money`, constructores que rechazan datos inválidos, el cálculo del importe); cada validador con su caso correcto y su caso de error; el handler con BDDMockito y `StepVerifier` (guarda, publica el evento y no guarda nada si falla una regla); el controlador con `WebTestClient` en modo `bindToController`, sin Spring completo, para los 400 y el mapeo de errores.
- **IT en `returns-boot`** con Testcontainers (MongoDB real) y `WebTestClient`:
  - 201 y la devolución está en MongoDB en `REQUESTED` con el importe correcto;
  - 404 con un pedido que no existe;
  - 422 de cada regla R2–R6;
  - R6 con una devolución anterior `REQUESTED` (cuenta) y otra `REJECTED` (no cuenta);
  - el día 30 vale y el 31 no (con un `Clock` fijo en el contexto del test);
  - 400 con una línea con `quantity: 0`.
  - Cada test usa ids de pedido únicos.
- Kafka no interviene en esta etapa: el IT no necesita su contenedor.

## 9. Casos borde

- Día 30 exacto: se acepta. Día 30 y un segundo: se rechaza.
- Un pedido con dos devoluciones anteriores del mismo producto: se suman las dos.
- Una devolución anterior `REJECTED` no gasta cantidad.
- Producto repetido dentro de la misma solicitud: 400 (para no tener que sumar líneas). Además, el propio `RequestReturnCommand` lo rechaza en su constructor, para que la capa de aplicación se defienda aunque el command no venga de la API.
- Cantidades enormes (`quantity: 2147483647`): la API da 400 por el máximo de 99, y R6 compara sin sumar (`pedida > comprada − ya pedida`) para que un `int` no pueda desbordarse aunque el command no venga de la API.
- Importe con decimales (3 × 9,99 = 29,97): `BigDecimal`, sin errores de redondeo.
- Pedido `DELIVERED` sin `deliveredAt`: imposible, lo impide el constructor de `Order`.

## 10. Lo que queda fuera

- Aprobar, rechazar y reembolsar, y `GET /returns/{id}` y `GET /orders/{id}/returns` (etapas 2 y 3).
- Enviar `ReturnRequested` a Kafka (etapa 3).
- Recibir pedidos por Kafka (etapa 4): hasta entonces solo existen los de ejemplo y los que guardan los tests.
- **Dos solicitudes a la vez** para el mismo pedido pueden pasar las dos R6. Es el límite conocido del diseño (§5.2): no se resuelve, se explica en la nota de aprendizaje.
- Comprobar que quien pide la devolución es el dueño del pedido (no hay autenticación).
- Varias monedas.

## 11. Cuándo está terminada

- `.\mvnw.cmd -q verify` en verde con Docker Desktop arrancado.
- El `reviewer` da `APROBADO`.
- Prueba a mano con el perfil `local`: un `POST /returns` de `order-1001` devuelve 201.
- Tracker actualizado y nota `docs/aprendizaje/01-solicitar-devolucion.md` con preguntas de repaso.
