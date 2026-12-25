---
paths:
  - "returns-*/src/main/**"
---

# Reglas del código de producción

## Spring
- Inyección **por constructor**: campos `private final` y `@RequiredArgsConstructor` de Lombok. Nunca `@Autowired` en campos.
- Los beans (`@Service`, `@Component`...) son singletons compartidos por todas las peticiones: deben ser **stateless**, sin estado mutable en sus campos.
- Depende de interfaces (ports), no de implementaciones concretas.

## Reactor
- **Nunca `.block()`**, `Thread.sleep` ni llamadas bloqueantes en el flujo. Si no queda otra, `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`.
- `map` para transformaciones síncronas (devuelve un valor); `flatMap` cuando la función devuelve `Mono`/`Flux`. Si el orden importa en un `Flux`, `concatMap`.
- Devuelve siempre la cadena completa: un `Mono` que nadie devuelve ni encadena **no se ejecuta**.
- Vacíos con `switchIfEmpty(Mono.error(...))`; errores con `onErrorMap`/`onErrorResume`. Nada de `subscribe()` sueltos.
- `Mono.just(x)` evalúa `x` al momento; si cuesta o tiene efectos, `Mono.defer` o `Mono.fromCallable`.

## Nombres
`*Command`, `*CommandHandler`, `*Query`, `*QueryHandler`, `*View`, `*Port`, `*Adapter`, `*Validator`, `*Strategy`, `*Step`, `*Document` (MongoDB), `*Mapper` (MapStruct).

## Errores y logs
- Nada de `catch` vacíos ni excepciones tragadas. Traduce a excepciones de dominio y conserva la causa.
- Logs con SLF4J y parámetros (`log.info("Devolución {} aprobada", id)`), nunca concatenando. Sin datos personales.

## Seguridad
- Ningún secreto en el código ni en los `.yml`: variables de entorno con `${VARIABLE}`.
