# Etapa 3 · Reembolso

## Qué hemos construido

Una devolución **aprobada** ya se puede **reembolsar**, por el mismo camino por el que pagó el cliente, sin pagar nunca dos veces. Y los eventos de dominio salen por fin de la aplicación: van a Kafka.

1. `POST /returns/{id}/refund` pasa una devolución de `APPROVED` a `REFUNDED` y guarda un **justificante** (`RefundReceipt`: método, referencia y fecha). Responde 200, 404, 409 (`INVALID_TRANSITION` o `VERSION_CONFLICT`) o **503** si el proveedor de pagos no está disponible.
2. El reembolso es un **pipeline** de cuatro pasos: comprobar que está aprobada → pagar con la **estrategia** del método de pago → marcar `REFUNDED` → publicar `ReturnRefunded`.
3. La tarjeta se reembolsa a través de un **proveedor de pagos** (un simulador, en el perfil `local`) con **idempotencia**, **timeout**, **reintentos** y **circuit breaker**. La tarjeta regalo y el monedero solo se registran.
4. Los cuatro eventos (`ReturnRequested`, `ReturnApproved`, `ReturnRejected` y `ReturnRefunded`) se envían al topic `returns.events` en JSON, con el id de la devolución como clave.

Pasó por los tres agentes: el `tester` encontró un fallo de producción (con Kafka caído, la petición tardaba **60 s**), el `implementer` lo corrigió y el `reviewer` dio `APROBADO` a la primera, con 10 hallazgos BAJA que quedan en el tracker.

## Conceptos

### Pipeline: una lista de pasos con orden fijo
- **Qué es:** `RefundReturnCommandHandler` carga la devolución y su pedido, y pasa un `RefundContext` (un `record` inmutable) por una lista de `RefundStep`. Cada paso recibe el contexto y devuelve uno nuevo en un `Mono`; si un paso falla, los siguientes **no se ejecutan**.
- **El orden importa, y por eso se escribe a mano:** la lista la monta el handler en su constructor, en vez de deducirla de anotaciones como `@Order`. Se lee en una línea y no cambia sin querer.
- **El paso más importante es el primero:** `CheckApprovedStep` comprueba que la devolución está en `APPROVED` **antes** de tocar el dinero. Si está en `REQUESTED`, `REJECTED` o `REFUNDED`, el proveedor de pagos ni se entera. El `tester` lo vio fallar quitando esa comprobación: `Wanted but not invoked: paymentProvider.refund(...)`.
- **Frase para la entrevista:** *"Cada paso hace una sola cosa y se puede probar por separado. El orden lo fijo en un sitio, y la validación va antes del efecto que no se puede deshacer, que es pagar."*

### Strategy + Factory: un camino por método de pago
- **Strategy:** la interfaz `RefundStrategy` tiene una implementación por método: `CardRefundStrategy` (llama al proveedor), `GiftCardRefundStrategy` y `WalletRefundStrategy` (solo registran y crean el justificante `GIFT_CARD-<id>` o `WALLET-<id>`). El pipeline no tiene ningún `if (método == CARD)`.
- **Factory:** `RefundStrategyFactory` recibe **todas** las estrategias que Spring encuentra y las guarda en un `EnumMap` por `PaymentMethod`. Si falta una o hay dos para el mismo método, **la aplicación no arranca**.
- **Por qué fallar al arrancar:** si mañana alguien añade `PaymentMethod.PAYPAL` y olvida su estrategia, se entera en el despliegue, no con el primer cliente que pagó con PayPal.
- **Frase para la entrevista:** *"Para añadir un método de pago escribo una clase nueva y no toco las demás: es el principio abierto/cerrado. La fábrica comprueba al arrancar que no falta ninguno."*

