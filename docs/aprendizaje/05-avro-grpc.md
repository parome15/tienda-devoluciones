# Etapa 5 · Avro con *schema registry* y un endpoint gRPC

## Qué hemos construido

Es la última etapa del proyecto y la opcional del diseño. Tiene dos partes que no dependen la una de la otra.

1. **Los eventos de `returns.events` van en Avro.** Antes iban en JSON. Ahora el formato está escrito en un esquema, `return-event.avsc`, y la clase Java `ReturnEventRecord` se genera a partir de él al compilar.
2. **Un *schema registry* de Confluent** guarda ese esquema. El serializador `KafkaAvroSerializer` lo registra al primer envío y escribe en cada mensaje el id del esquema. El registro **rechaza los cambios incompatibles** con la regla `BACKWARD`.
3. **Un endpoint gRPC de solo lectura** en el puerto 9090, en el módulo nuevo `returns-api-grpc`. Tiene dos consultas, `GetReturn` y `ListOrderReturns`, y usa **los mismos `QueryHandler`** que la API REST: la capa de aplicación no ha cambiado ni una línea.
4. Lo que **no** cambia:
   - la clave de los mensajes (el id de la devolución), y por tanto el orden;
   - el límite del Transactional Outbox (si el envío falla, el evento se pierde);
   - `orders.delivered` y su DLQ siguen en JSON, porque son el contrato del servicio de pedidos.

Tus decisiones: **D1 = A** (todo `returns.events` en Avro), **D2 = A** (Confluent) y **D3 = A** (las dos consultas).

Pasó por los tres agentes en **una sola vuelta de revisión**, pero con dos fallos encontrados por el camino:
- El `tester` vio que **ningún evento llegaba a Kafka**: Avro rechazaba nuestra clase por seguridad (lo explico abajo).
- En la prueba a mano, el registro salía `unhealthy` porque su *healthcheck* usaba `curl`, y la imagen no lo trae.

El `reviewer` dio `APROBADO` con 6 hallazgos BAJA, y otro `APROBADO` al arreglo del *healthcheck*.

## Conceptos

### Avro frente a JSON
- **Qué es:** Avro es un formato **binario con esquema**. El mensaje no lleva los nombres de los campos, solo los valores en el orden del esquema. Por eso ocupa menos y se lee más rápido que JSON.
- **El precio:** sin el esquema no se puede leer el mensaje. Por eso hace falta un sitio común donde guardarlo: el *schema registry*.
- **Formato de Confluent:** cada mensaje empieza por un **byte mágico** (`0`) y **4 bytes con el id del esquema** en el registro. Detrás van los datos. El consumidor lee el id, pide el esquema al registro (una vez, luego lo guarda en caché) y decodifica. Un IT comprueba esos bytes.
- **Campos opcionales:** en Avro un campo opcional es una **unión** `["null", "string"]` con `default: null`. Por eso, al leer con la consola, ves `"refundAmount":{"string":"80.00"}`: es la forma JSON de decir "de la unión, el tipo `string`".
- **Por qué el importe y la fecha siguen como texto:** el tipo `decimal` de Avro necesita una precisión y una escala fijas, y nuestro `Money` no las tiene. Además, la fecha lleva nanosegundos. Es una mejora posible, apuntada en la spec.
- **Frase para la entrevista:** *"Avro es binario y no lleva los nombres de los campos; por eso cada mensaje lleva el id de su esquema, y el consumidor lo pide al schema registry."*

### Compatibilidad de esquemas: `BACKWARD` y `FORWARD`
- **`BACKWARD`** (la de por defecto en Confluent): un consumidor con el esquema **nuevo** puede leer los mensajes escritos con el **anterior**. Se actualizan primero los consumidores y después los productores.
- **`FORWARD`:** un consumidor con el esquema **anterior** puede leer los mensajes escritos con el **nuevo**. Se actualizan primero los productores.
- **Lo que comprobamos contra el registro real:**

| Cambio | `BACKWARD` | Por qué |
|---|---|---|
| Añadir un campo opcional con valor por defecto | compatible | Al leer un mensaje antiguo, el lector nuevo usa el valor por defecto |
| Añadir un campo obligatorio sin valor por defecto | **no** compatible | El lector nuevo no tiene de dónde sacar ese valor en los mensajes antiguos |
| Cambiar `orderId` de `string` a `int` | **no** compatible | Los tipos no se pueden convertir |
| Quitar un valor del `enum` | **no** compatible | Un mensaje antiguo con ese valor no se podría leer |
| Quitar `returnId` | compatible | El lector nuevo simplemente ignora el campo que ya no existe. Con `FORWARD` **no** sería compatible |

