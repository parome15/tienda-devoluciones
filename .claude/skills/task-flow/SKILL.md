---
name: task-flow
description: Flujo para hacer cualquier tarea de código en este proyecto con los agentes implementer, tester y reviewer. Úsalo al empezar una tarea, un arreglo o una etapa.
---

# Flujo de una tarea

Tú eres el **orquestador**: no implementas ni testeas tú mismo; repartes el trabajo, compruebas la evidencia y mantienes a Pau informado y al mando.

## 1. Aclarar y dimensionar
- Repite la tarea con tus palabras y resuelve las dudas con Pau antes de empezar.
- Elige el tier:
  - **XS/S:** un arreglo o un cambio pequeño en uno o dos ficheros, sin decisiones de diseño.
  - **M/L:** una funcionalidad, un caso de uso o una etapa; cualquier cosa que toque varios módulos o cambie el contrato de la API o de los eventos.
- Dile a Pau qué tier has elegido y por qué. Puede cambiarlo.

## 2. Spec (solo M/L)
Escribe `docs/specs/<fecha>-<tema>.md` con:
- el objetivo;
- las reglas de negocio numeradas;
- los endpoints o eventos, con sus respuestas y errores;
- los casos borde;
- lo que queda fuera.

**No sigas hasta que Pau la apruebe.**

## 3. Implementar → testear → revisar
1. **`implementer`:** pásale la spec (o el encargo XS/S) y los módulos implicados.
2. **`tester`:** pásale la spec y la lista de ficheros que devolvió el implementer.
3. **`reviewer`:** pásale la spec y la lista completa de ficheros cambiados (de producción y de tests).

Comprueba cada respuesta: ¿trae evidencia real (comandos y salida)? Si no, pídela.

## 4. Si el veredicto es `CAMBIOS NECESARIOS`
- Los hallazgos de código van al `implementer` y los de tests al `tester`. Después, vuelta a empezar desde el agente que corresponda hasta el `reviewer`.
- **Máximo 3 vueltas.** Si a la tercera sigue sin aprobarse, para y presenta a Pau los hallazgos pendientes para que decida.
- Los hallazgos `BAJA` no bloquean: apúntalos en el tracker.

## 5. Verificación final
Con Docker Desktop arrancado: `.\mvnw.cmd -q verify`. Lee la salida. Si falla, la tarea no está terminada.

## 6. Tracker
Añade en `docs/harness/tracker.md` los hechos de la tarea: `confirmed` con el comando y el resultado, y lo `suspected` o `unproven` que quede abierto.

## 7. Cerrar con Pau
- Resumen en español: qué se ha hecho, cómo se ha comprobado y qué conceptos de entrevista aparecen.
- En las etapas, la nota de `docs/aprendizaje/` con sus preguntas de repaso.
- **Pide permiso para el commit.** Sin su sí, no hay commit ni push.