### Idempotencia: pagar una sola vez
- **Qué es:** una operación es idempotente si hacerla dos veces deja el mismo resultado que hacerla una. Pagar **no** lo es por naturaleza: dos llamadas, dos pagos.
- **Cómo se consigue:** cada llamada al proveedor lleva la cabecera `Idempotency-Key` con el **id de la devolución**. El proveedor recuerda las claves: si le llega una repetida, devuelve el resultado de la primera vez y no vuelve a pagar. Es lo que hacen los proveedores reales (Stripe, Adyen).
- **Tres casos en los que salva el dinero:**
  1. **Un reintento tras un timeout:** el primer intento quizá sí pagó, pero no nos llegó la respuesta. El reintento lleva la misma clave.
  2. **Se paga, pero falla al guardar:** la devolución sigue `APPROVED`. Al volver a pedir el reembolso, el proveedor reconoce la clave y la devolución se marca `REFUNDED` con **la misma referencia**. `RefundWithSimulatorIT` lo prueba.
  3. **Dos reembolsos a la vez:** los dos pasan la comprobación, los dos llaman con la misma clave y el simulador paga una vez (`ConcurrentHashMap.computeIfAbsent`). Al guardar, uno gana (200) y el otro recibe 409 `VERSION_CONFLICT` gracias a `@Version`.
- **Frase para la entrevista:** *"La idempotencia protege el dinero y `@Version` protege el estado. Con las dos, un reembolso repetido o concurrente se paga una vez y queda registrado una vez."*

### Resiliencia: timeout, reintentos y circuit breaker
- **Timeout por intento** (2 s): no esperar para siempre a un servicio lento.
- **Reintentos** (3 intentos en total, con 200 ms entre uno y otro): un fallo pasajero (un 5xx, un timeout, una conexión rechazada) se arregla repitiendo. Un **4xx no se reintenta**: si la petición está mal, repetirla no la arregla.
- **Circuit breaker:** cuenta los fallos de las últimas 10 llamadas. Si fallan el 50 % (con un mínimo de 5), se **abre**: durante 10 s falla al momento, **sin llamar al proveedor**. Después pasa a medio abrir (`HALF_OPEN`) y deja pasar alguna llamada de prueba; si salen bien, se cierra.
- **Para qué sirve el circuito:** si el proveedor está caído, no tiene sentido que cada petición espere 3 intentos de 2 s. Fallar rápido protege nuestros hilos y deja respirar al proveedor.
- **El orden de las capas** (Resilience4j con sus operadores de Reactor): el **reintento por fuera**, el **circuito en medio** y el **timeout por dentro**. Así cada intento cuenta para el circuito, y cuando el circuito está abierto no se reintenta (`CallNotPermittedException`).
- **Todo fallo final es un 503** con un mensaje fijo; la causa va al log, no al cliente.
- **A mano se vio entero:** con el simulador en modo `ERROR`, el primer reembolso tardó 437 ms (3 intentos) y en el log apareció `CLOSED -> OPEN`; el tercero falló en **16 ms** sin llegar al simulador. Con el modo `NONE` y 10 s de espera: `OPEN -> HALF_OPEN` y 200.
- **Frase para la entrevista:** *"El timeout evita esperar para siempre, el reintento arregla los fallos pasajeros y el circuit breaker deja de llamar a un servicio que está caído para fallar rápido y no tumbarnos a nosotros también."*

### Decorator: logs y métricas sin tocar el cliente
- **Qué es:** el cliente de pagos tiene tres capas que implementan el mismo port, `PaymentProviderPort`. Cada una envuelve a la siguiente: `PaymentProviderMetricsDecorator` → `PaymentProviderResilienceDecorator` → `PaymentProviderWebClientAdapter`.
- **El de fuera mide la llamada entera**, reintentos incluidos: un timer de Micrometer `payments.refund` con la etiqueta `outcome` (`success` o `failure`), que se ve en `/actuator/metrics/payments.refund`, y un log con el resultado y lo que ha tardado.
- **Solo la capa de fuera es un bean de Spring.** Si las tres lo fueran, alguien podría inyectar sin querer el adaptador de dentro y saltarse la resiliencia.
- **Un fallo que quedó en el tracker (B1):** si el proveedor responde 200 con una referencia vacía, el decorador cuenta `success` aunque el cliente reciba 503, porque la referencia se valida después, en la estrategia.
- **Frase para la entrevista:** *"Con un Decorator añado comportamiento, como métricas o logs, envolviendo el objeto con la misma interfaz, sin modificar la clase original."*