- **El error que tuve en la spec:** escribí que quitar `returnId` no era compatible con `BACKWARD`. El `tester` lo probó contra el registro real y demostró lo contrario. Es justo para lo que sirven los tests: comprobar lo que de verdad pasa, no lo que uno cree.
- **Frase para la entrevista:** *"Con `BACKWARD`, los campos nuevos tienen que ser opcionales y tener un valor por defecto; quitar un campo sí se puede, porque el lector nuevo lo ignora."*

### `auto.register.schemas`
- Hoy la aplicación **registra el esquema sola** al primer envío. Es cómodo para aprender.
- En producción se suele poner a `false` y registrar el esquema **desde CI**, después de revisarlo. Así nadie cambia el contrato de un topic por desplegar una versión.

### Deserialización segura: el fallo que encontró el `tester`
- **Qué pasaba:** el serializador de Confluent busca nuestra clase `ReturnEventRecord` **por su nombre**, a partir del nombre que pone el esquema. Avro 1.12 solo deja cargar por nombre clases de paquetes **de confianza**, y lanzaba `SecurityException`. El listener lo apuntaba en el log y el evento se perdía. Ningún evento llegaba a Kafka.
- **Por qué existe esa protección:** si una librería crea cualquier clase que diga un mensaje, un atacante puede mandar un mensaje que cree una clase peligrosa. Es una vía de ataque clásica (*insecure deserialization*, en el OWASP Top 10).
- **Cómo se arregló:** `ReturnEventAvroMapper` añade al validador de Avro una regla que confía **solo en el paquete exacto** de nuestras clases generadas. No desactiva la comprobación, no confía en subpaquetes y conserva la configuración que hubiera.
- **Por qué ningún test anterior lo vio:** los unitarios usaban un escritor de Avro que recibe la clase directamente y no la busca por nombre. El `tester` escribió un test con el **serializador real** de Confluent y un registro simulado, y ahí sí falló.
- **Frase para la entrevista:** *"Las librerías de serialización solo dejan crear clases de una lista de confianza; la solución es añadir tu paquete a esa lista, nunca desactivar la comprobación."*

### Registro caído
- **Antes del primer envío:** el serializador no tiene el id del esquema y no puede escribir el mensaje. Igual que con Kafka caído, se registra con `log.error` y el evento se pierde. Con los tiempos máximos que puso el `implementer` (1 s para conectar, 2 s de lectura y 0 reintentos), la petición responde en unos 2 s. Sin ellos tardaba **61 s**, porque por defecto el cliente espera 60 s.
- **Después del primer envío:** el id del esquema está en caché, así que **se sigue publicando aunque el registro esté caído**. Lo comprobé a mano: con el registro parado, un `POST` respondió en 15 ms y su evento llegó a Kafka.

### gRPC
- **Qué es:** un sistema de llamadas remotas de Google. El contrato se escribe en un fichero `.proto` (*Protocol Buffers*), y el código del servidor y del cliente se **genera** a partir de él. Va sobre **HTTP/2** y los mensajes son binarios.
- **Comparado con REST:**

| | REST | gRPC |
|---|---|---|
| Contrato | OpenAPI (lo teníamos *contract-first*) | `.proto` (también *contract-first*) |
| Formato | JSON, texto | Protobuf, binario |
| Transporte | HTTP/1.1 o HTTP/2 | HTTP/2 siempre |
| Errores | Códigos HTTP (404, 400, 500) | Códigos propios (`NOT_FOUND`, `INVALID_ARGUMENT`, `INTERNAL`) |
| Para quién | Navegadores y clientes externos | Sobre todo entre servicios |

- **Nuestros errores:** el id que no es un UUID da `INVALID_ARGUMENT`, la devolución que no existe da `NOT_FOUND` con un texto fijo sin el id, y cualquier otro error da `INTERNAL` con un texto genérico, sin detalles internos, y un `log.error` con la traza para nosotros.
- **Una diferencia con REST que encontramos:** con el id de pedido en blanco, REST devuelve 200 con la lista vacía y gRPC devuelve `INVALID_ARGUMENT`, porque `OrderId` no acepta un id en blanco. Está apuntada en el tracker.
- **Enums con `_UNSPECIFIED = 0`:** en protobuf, un campo que no se envía vale 0. Por eso el primer valor de cada enum es "sin especificar", para no confundir "no viene" con un valor real.
- **Frase para la entrevista:** *"gRPC es contract-first con Protocol Buffers sobre HTTP/2; lo uso entre servicios por rendimiento y tipado, y REST para clientes externos."*

### Arquitectura hexagonal: un adaptador de entrada más
- `returns-api-grpc` depende **solo** de `returns-application`, igual que `returns-api-rest`. Los `QueryHandler`, el dominio y los puertos no han cambiado.
- Es la demostración práctica de la arquitectura: un canal de entrada nuevo es un **adaptador** nuevo, y el núcleo no se entera.
- **Frase para la entrevista:** *"En arquitectura hexagonal, añadir gRPC es añadir un adaptador de entrada; el dominio y los casos de uso no cambian."*