### Observer hacia Kafka
- **Qué es:** el handler publica el evento de dominio con `ApplicationEventPublisher` y no sabe quién lo escucha. En infraestructura, `ReturnEventKafkaListener` lo recibe y lo envía a `returns.events` con Spring Cloud Stream (`StreamBridge`). El dominio y los casos de uso no conocen Kafka.
- **El mensaje** se construye con un `switch` con patrones sobre la `sealed interface ReturnEvent`, sin `default`: si mañana se añade un evento, no compila hasta que se le dé su mensaje.
- **La clave del mensaje es el id de la devolución.** Kafka manda los mensajes con la misma clave a la misma partición, y dentro de una partición el orden se respeta: quien lea el topic verá siempre `Requested → Approved → Refunded` en ese orden. A mano se vieron los tres, en orden y con la misma clave.
- **Sin bloquear el hilo de Netty:** enviar a Kafka puede bloquear (si el broker no responde). Por eso los cuatro casos de uso publican con `ReturnEventPublisher`, que lo hace dentro de `Mono.fromRunnable(...).subscribeOn(Schedulers.boundedElastic())`.
- **Frase para la entrevista:** *"El dominio emite eventos y un listener de infraestructura los lleva a Kafka: es el patrón Observer. Uso el id de la devolución como clave para que sus eventos se lean en orden."*

### Kafka caído: el fallo de los 60 segundos
- **Qué pasó:** `KafkaDownIT` apunta Kafka a un puerto donde no escucha nadie. La petición respondía bien (201) y dejaba el `log.error`... **60 s después**.
- **Por qué:** el primer envío no lo hace solo el productor. Antes, Spring Cloud Stream comprueba o crea el topic con un **cliente de administración** (`AdminClient`), que tiene su propio timeout (`default.api.timeout.ms`, 60 s por defecto). Habíamos acotado los timeouts del productor, pero no los de ese cliente.
- **El arreglo** (solo configuración): `default.api.timeout.ms` a 3 s en el binder, y el reintento de crear el binding cada 5 s en vez de 30. La petición pasó a tardar unos **3 s**, y cuando Kafka vuelve los eventos siguientes llegan.
- **Lección:** un timeout tiene que acotar **todas** las llamadas a un sistema externo, no solo la principal. Y sin un test que apagara Kafka, no lo habríamos visto.

### El Transactional Outbox: el límite que no hemos resuelto
- **El problema (dual write):** cada caso de uso hace **dos escrituras en sistemas distintos**: guarda en MongoDB y después envía a Kafka. No hay una transacción que abarque las dos.
  - Si Kafka está caído justo después de guardar, el cambio está en MongoDB pero **el evento se pierde**. Hoy queda un `log.error` y el cliente recibe su 200; quien escuche `returns.events` nunca se entera de ese reembolso.
  - Al revés (publicar antes de guardar) sería peor: un evento de algo que quizá no llegó a pasar.
- **Por qué no devolvemos un 500:** el reembolso ya está hecho y guardado. Si el cliente reintentara, recibiría un 409 que no entendería.
- **La solución profesional, el Outbox:**
  1. En **la misma transacción** de la base de datos se guarda el cambio **y** una fila en una colección `outbox` con el evento ("pendiente").
  2. Un proceso aparte (un *relay*) lee los pendientes, los envía a Kafka y los marca como enviados. Si Kafka está caído, reintenta más tarde: el evento no se pierde porque está guardado.
  3. Si el relay se cae después de enviar pero antes de marcar, enviará el mismo evento otra vez: es entrega **al menos una vez**, así que los consumidores tienen que ser **idempotentes** (lo veremos en la etapa 4).
- **Alternativas que se suelen nombrar:** leer los cambios de la base de datos directamente (*change data capture*, por ejemplo con Debezium o los *change streams* de MongoDB). En MongoDB, guardar el cambio y la fila del outbox a la vez necesita una transacción de varios documentos, o meter el evento pendiente dentro del propio documento de la devolución.
- **Frase para la entrevista:** *"Guardar en la base de datos y publicar en Kafka son dos escrituras sin transacción común: si la segunda falla, el evento se pierde. El Transactional Outbox guarda el evento en la misma transacción que el cambio y un proceso aparte lo publica, con entrega al menos una vez y consumidores idempotentes."*

### El harness en esta etapa
- **La aprobación tiene que venir de ti:** la otra sesión me reenvió tu "adelante", pero el modo automático no me dejó marcar la spec como aprobada con un mensaje reenviado. Hizo falta tu "Apruebo la spec" aquí. Los gates son de la persona, no de otra sesión.
- **El `tester` encuentra fallos de producción y no los arregla:** describió el de los 60 s con la entrada, lo esperado y lo obtenido (`Expecting actual: 1M0.2287182S`), y se lo devolví al `implementer`.
- **Las dudas del `implementer` se comprueban:** dijo, leyendo el bytecode, que el binder no tomaría el broker de `@ServiceConnection`; el `tester` lo confirmó con un IT temporal (el productor iba a `localhost:9092`).
- **El orquestador comprueba, no se fía:** repitió los `verify`, sumó los informes, comprobó con `find` que cada agente se quedó en su carpeta y leyó el código de dos hallazgos del `reviewer` antes de apuntarlos.

## Cómo se comprobó

| Qué | Cómo | Resultado |
|---|---|---|
| Todo | `.\mvnw.cmd -q clean verify` | `EXIT=0`: 450 unitarios y 125 IT, 0 fallos |
| No se paga dos veces | Simulador con 50 llamadas a la vez; IT de dos reembolsos a la vez ×5 | Un solo `refundId`; un 200 y un 409; el simulador paga una vez |
| No reintentar un 4xx y circuito abierto | `PaymentProviderResilienceTest` con un servidor HTTP falso | 1 llamada con un 400; la 6.ª llamada no llega al servidor |
| Eventos en Kafka | `ReturnEventsKafkaIT` y `RefundReturnIT` con Kafka real | JSON de §5.2 y clave = id de la devolución |
| Kafka caído | `KafkaDownIT`, antes y después del arreglo | 60 s → unos 3 s, con `log.error` |
| A mano | Perfil `local` | `refund` 200 con justificante; otra vez 409; 3 eventos en `returns.events`; modo `ERROR` → 503 y `CLOSED -> OPEN`; modo `NONE` → `HALF_OPEN` y 200; `payments.refund` en `/actuator/metrics` |
| Harness | `reviewer`, 1 vuelta | `APROBADO`, 0 ALTA, 0 MEDIA, 10 BAJA |

Detalle de cada hecho: [`docs/harness/tracker.md`](../harness/tracker.md).

## Preguntas de repaso

Contesta con tus palabras, como si estuvieras en la entrevista. Después las corregimos juntos.

1. ¿Qué es una clave de idempotencia? Cuenta dos situaciones de este proyecto en las que, sin ella, se pagaría dos veces, y explica qué hace el proveedor cuando recibe una clave repetida.
2. Explica qué hacen el timeout, el reintento y el circuit breaker en el cliente de pagos. ¿Por qué no se reintenta un 4xx? ¿Qué pasa con una petición cuando el circuito está abierto?
3. ¿Qué patrones hay en el reembolso (Pipeline, Strategy, Factory, Decorator)? Para cada uno, di qué clase lo usa y qué problema resuelve. ¿Por qué la fábrica falla al arrancar si falta una estrategia?
4. ¿Qué es el problema del *dual write*? ¿Qué pasa hoy en nuestro servicio si Kafka está caído justo después de guardar, y cómo lo resolvería el Transactional Outbox?
5. ¿Por qué usamos el id de la devolución como clave del mensaje en Kafka? ¿Y por qué los casos de uso publican los eventos en `Schedulers.boundedElastic()` y no en el hilo de la petición?