### El puente entre Reactor y gRPC, sin `.block()`
- Los handlers devuelven un `Mono`, y gRPC responde por un `StreamObserver` con tres métodos: `onNext` (la respuesta), `onCompleted` (fin) y `onError` (fallo).
- El servicio **se suscribe** al `Mono`: si va bien, llama a `onNext` y después a `onCompleted`; si falla, solo a `onError` con el código de estado. Es el único `subscribe` a mano del adaptador, y está documentado.
- **Un `Mono` vacío** se convierte en `INTERNAL`, para que el cliente nunca se quede esperando una respuesta que no llega.
- **Si el cliente cancela**, se cancela también la suscripción, para no seguir consultando MongoDB para nadie. Funciona incluso si cancela antes de que empiece la consulta.
- **Frase para la entrevista:** *"Para conectar Reactor con gRPC me suscribo al `Mono` y respondo por el `StreamObserver`; nunca bloqueo, y si el cliente cancela, cancelo la suscripción."*

### Docker: una dirección de Kafka para cada lado
- Kafka anunciaba `localhost:9092`. Desde tu máquina eso funciona, pero desde **otro contenedor** `localhost` es ese mismo contenedor, y el registro no encontraba a Kafka.
- Por eso Kafka tiene ahora un segundo *listener*, `kafka:19092`, para la red de Docker. En los tests, Testcontainers pone Kafka y el registro en la **misma red**.
- **El fallo del *healthcheck*:** usaba `curl`, y la imagen de Confluent no trae ni `curl`, ni `wget`, ni `nc`. Ahora usa `python3`, que sí viene, y hace una petición HTTP de verdad a `/subjects`.

### El harness en esta etapa
- El `implementer` comprobó las versiones en los repositorios antes de escribir código. Spring gRPC ya venía incluido en Spring Boot 4.2.1, así que no hubo que añadir su BOM.
- El `tester` encontró el fallo de seguridad de Avro y me corrigió la spec en lo de la compatibilidad. Con 9 mutaciones comprobó que los tests fallan cuando deben.
- La prueba a mano encontró el fallo del *healthcheck*, que ningún test automático podía ver, porque los tests usan Testcontainers y no `docker-compose.yml`.

## Cómo se comprobó

| Qué | Cómo | Resultado |
|---|---|---|
| Todo | `.\mvnw.cmd -q verify` (orquestador) | EXIT=0 · 692 unitarios y 185 IT, 0 fallos |
| Mutaciones | `tester`, 9 mutaciones restauradas | Las 9 detectadas; producción idéntica a la copia (`cmp`) |
| Seguridad de Avro | `ReturnEventAvroSerializerTest` con el serializador real | 3 errores antes del arreglo; 3/3 en verde después |
| Formato de Confluent | `AvroReturnEventsIT` | Byte mágico, id del esquema, 3 eventos en orden con su clave |
| Compatibilidad | `AvroReturnEventsIT` contra el registro real | La tabla de arriba |
| Registro colgado | `SchemaRegistryDownIT` | 201 en 2061 ms y `log.error`; sin el tiempo máximo, 60,8 s |
| gRPC | `GrpcQueriesIT` con un canal real | `OK`, `NOT_FOUND`, `INVALID_ARGUMENT`, `INTERNAL`, y REST y gRPC a la vez |
| A mano | Perfil `local` | `order-5001` por Kafka; devolución reembolsada y otra rechazada; 5 eventos leídos con `kafka-avro-console-consumer`; subject `returns.events-value` en `BACKWARD`; gRPC con un cliente Java de prueba; con el registro parado se sigue publicando gracias a la caché |
| Harness | `reviewer` | `APROBADO`, 6 BAJA; y `APROBADO` al arreglo del *healthcheck* |

Detalle de cada hecho: [`docs/harness/tracker.md`](../harness/tracker.md).

## Preguntas de repaso

Contesta con tus palabras, como si estuvieras en la entrevista. Después las corregimos juntos.

1. ¿Qué ventajas tiene Avro frente a JSON en Kafka, y qué precio se paga? ¿Para qué sirve el *schema registry* y qué lleva cada mensaje al principio?
2. Explica la diferencia entre compatibilidad `BACKWARD` y `FORWARD`. Con `BACKWARD`, ¿por qué añadir un campo obligatorio sin valor por defecto se rechaza y quitar `returnId` no?
3. ¿Por qué Avro rechazaba nuestra clase con una `SecurityException`? ¿Qué ataque evita esa comprobación, y por qué la solución correcta no es desactivarla?
4. Compara gRPC con REST: contrato, formato, transporte y errores. ¿Cuándo elegirías cada uno?
5. ¿Cómo responde nuestro servicio gRPC a partir de un `Mono` sin usar `.block()`? ¿Qué pasa si el `Mono` llega vacío o si el cliente cancela?
