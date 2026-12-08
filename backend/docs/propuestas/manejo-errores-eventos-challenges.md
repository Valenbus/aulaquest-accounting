# Propuesta: manejo de eventos malformados y con errores en challenges

Alcance: `CHALLENGE_COMPLETED` y `CHALLENGE_ABORTED` en `challenges.events`.

> **Estado: propuesta, pendiente de aprobación.** Actualizado el 2026-10-04.

> **Nota (2026-10-09):** el criterio de fondo se aceptó al mergear la #85 (2026-10-05) y se implementó en gran parte: `INVALID_PAYLOAD` para los campos de Motor mal formados, la lectura por árbol que reemplaza al DTO, la identidad con sus límites, y las auditorías de banderas mal tipadas y de un monto positivo en un desaprobado. Qué quedó hecho y qué sigue pendiente está en la sección 5. Este texto conserva lo que se propuso el 2026-10-04; donde difiere del código, valen las notas fechadas y `CLAUDE.md`.

> **Nota (2026-10-14):** un segundo cierre del mismo intento con otro `eventId` ya no depende del hold ni del ledger: lo rechaza el registro de cierres `challenge_settlements` (PR 1 de 3), para todos los tipos (también `LIVES`) y también para una anulación, con `ATTEMPT_ALREADY_SETTLED` si el primer cierre liquidó el intento o con el motivo nuevo `ATTEMPT_ALREADY_ABORTED` si lo anuló. Cambia las filas 10, 13 y 14 de la foto de la sección 1, los motivos y su orden, la red de contención para `LIVES`, la recuperación con vidas y `LIFE_HOLD_INVALID_STATE`: cada lugar lleva su nota. Ver `CLAUDE.md` ("Mensajería") y `docs/accounting-modelo.md` ("Duplicados" en 4.b.b.c.b).

>
> - **Qué es.** Un criterio para tratar los `CHALLENGE_COMPLETED` y `CHALLENGE_ABORTED` mal formados o con errores. No es una decisión tomada.
> - **Es una propuesta para implementar hacia adelante.** Las secciones 1 y 1 bis son una foto de `develop` al 2026-10-04 (commit `0316b5e`, última PR mergeada: #100) y no se mantienen al día con cada merge. Lo que el código haga distinto de lo propuesto se refactoriza después, en las PR de implementación: este documento no se rebasa contra cada cambio de `develop`.
> - **Qué vale mientras no se acepte.** Siguen valiendo `CLAUDE.md`, `docs/accounting-modelo.md` y el AsyncAPI.
> - **Qué pasa si se acepta.** Este documento pasa a ser la referencia de este tema y reemplaza lo que dicen esos tres sobre el manejo de errores de los eventos de `challenges.events`. Los tres se actualizan después, en las PR de implementación. El cambio de la regla de "mal formado" de `CLAUDE.md` aplica solo a `challenges.events`: en `market.events` y `accounting.events` sigue como está.
> - **Qué significa mergear la PR.** Mergear esta PR equivale a aceptar el criterio de fondo, no el texto de cada línea. Los cambios de código y de documentación que salen de la propuesta (sección 5) se hacen en PR aparte.
> - **Quiénes la aceptaron** (según los comentarios de 2026-P4-BE/tpi-accounting#85): Bruno (el criterio de fondo: `INVALID_PAYLOAD` con `invalidFields`, leer solo los campos que usamos, `attemptId` en los eventos de salida y el DLT solo para el sobre y la identidad) y Ceballos (el criterio general y la nota del DLT). Matías y Valentina revisaron el texto y pidieron cambios, que están incorporados en esta versión.
> - **Pendiente de Motor.** Motor pidió sacar el TTL del inicio de desafío (tpi-accounting#101). Resuelto: la #107 se mergeó el 2026-10-06 y la #110 el 2026-10-07, los holds de vida no vencen por tiempo y todo lo que tiene que ver con `LIFE_HOLD_EXPIRED` dejó de valer; Motor ya manda `life_at_stake` (su `tpi-engine-challenge#100`). Motor aceptó `INVALID_PAYLOAD` con `invalidFields = ["resources"]` y consume `LIQUIDATION_REJECTED` y `LIQUIDATION_APPLIED` desde `accounting.events` (tpi-engine-challenge#74 y su PR #129, mergeada el 2026-10-09), guardando el motivo y `invalidFields`; la extensión de `invalidFields` a los demás campos no está acordada.
> - **Notifications.** Su `docs/contratos-kafka.md` ya lista `LIQUIDATION_REJECTED` y `LIQUIDATION_APPLIED` entre los hechos de `accounting.events` y remite a nuestro AsyncAPI para los motivos y `invalidFields` (tpi-notifications#126, cerrada el 2026-10-09).

> **Nota sobre el TTL.** Motor pidió sacar el TTL del inicio de desafío: el request llevaría `lifeAtStake` en lugar de `ttlSeconds` (tpi-accounting#101), porque el tiempo de corrección no se puede estimar. Lo implementó la #107 (mergeada el 2026-10-06) y la #110 (2026-10-07, diseño de tpi-accounting#97) eliminó el TTL: los holds de vida no vencen por tiempo y **todo lo que tiene que ver con `LIFE_HOLD_EXPIRED` dejó de valer**: el evento, el motivo `TTL_EXPIRED`, el job de expiración y `expires_at` ya no existen. Motor ya manda `life_at_stake` (su `tpi-engine-challenge#100`, 2026-10-06). Este documento menciona el TTL solo como historia. Una reserva queda abierta hasta que Motor la cierre o la repare (R3 y R4 de la #107).

---

## 1. Cómo se trata hoy cada caso (foto de `develop` al 2026-10-04; última PR mergeada: #100, commit `0316b5e`)

> **Nota (2026-10-09):** las filas 4, 6, 7 y 8 de esta foto ya no son así. Un `challenge_type` o un `result.status` ausente o inválido, y un `active_item` con un elemento que no es UUID (o `null`), ya no van al DLT ni lanzan `NullPointerException`: se rechazan con `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` y la lista `invalidFields`. Al DLT va solo la identidad rota. El lector es `ChallengeClosurePayloadReader`, y `ChallengeClosedPayload` ya no existe.

> **Nota (2026-10-14):** las filas 10, 13 y 14 tampoco. Antes de mirar el hold, la liquidación y la anulación registran el cierre en `challenge_settlements`: un segundo cierre del intento con otro `eventId` se rechaza con `ATTEMPT_ALREADY_SETTLED` (el primero lo liquidó) o `ATTEMPT_ALREADY_ABORTED` (el primero lo anuló). Así, un `COMPLETED` con el hold cerrado por una anulación (fila 10) es `ATTEMPT_ALREADY_ABORTED` y no `LIFE_HOLD_INVALID_STATE`; un `ABORTED` sin hold `PENDING` (fila 13) solo libera los ítems si es el primer cierre del intento; y una recuperación repetida (fila 14) se rechaza antes de llegar a `applyRecoveryCredit`. Una primera recuperación con `currentLives != 0` ya no es fallo técnico: ver la nota del 2026-10-15 en el apartado de vidas.


Las PR que cambiaron este flujo, de la más reciente a la más antigua:
- **#107 (mergeada el 2026-10-06):** `lifeAtStake` reemplaza a `ttlSeconds` en el inicio de desafío. Un intento sin vida en juego no tiene hold y se liquida sin descontar vida; `LIFE_HOLD_NOT_FOUND` deja de salir de la liquidación. Abre riesgos propios (R1 a R10 en su modelo), que se resuelven por otro lado y no con este documento.
- **#95:** `LIQUIDATION_REJECTED` publica el id del intento como `attemptId`.
- **#84:** un `resources` ausente se rechaza con `INVALID_PAYLOAD` en lugar de ir al DLT, y el payload de Motor se aceptó en `snake_case` y en `camelCase` (filas 8 y 18; desde la #222, 2026-10-11, solo `snake_case`).
- **#79:** `resources` obligatorio en `NORMAL` y `LLM` (ese caso iba al DLT hasta la #84).
- **#76:** la anulación de una cuenta inexistente o inactiva se rechaza (fila 12). 

Tres resultados posibles: ignorar y confirmar; DLT directo (`MalformedInboundEventException`, sin reintentos); reintentos (3 intentos en total, con 2 s de espera) y después DLT.

| # | Caso | Resultado hoy | Dónde |
|---|---|---|---|
| 1 | `eventType` que no atendemos | Se ignora y se confirma, sin idempotencia | `InboundEventDispatcher.dispatch` |
| 2 | Vacío, no JSON, no objeto, sin `eventType` | DLT directo | `InboundEnvelopeReader` |
| 3 | `eventId` ausente o no UUID, `eventVersion` distinto del entero 1, sin `producer` (solo si el tipo es nuestro) | DLT directo | `InboundEnvelopeReader.validate` |
| 4 | Payload ilegible o mal tipado (`status` o `challenge_type` desconocidos, `coins` no numérico, `result` que no es objeto) | DLT directo | `ChallengeEventsInboundHandler.read` |
| 5 | Sin `id_user`, `id_course` o `id_attempt` (COMPLETED y ABORTED) | DLT directo | `ChallengeEventsInboundHandler.read` |
| 6 | COMPLETED sin `challenge_type` o sin `result.status` | DLT directo | `ChallengeEventsInboundHandler.requireTypeAndStatus` |
| 7 | `active_item` con un elemento que no es UUID | DLT directo. Un `null` dentro de la lista (distinto del campo ausente, que vale `[]`) lanza `NullPointerException`, que no se atrapa: se reintenta antes de ir al DLT. La propuesta lo cambia a `INVALID_PAYLOAD` | `ChallengeEventsInboundHandler.toItemIds` |
| 8 | `resources` ausente (o `null`) en un `NORMAL` o `LLM`, aprobado o desaprobado | `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` e `invalidFields = ["resources"]` (#84), detectado al leer el payload y antes que la cuenta y el hold. Antes de la #84 (desde la #79) iba al DLT. En `LIVES` se acepta | `ChallengeEventsInboundHandler.handleCompleted` y `rejectInvalidPayload` |
| 8 bis | `coins`, `subtract_live` o `active_item` ausentes dentro de un `resources` presente | Valen `0`, `false` y `[]`; no es malformado | `ChallengeEventsInboundHandler.toAttempt` |
| 9 | Aprobado con monto 0 o negativo, o con `resources` presente sin `coins` (salvo un LLM aprobado, que nunca acredita desde 2026-10-13) | `LIQUIDATION_REJECTED` / `INVALID_COINS_AWARDED` | `rejectionReasonFor` |
| 10 | COMPLETED con hold inexistente, hold no `PENDING`, cuenta inexistente o inactiva | `LIQUIDATION_REJECTED` con `LIFE_HOLD_NOT_FOUND`, `LIFE_HOLD_INVALID_STATE`, `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE`. Con la #107 (mergeada el 2026-10-06), un intento sin hold se liquida sin vida en juego y `LIFE_HOLD_NOT_FOUND` dejó de salir | `rejectionReasonFor` |
| 11 | Mismo `eventId` repetido | Se descarta | `runAttempt` |
| 12 | ABORTED con cuenta inexistente o inactiva | `LIQUIDATION_REJECTED` con `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE` (#76; ver el apartado de cuenta). Antes la inexistente era fallo técnico y la inactiva no fallaba | `resolveAbortedAttempt` |
| 13 | ABORTED sin hold `PENDING` | No-op: solo libera los ítems `RESERVED` | `resolveAbortedAttempt` |
| 14 | Recuperación (`LIVES`) con `currentLives != 0` | Fallo técnico (no mapeada a propósito) | `rejectionReasonFor` |
| 15 | `active_item` con ids que no son `RESERVED` de esa cuenta e intento | Se ignoran con un `WARN` | `InventoryItemServiceImpl.resolveReservedItemsForChallenge` |
| 16 | Aprobado con `subtract_live=true` | Se ignora con `WARN` | `handleChallengeApproved` |
| 17 | Cualquier otra excepción | Reintentos y DLT | `rejectionReasonFor` devuelve `null` |
| 18 | Payload de Motor con los nombres en `snake_case` (`id_user`, `id_course`, `id_attempt`, etc.) | Motor publica así desde su PR #211 (mergeada el 2026-10-11, cierra su #202) y Accounting lee solo `snake_case`, sin alias, desde la #222 (issue #219): un cierre en `camelCase` llega sin identidad y va al DLT. Historia: la #84 aceptó los dos formatos (`@JsonAlias` en los 20 campos que cambiaban de nombre en la PR #66 de Motor, cerrada sin mergear el 2026-10-04); la #82 de Motor ("Stage 1", mergeada el 2026-10-05, `ac8dd25`) trajo el producer `tema-03-challenges-service` y el payload en `camelCase`; la #154 (2026-10-08) dejó solo `camelCase` y la #222 (2026-10-11) solo `snake_case` | `ChallengeClosurePayloadReader` |

Esta tabla describe el estado actual de `develop`, antes de las propuestas de la sección 2. Las propuestas cambian:
- Los casos 4, 6 y 7: un payload con campos de Motor mal formados pasa de DLT a `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD`.
- El caso 14: la recuperación sin necesidad pasa a no-op con auditoría.
- El caso 15: los ids ignorados pasan de `WARN` a auditoría.
- `subtract_live` en un `DISAPPROVE`: hoy ni se lee, y pasa a dejar una línea de auditoría (no hay fila: no existe hoy).
- El caso 16 (aprobado con `subtract_live=true`) pasa de `WARN` a auditoría (decisión 2026-10-07: los tres casos de banderas de Motor se tratan igual, ver `CHALLENGE_FLAG_MISMATCH` en el apartado 5).

---

## 1 bis. Motivos de rechazo que funcionan hoy (foto del código de `develop` al 2026-10-04; última PR mergeada: #100)

Fuente: solo el código de `develop` (commit `0316b5e`), sin mirar la documentación. Archivos: `ChallengeResolutionServiceImpl` y `ChallengeEventsInboundHandler`.

**Los motivos que existen en `develop` son seis.** Cinco se traducen por tipo de excepción en `rejectionReasonFor`, y el sexto, `INVALID_PAYLOAD` (#84), lo publica `rejectInvalidPayload`:

| Motivo | Quién lo lanza | En qué caminos puede salir |
|---|---|---|
| `ACCOUNT_NOT_FOUND` | `lockAccount`, al buscar la cuenta por `id_user` + `id_course` | Liquidación aprobada, liquidación desaprobada, recuperación (`LIVES`) y anulación |
| `ACCOUNT_INACTIVE` | `lockAccount`, que exige que la cuenta esté activa apenas la bloquea | Los mismos cuatro |
| `INVALID_COINS_AWARDED` | `applyChallengeCredit`, si el monto es nulo, 0 o negativo | Solo liquidación aprobada de `NORMAL` o `LLM`; un LLM aprobado no llega a `applyChallengeCredit` con ningún monto (2026-10-13) |
| `LIFE_HOLD_NOT_FOUND` | `resolveLifeHold`, si no existe ningún hold para esa cuenta e intento. Con la #107 (mergeada el 2026-10-06) dejó de salir de la liquidación: un intento sin hold se liquida sin vida en juego | Liquidación aprobada y desaprobada de `NORMAL` o `LLM` |
| `LIFE_HOLD_INVALID_STATE` | `resolveLifeHold`, si el hold existe pero no está `PENDING` | Los mismos dos |
| `INVALID_PAYLOAD` | `ChallengeEventsInboundHandler.handleCompleted` y `rejectInvalidPayload`, si falta el bloque `resources` | Solo `CHALLENGE_COMPLETED` de `NORMAL` o `LLM`, aprobado o desaprobado |

- **En la anulación** solo se traducen `ACCOUNT_NOT_FOUND` y `ACCOUNT_INACTIVE` (`abortRejectionReasonFor`). Cualquier otra excepción de la anulación se relanza como fallo técnico.
- **La recuperación (`LIVES`)** solo puede salir con los dos motivos de cuenta.
- **`INVALID_PAYLOAD`** hoy se usa solo para un `CHALLENGE_COMPLETED` de `NORMAL` o `LLM` sin el bloque `resources`. No pasa por `rejectionReasonFor`: lo publica un método del servicio, `rejectInvalidPayload`, que el handler llama directamente. Motor lo acepta para `resources` y guarda el motivo y `invalidFields` (tpi-engine-challenge#74 y #123); falta acordar la extensión a otros campos.

> **Nota (2026-10-14):** hoy son ocho motivos: se sumaron `ATTEMPT_ALREADY_SETTLED` (2026-10-06) y `ATTEMPT_ALREADY_ABORTED` (2026-10-14). Los lanza el registro de cierres (`ChallengeSettlementService`, apenas se bloquea la cuenta) en la liquidación, la recuperación y la anulación, y la anulación los traduce además de los de cuenta (`LiquidationRejectionReasons.forAbort`). En el orden de validación van justo después de la cuenta y antes del monto y del hold.

**Orden en que se valida** (si un evento tiene dos problemas, sale el primero):
- Aprobado `NORMAL` o `LLM`: cuenta (existe, activa), después el monto y después el hold (no existe, no está `PENDING`).
- Desaprobado `NORMAL` o `LLM`: cuenta, después el hold.
- Recuperación: cuenta, después el crédito de la vida.
- Anulación: cuenta, después se libera el hold y los ítems.
- El rechazo por `resources` ausente (`INVALID_PAYLOAD`) se revisa antes que todo esto, al leer el payload y sin consultar la base.

**Cómo se publica** (`publishRejection`): en una transacción nueva se registra la idempotencia con el `eventId` original y el tipo del evento (`CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED`). Si es nuevo, se escribe en el outbox un `LIQUIDATION_REJECTED` con un `eventId` propio, `aggregateType = CHALLENGE`, clave `studentId:courseId` y payload `correlationId`, `studentId`, `courseId`, `attemptId` (#95; ver la nota de abajo) y `reason`. Si ya estaba registrado, no se publica un segundo rechazo. Desde la #84, el payload suma `invalidFields`, la lista de campos que fallaron, y solo aparece cuando el motivo es `INVALID_PAYLOAD`: el de los demás rechazos no cambia.

**Nota: `attemptId` en lugar de `challengeId`.**
- Desde la #95, `LIQUIDATION_REJECTED` publica el id del intento como `attemptId`: es el `id_attempt` de Motor, y es lo que Motor necesita para ubicar el intento.
- Adentro de Accounting sigue llamándose `challengeId` (decisión del 2026-09-28: no renombrar el código ni la base hasta poder refactorizar). Para Motor, `challenge_id` es el desafío fijo entre intentos, así que ese nombre podía confundirlos. El cambio es solo en el campo que sale hacia Motor.
- La #95 incluyó el payload del rechazo, el modelo y el AsyncAPI.
- **Los otros eventos de salida también hay que cambiarlos.** `LIFE_HOLD_RELEASED` e `ITEM_CONSUMED` siguen publicando el id del intento como `challengeId` y tienen la misma confusión para quien los consuma. El campo que sale hacia otros servicios tiene que pasar a llamarse `attemptId` en esos eventos también. El cambio lo hacen los dueños de cada uno (life holds, en vidas; `ITEM_CONSUMED`, en ítems), y hay que actualizar el AsyncAPI y el modelo en el mismo PR. `LIFE_HOLD_EXPIRED` también sigue publicando `challengeId` hoy, pero no se renombra: se elimina con el diseño de tpi-accounting#97.

**Lo que no existe.** En `develop` no hay ningún `RESOURCES_MISSING` ni `INCOMPLETE_PAYLOAD` (verificado con una búsqueda en el código). `INVALID_PAYLOAD` e `invalidFields` existen desde la #84, pero solo para `resources` ausente. Ningún otro payload mal formado se rechaza con un evento: todo va al DLT con `MalformedInboundEventException`, sin reintentos (salvo un `null` dentro de `active_item`, que se reintenta) y sin tocar la base:
- JSON ilegible o un campo conocido mal tipado.
- Falta `id_user`, `id_course` o `id_attempt`.
- Un `CHALLENGE_COMPLETED` sin `challenge_type` o sin `result.status`.
- Un elemento de `active_item` que no es UUID.

Un aprobado sin `resources` no llega a `applyChallengeCredit`: se rechaza antes, con `INVALID_PAYLOAD`. `INVALID_COINS_AWARDED` queda solo para un monto 0 o negativo, o un `resources` presente que no trae `coins`. Desde 2026-10-13 un LLM aprobado no entra acá con ningún monto: se liquida sin acreditar.

**Fallos técnicos.** Cualquier otra excepción se relanza y termina en reintentos y DLT. Por ejemplo, las invariantes rotas (`IllegalStateException`) y un asiento inválido del ledger.

---

## 2. FLUJO NORMAL Y ERRORES: propuestas para cerrar

### PAYLOAD DEL EVENTO
### Cuando falta `resources`

Antes de la #79, un `CHALLENGE_COMPLETED` sin el bloque `resources` se leía como monto 0, sin vida a restar y sin ítems, y seguía su camino:
- Un aprobado terminaba en `LIQUIDATION_REJECTED` con `INVALID_COINS_AWARDED`: Motor se enteraba, pero el motivo decía "monto inválido" y no "falta el bloque".
- Un `DISAPPROVE` no se enteraba nadie: la vida se debitaba igual y los ítems volvían a `AVAILABLE` sin consumirse, porque `active_item` quedaba vacío.

Desde la #79, un `NORMAL` o `LLM` sin `resources`, aprobado o desaprobado, es un mensaje mal formado y va al DLT, sin reintentos y sin tocar la base. Eso arregla el `DISAPPROVE`, pero el aprobado, que antes salía como rechazo, ahora no le avisa a Motor.

La #84 (mergeada el 2026-10-03) lo corrigió como se proponía acá: el handler detecta el `resources` ausente al leer el payload, antes de tocar la base, y el servicio publica `LIQUIDATION_REJECTED` con el motivo `INVALID_PAYLOAD` e `invalidFields = ["resources"]`, en una transacción propia que registra la idempotencia, con el `correlationId` del evento original y sin reintentos ni DLT. Una reentrega no publica un segundo rechazo. Un `challenge_type` o `result.status` ausentes siguen siendo mal formados (DLT; esta propuesta lo cambia, ver el apartado siguiente), y un `resources` presente sin `coins` sigue siendo `INVALID_COINS_AWARDED`. Motor acepta el motivo y el campo para `resources` y los guarda (tpi-engine-challenge#74 y #123).

Un payload sin `resources` es un problema de Motor y Motor tiene que enterarse. Mandar el mensaje al DLT no alcanza, porque el DLT no le avisa a nadie. Solo un evento le llega.

**Lo que se propuso, ya implementado en la #84:** que un `CHALLENGE_COMPLETED` de tipo `NORMAL` o `LLM` sin el bloque `resources`, aprobado o desaprobado, se rechace con el motivo `INVALID_PAYLOAD` (con `invalidFields = ["resources"]`). Es el mismo motivo que proponemos para cualquier campo de Motor mal formado (ver el apartado de tipos de datos): no hay un motivo aparte para `resources`.
- Reemplaza en esta parte a la decisión de la Planning del 2026-09-30, que trataba un aprobado sin `resources` como `INVALID_COINS_AWARDED`.
- `INVALID_COINS_AWARDED` queda para un monto inválido (0 o negativo) y para un `resources` presente que no trae `coins`. Salvedad desde 2026-10-13: un LLM aprobado se liquida sin acreditar, con cualquier monto, y no entra acá (ver la decisión de Flor en el apartado de monto 0).
- No exige `resources` en `LIVES`: el servicio no lo usa. El handler lo lee igual para cualquier tipo, así que un `LIVES` con un `active_item` que no es UUID va al DLT. Tampoco aplica a `CHALLENGE_ABORTED`, que siempre llega con valores neutros.
- Los campos internos de `resources` (`coins`, `subtract_live`, `active_item`) se tratan aparte: si el bloque existe pero falta alguno, sigue valiendo el valor por defecto (`0`, `false`, `[]`).
- Se revisa antes que la cuenta y el hold, porque es un problema del payload y no depende de la base.
- Se detecta al leer el payload, antes de tocar la base: no hay nada que revertir. Se registra la idempotencia en una transacción nueva y se publica `LIQUIDATION_REJECTED` con el `correlationId` del evento original, sin reintentos ni DLT.
- Es terminal para ese `eventId`: Motor tiene que reenviar con uno nuevo.

Qué pasa con la vida y los ítems: en un `DISAPPROVE` sin `resources` rechazado, la vida **no** se debita y queda reservada con los ítems hasta que Motor cierre o repare la reserva (R3 y R4 de la #107), igual que con `INVALID_COINS_AWARDED`. Es un costo asumido.

Es un cambio de contrato (el motivo `INVALID_PAYLOAD`, el sexto, y el campo `invalidFields`). Ya está en el código y en el AsyncAPI. Motor lo acepta para `resources` y lo guarda; la extensión a otros campos sigue sin acordar.

Queda abierto: confirmar con Motor que acepta el motivo nuevo, y si ya tienen forma de reenviar un resultado con un `eventId` nuevo.

### Cuando falta `challenge_type` o `result.status`, o vienen con un valor desconocido

Hoy, en `develop` (incluida la #84), un `CHALLENGE_COMPLETED` sin `challenge_type` o sin `result.status` es un mensaje mal formado: va al DLT, sin reintentos. Un valor desconocido (`DISAPPROVED` en lugar de `DISAPPROVE`, `approved` en minúsculas, o un tipo que no sea `NORMAL`, `LLM` ni `LIVES`) rompe la lectura de todo el payload y también va al DLT. En los dos casos Motor no se entera.

Son errores de Motor, y Motor tiene que enterarse. No pueden ir al DLT.

**Proponemos:** rechazarlos con `LIQUIDATION_REJECTED` y `INVALID_PAYLOAD`, igual que `resources` ausente.
- `invalidFields` nombra el campo que falló: `challenge_type`, `result.status` o los dos, tal como los manda Motor.
- Aplica a `CHALLENGE_COMPLETED`. `CHALLENGE_ABORTED` no usa estos campos.
- Se detecta al leer el payload, antes de la cuenta y del hold, sin leer la base. Usa el mismo mecanismo que `resources`: transacción propia, idempotencia, `correlationId` del evento original, sin reintentos ni DLT.
- Si falta `challenge_type` no se sabe si el evento es de `LIVES`, así que no se exige `resources`: solo se informan los campos que se pudieron comprobar. Cuando Motor reenvíe corregido, `resources` se valida normal.
- Es terminal para ese `eventId`: Motor tiene que reenviar con uno nuevo. Como con `INVALID_COINS_AWARDED`, el hold queda `PENDING` y la vida y los ítems reservados hasta que Motor cierre o repare la reserva.
- No suma motivos nuevos: usa el mismo `INVALID_PAYLOAD`.

**Condición técnica.** Para rechazar un valor desconocido en `challenge_type` o `result.status` (por ejemplo `DISAPPROVED`), hay que poder seguir leyendo los ids del evento. Hoy esos dos campos se leen como enumeraciones, y un valor desconocido hace fallar la lectura de todo el payload, ids incluidos, así que no se puede responder y el mensaje va al DLT. La solución es leerlos como texto y validarlos después. Cuando el campo directamente falta, no hay problema: se lee como nulo y se puede rechazar sin este cambio.

La #84 deja estos dos casos como mal formados. Se cambian en la PR que implemente esta propuesta.

### Campos del payload que no son de Accounting

Hoy el payload se lee entero a un DTO que tipa todos los campos conocidos, incluidos los que Accounting nunca usa (`xp`, `score`, `completedAt`, `startedAt`, `difficulty`, `mandatory`, `performed_by_*`, `closure_reason`, entre otros). Un tipo equivocado en cualquiera de ellos rompe la lectura y manda el mensaje al DLT, aunque la liquidación no lo necesite. También pasa con la anulación: un `challenge_type` desconocido en un `CHALLENGE_ABORTED` va al DLT sin que lo usemos.

Los campos que no son de Accounting no nos importan, y no pueden frenar una liquidación ni una anulación.

**Proponemos:** que Accounting lea y valide solo lo que usa, y que cualquier otro campo (mal tipado, desconocido o ausente) se ignore.
- Para `CHALLENGE_COMPLETED`: `id_user`, `id_course`, `id_attempt`, `challenge_type`, `result.status`, y dentro de `resources`, `coins`, `subtract_live` y `active_item`. (`subtract_live` se lee para dejar un aviso cuando llega `true` en un aprobado, y para la auditoría de un `DISAPPROVE`, ver el apartado de `subtract_live` en ítems.)
- Para `CHALLENGE_ABORTED`: solo `id_user`, `id_course` e `id_attempt`.
- El DTO se reduce a esos campos. El contrato completo de Motor queda documentado en el modelo, no en el código.
- La #84 (mergeada) no redujo el DTO: agregó `@JsonAlias` con los nombres `camelCase` de Motor (`userId`, `attemptId`, etc.) en los 20 campos que cambian de nombre, para aceptar `snake_case` y `camelCase`. Hoy ya no hay DTO ni alias: `ChallengeClosurePayloadReader` lee el árbol, valida solo lo que usa y, desde la #222 (2026-10-11), solo `snake_case`.

**Red de contención por si Motor reenvía con otro `eventId`, solo para `LIVES`.** La idempotencia por `eventId` no detecta un segundo evento para el mismo intento si trae un `eventId` nuevo. Es lo que pasaría, por ejemplo, si Motor corrige y reenvía un resultado (supuesto, sin confirmar con Motor).
- **`NORMAL` y `LLM` quedan como están.** Con hold, el hold los protege (con la #107, un intento sin hold no tiene esa protección: ese doble crédito de monedas es el riesgo R1 de la #107 y se resuelve allí, no en este documento): se resuelve en la misma transacción que las monedas, la vida y los ítems, así que un segundo evento del mismo intento ya liquidado no cambia nada (tampoco el crédito de monedas): desde la #242 lo rechaza `challenge_settlements` antes de mirar el hold, con `LIQUIDATION_REJECTED` `ATTEMPT_ALREADY_SETTLED` (o `ATTEMPT_ALREADY_ABORTED`); `LIFE_HOLD_INVALID_STATE` queda como respaldo. Motor se entera de que su reenvío no sirvió. No se agrega ningún chequeo contra el ledger.

> **Nota (2026-10-15):** desde la #242 un segundo cierre del intento, de `NORMAL`, `LLM` o `LIVES`, lo rechaza `challenge_settlements` con `ATTEMPT_ALREADY_SETTLED` o `ATTEMPT_ALREADY_ABORTED` antes de mirar el hold. `LIFE_HOLD_INVALID_STATE` queda como respaldo para los intentos cerrados antes de la tabla (sin backfill).

- **`LIVES` no tiene hold, y ahí está el hueco real.** Hasta el 2026-10-14 la recuperación se protegía solo con `currentLives == 0` (ya no: ver la nota del 2026-10-15 en el apartado de vidas). Si el alumno recuperó 1 vida, volvió a perderla (queda en 0) y llega una réplica del evento viejo con un `eventId` nuevo, se vuelve a acreditar. Este razonamiento sale de leer el código, no se probó.
- **La propuesta para `LIVES`:** justo después de validar la cuenta y antes de acreditar, se busca si ya existe un asiento `CHALLENGE_RECOVERY_CREDIT` de ese intento para esa cuenta, por `source_reference_id` igual al `attemptId`, filtrando por cuenta y por tipo de movimiento (esa columna también guarda ids de órdenes). El `lives_ledgers` tiene un índice por esa columna, así que no hace falta una migración ni una tabla nueva.
- Si el asiento existe, el intento ya se liquidó: no se vuelve a acreditar, el mensaje queda resuelto y se deja una línea en `accounting.audit` con el `eventId`, la cuenta y el `attemptId`. No sale ningún evento.
- Si no existe (el primer evento se rechazó o fue al DLT y no se aplicó nada), se procesa normal, así el reenvío corregido de Motor pasa.
- La búsqueda va en la misma transacción y con la cuenta bloqueada, para que dos eventos simultáneos no se crucen.

> **Nota (2026-10-14):** superada, sin implementar. Un segundo `LIVES` del mismo intento con otro `eventId` lo rechaza `challenge_settlements` con `ATTEMPT_ALREADY_SETTLED`, también si el alumno volvió a 0 vidas, sin buscar en el ledger de vidas. Lo mismo para `NORMAL` y `LLM`, con o sin hold.
- Requiere una consulta nueva por `source_reference_id` en el repositorio del ledger de vidas, que es del dueño de vidas.

### TIPOS DE DATOS

> **Nota (2026-10-09, actualizada el 2026-10-14):** los nombres de campo de esta propuesta están en `snake_case` (`challenge_type`, `active_item`, `subtract_live`), que es lo que Motor publica desde su PR #211 (2026-10-11) y lo único que Accounting lee desde la #222; los `invalidFields` usan esos nombres: `challenge_type`, `result.status`, `resources`, `resources.coins` y `resources.active_item`.


**Regla general.**
- Un campo que Accounting usa y que viene con el tipo equivocado o con un valor ilegible es un error de Motor, y Motor tiene que enterarse con un evento.
- Un campo opcional que usamos y falta toma su valor por defecto (`0`, `false`, `[]`).
- Un campo que no es de Accounting se ignora siempre, sin importar su tipo.

**Identidad del evento.** Para poder responderle a Motor hace falta que la identidad del evento sea legible: un `eventId` UUID canónico y un `id_user`, `id_course` e `id_attempt` no vacíos. Además, tiene que entrar en lo que el rechazo guarda en el outbox:
- El `id_attempt`, hasta 36 caracteres: el rechazo lo guarda como `aggregate_id` (`CHAR(36)`), igual que las columnas de `challenge_id` y `source_reference_id`.
- El `id_user` y el `id_course`, hasta 99 caracteres combinados: el rechazo guarda `studentId:courseId` como `partition_key` (`VARCHAR(100)`).

Un id que cumple esos límites pero no corresponde a ninguna cuenta (por ejemplo, de 40 caracteres) sigue saliendo como `ACCOUNT_NOT_FOUND`, y Motor se entera. Si la identidad no se puede leer o no entra en esos límites, no hay a quién ni cómo responder: el mensaje va al DLT directo, como mal formado. Lo mismo vale para el sobre (JSON inválido, `eventVersion` distinto de 1, sin `producer`). El largo del `producer` no entra en esta regla.

**Si la identidad es legible pero un campo que usamos viene mal.**

**Proponemos:** que salga `LIQUIDATION_REJECTED` con el motivo `INVALID_PAYLOAD`, el mismo que la #84 ya usa para `resources`. El payload del rechazo lleva una lista `invalidFields` con los nombres de los campos que fallaron, para que Motor sepa qué corregir. Hoy solo se usa para `resources`; esta propuesta lo extiende a los demás campos.
- Se detecta al leer el payload, antes de tocar la base: no hay nada que revertir.
- La idempotencia se registra en una transacción nueva, el `correlationId` es el `eventId` del evento original, y no hay reintentos ni DLT.
- Es terminal para ese `eventId`: Motor tiene que reenviar con uno nuevo.
- Como con `INVALID_COINS_AWARDED`, el hold queda `PENDING` y la vida y los ítems reservados hasta que Motor cierre o repare la reserva.
- Se revisa antes que la cuenta y el hold, igual que el caso de `resources` ausente.

**Campos y qué pasa con cada uno** (solo en `CHALLENGE_COMPLETED` de tipo `NORMAL` o `LLM`, salvo donde se aclara):

| Campo | Tipo esperado | Si viene mal |
|---|---|---|
| `result.status` | `APPROVED` o `DISAPPROVE`, coincidencia exacta (mayúsculas, sin `DISAPPROVED`) | `INVALID_PAYLOAD` (ver el apartado de `challenge_type` y `result.status`) |
| `challenge_type` | `NORMAL`, `LLM` o `LIVES`, coincidencia exacta | `INVALID_PAYLOAD` (ver el mismo apartado) |
| `resources` | objeto | Ausente o mal tipado: `INVALID_PAYLOAD` (`invalidFields = ["resources"]`) |
| `resources.coins` | número con hasta 2 decimales y hasta 9.999.999.999,99 | No numérico, con más de 2 decimales o fuera de rango: `INVALID_PAYLOAD` con `invalidFields = ["resources.coins"]`. Ausente, 0 o negativo en un aprobado: `INVALID_COINS_AWARDED`, salvo un LLM aprobado, que se liquida sin acreditar con cualquier monto (2026-10-13) |
| `resources.subtract_live` | booleano | Mal tipado: `INVALID_PAYLOAD`. Ausente o `false` en un `DISAPPROVE`: se liquida normal y queda una línea de auditoría (ver ítems) |
| `resources.active_item` | lista de UUID en texto | Un elemento que no es UUID o es `null`: `INVALID_PAYLOAD` |

- `challenge_type` y `result.status` son obligatorios en `CHALLENGE_COMPLETED`; si faltan, también es `INVALID_PAYLOAD`.
> **Nota (2026-10-09), fila `resources.coins`:** `resources.coins` solo se valida en un **aprobado** de `NORMAL` o `LLM`. En un desaprobado no se usa y no puede rechazar: si trae un número legible se pasa al comando (y un monto positivo queda auditado), y si no, se pasa cero. En `LIVES` tampoco se valida. En un LLM aprobado se valida la forma, pero el monto, sea cual sea, no se acredita (2026-10-13). Límite conocido: el mapper común lee los decimales como `double`, así que un monto con más de 15 a 17 dígitos significativos llega redondeado.
>
> **Nota (2026-10-09), fila `resources.subtract_live`:** `subtractLive` y `addLive` son banderas, no campos que rechazan. Esta propuesta los trataba como campos de tipo booleano obligatorio: un valor mal tipado iba a `INVALID_PAYLOAD`. Quedó superado por la decisión del 2026-10-07 (#134, #145), que vale en `CLAUDE.md` y en `docs/accounting-modelo.md`, 4.b.b.c.b: ninguna de las dos decide nada (la vida de un desaprobado la decide el hold y el escudo, y la de una recuperación la decide `result.status`); nunca van al DLT ni rechazan la liquidación ni cambian su resultado; solo se controlan: si no coinciden con lo que Accounting resolvió, queda una línea de auditoría `CHALLENGE_FLAG_MISMATCH` (result `SUCCESS`, actor `SERVICE`, el motivo en `reason`). Ausente o `null` vale `false`, sin línea. Si llegan con un tipo que no es booleano (texto, número u objeto), se leen como `false`, la liquidación sigue y queda una línea con el motivo `SUBTRACT_LIVE_NOT_BOOLEAN` o `ADD_LIVE_NOT_BOOLEAN`. `subtractLive` y `addLive` no forman parte de `invalidFields`.

- **Monto con más de 2 decimales o fuera de rango.** Hoy no lo redondea la base: el código valida antes. `StudentAccountEntity` convierte el monto con `setScale(2, RoundingMode.UNNECESSARY)` y lanza `ArithmeticException` si hay más de 2 decimales, o `IllegalArgumentException("Amount exceeds account precision")` si se pasa del máximo (9.999.999.999,99, por `DECIMAL(12,2)`). Ninguna de las dos está mapeada a un rechazo: es un fallo técnico, con reintentos y DLT, el hold queda `PENDING`, el evento no queda registrado y Motor no se entera. Un monto como `100.500` sí se acredita como `100.50`. Como es un error de Motor, se propone `INVALID_PAYLOAD` con `invalidFields = ["resources.coins"]`.
- **`UUID.fromString` es laxo** y acepta formas no canónicas. Solo se documenta: lo peor que pasa es que el id no coincide con ningún ítem reservado y se ignora con auditoría.
- **`CHALLENGE_ABORTED`:** solo usa la identidad, así que, una vez reducido el DTO, ningún otro campo podrá hacerlo fallar. Hoy un `challenge_type` desconocido en una anulación va al DLT (ver el apartado de campos que no son de Accounting).
- **Comportamiento por defecto de Jackson,** sin garantizar: si acepta un monto como texto (`"100.50"`) o un id como número. No lo verificamos.

**Impacto en el código y el contrato:**
- El handler deja de lanzar `MalformedInboundEventException` por estos campos. Hoy lo hace por todos, y el servicio tiene que publicar el rechazo.
- Cambia el contrato de `LIQUIDATION_REJECTED`: un motivo nuevo (`INVALID_PAYLOAD`) y un campo nuevo en el payload (`invalidFields`). Motor y Notifications ya lo tienen (ver arriba); el modelo y el AsyncAPI en el mismo PR.
- Se aparta de la regla de `CLAUDE.md` que manda al DLT todo mensaje mal formado, **solo para `challenges.events`**: ahí esa regla queda para el sobre y la identidad. En `market.events` y `accounting.events` la regla sigue como está (por ejemplo, la compra de vidas de la #86 manda lo mal formado al DLT). Si el equipo quisiera el mismo criterio para otros tópicos, se aplicaría en otra PR, con un motivo `INVALID_PAYLOAD` en cada evento de rechazo (por ejemplo `LIFE_PURCHASE_REJECTED`); esta propuesta no lo propone.

Queda abierto:
- Motor confirmó por escrito en tpi-engine-challenge#74 (2026-10-04) que iba a consumir `LIQUIDATION_REJECTED` desde `accounting.events`, también para los rechazos de `CHALLENGE_ABORTED`. **Resuelto:** lo consume desde el 2026-10-06 (`AccountingRejectionListener`) y desde el 2026-10-09 también `LIQUIDATION_APPLIED` (su PR #129, [tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123)). Guarda cada rechazo con su motivo y `invalidFields`, para anulaciones y liquidaciones por igual (`docs/ACCOUNTING-REJECTION-PERSISTENCE.md` de su repo).
- Motor aceptó `INVALID_PAYLOAD` con `invalidFields = ["resources"]`. La extensión a `resources.coins`, `active_item`, `challenge_type` y `result.status` queda sin aceptar.

### CUENTA INEXISTENTE o INACTIVA

Después de validar el payload, es lo primero que se valida contra la base en cualquier evento de `challenges.events` que llegue bien armado, antes de tocar monedas, vidas o ítems. Aplica a todos los caminos: liquidación aprobada, liquidación desaprobada, recuperación de vida (`LIVES`) y anulación (`CHALLENGE_ABORTED`).

**Cómo se detecta.** Se busca y se bloquea la cuenta por `id_user` + `id_course` (`SELECT ... FOR UPDATE`) y, apenas se la tiene, se exige que esté activa:
- Si no existe una cuenta para ese par, el motivo es `ACCOUNT_NOT_FOUND`. También cae acá un `id_user` o `id_course` con un formato que no corresponde a ninguna cuenta, porque Accounting no los valida más que para que no estén vacíos.
- Si existe pero está dada de baja (`is_active = false`), el motivo es `ACCOUNT_INACTIVE`.

Como el bloqueo lee lo último confirmado, si una baja de cuenta gana el bloqueo, el evento ya la ve inactiva.

**Qué pasa.** En los cuatro caminos pasa lo mismo:
1. La transacción del intento se revierte entera: no se acredita nada, no se resuelve ninguna vida y no se toca ningún ítem.
2. En una transacción nueva se registra la idempotencia y se publica `LIQUIDATION_REJECTED` con el motivo, el `studentId`, el `courseId` y el `attemptId` del evento. El `correlationId` es el `eventId` del evento original.
3. No hay reintentos ni DLT: el mensaje queda resuelto y se confirma.

**Diferencias entre los dos caminos.**
- En la liquidación (`CHALLENGE_COMPLETED`) la idempotencia se registra con ese tipo de evento, además del `eventId`.
- En la anulación (`CHALLENGE_ABORTED`) se registra con el tipo `CHALLENGE_ABORTED`, y el `correlationId` es el `eventId` de la anulación.
- Cualquier otro fallo de la anulación sigue siendo técnico (reintentos y DLT). Solo cuenta inexistente o inactiva se rechaza. Antes de esta decisión, la anulación de una cuenta inexistente iba a reintentos y DLT, y la de una cuenta inactiva no fallaba.

**Qué queda en la cuenta.**
- Con cuenta inexistente no hay nada: no hay holds ni ítems.
- Con cuenta inactiva no debería quedar nada trabado: la baja libera los holds de monedas (#89, que implementó `AccountCoinReservationsPort`), los de vidas y los ítems `RESERVED`, y el escenario de la baja y la liquidación en paralelo (escenario 41) volvió a correr (#94).

Queda abierto, para Motor y Notifications:
- Resuelto: Motor recibe y guarda `LIQUIDATION_REJECTED` también cuando lo que se rechaza es una anulación (`docs/ACCOUNTING-REJECTION-PERSISTENCE.md` de su repo). Notifications ya lista `LIQUIDATION_REJECTED` en `contratos-kafka`.
- Para Motor: qué hace con este rechazo. 

### Riesgos que abre el cambio de contrato con Motor (#107)

El cambio de contrato del inicio de desafío (tpi-accounting#101: `lifeAtStake` en lugar de `ttlSeconds`, liquidación sin hold) lo implementó la #107 (mergeada el 2026-10-06). Abrió riesgos propios, que figuran en el modelo de esa PR (sección 4.b.b.b, R1 a R10) y **se resuelven por otro lado, no con este documento**:
- **R1:** doble crédito de monedas en un intento sin hold. Antes lo frenaba el hold ya resuelto.
- **R4:** un rechazo de liquidación deja todo reservado hasta que Motor repare.
- **R7:** `subtract_live` frente a `lifeAtStake`.
- **R10:** la liquidación no valida de quién es el intento. Decidido el 2026-10-17: lo valida Motor y Accounting confía en ellos.

Esta propuesta no define cómo se resuelven. Donde se solapa con ellos (la red de contención, la auditoría de `subtract_live`, la identidad del evento), lo dice en el apartado correspondiente.

## VIDAS
### Cuando llega una recuperación de vida y el alumno no está en 0 vidas

Una recuperación (`challenge_type = LIVES`) aprobada acredita exactamente 1 vida, y solo si el alumno tiene 0 (regla RF-REC-04). 
Si tiene vidas (`currentLives != 0`), hasta el 2026-10-14 `applyRecoveryCredit` lanzaba una excepción (ya borrada). No estaba mapeada a ningún motivo de rechazo, así que se trata como fallo técnico: reintentos (3 intentos en total) y DLT. Motor no se entera y el alumno no pierde nada, pero el mensaje queda trabado en el DLT.

El mismo caso aparece cuando llega un segundo `CHALLENGE_COMPLETED` aprobado del mismo intento con otro `eventId`: la primera recuperación ya subió la vida a 1 y la segunda choca con la regla.

En ninguno de los dos hay nada que acreditar: el alumno no necesitaba recuperar. No es un error de negocio que haya que rechazar.

**Proponemos:** tratarlo como un no-op con auditoría.
- No se acredita la vida y no se escribe ningún asiento en el ledger de vidas (así se cumple RF-REC-04).
- El mensaje queda resuelto: la idempotencia se registra, el offset se confirma y no hay reintentos ni DLT.
- No sale ningún evento, ni de rechazo ni de acreditación.
- Se escribe una línea en el logger `accounting.audit` con el `eventId`, la cuenta, el `attemptId`, el valor de `currentLives` y un motivo codificado (por ejemplo `RECOVERY_NOT_NEEDED`). Sirve para mostrarle a Motor que está mandando recuperaciones a alumnos que ya tienen vidas.
- No cambia el contrato con Motor.

Hasta el 2026-10-14 era fallo técnico el caso de PAR-12 con `maxLives < 1`; con la opción A `maxLives = 0` se trata como "ya en el máximo" y no lanza.

La red de contención contra el ledger para `LIVES` (ver el apartado de campos que no son de Accounting) cubre además el caso de un alumno que recuperó una vida, volvió a quedar en 0 y recibe una réplica del evento viejo con otro `eventId`.

> **Nota (2026-10-14):** el segundo caso (otro `CHALLENGE_COMPLETED` del mismo intento con otro `eventId`) ya no llega a `applyRecoveryCredit`: lo rechaza `challenge_settlements` con `ATTEMPT_ALREADY_SETTLED`, también si el alumno volvió a 0 vidas. El primero, una recuperación con `currentLives != 0`, ya no es fallo técnico: ver la nota siguiente.

> **Nota (2026-10-15):** se implementó la opción A y no el no-op propuesto. Al liquidar un `LIVES` aprobado ya no se exige `currentLives == 0`: se acredita 1 vida truncada al máximo de PAR-12. Si el alumno ya está en el máximo no se asienta nada, queda `LIFE_RECOVERY_AT_MAXIMUM` y sale `LIQUIDATION_APPLIED`. `InvalidRecoveryStateException` se borró.

Código y documentación afectados:
- `LifeCreditServiceImpl.applyRecoveryCredit`, que es del dueño de vidas: HECHO (2026-10-15) como opción A: ya no hay `throw`; devuelve un `RecoveryCreditResult` y el settler audita `LIFE_RECOVERY_AT_MAXIMUM` si no acreditó.
- El test que hoy espera la excepción:
  - En vez de esperar la excepción, espera que el método vuelva normalmente.
  - Mantiene las tres comprobaciones que ya tiene: no cambia currentLives, no guarda la cuenta y no escribe el asiento.
  - Suma una comprobación de la línea de auditoría (si el formato lo permite verificar).

### Cuando el hold de vida no existe o no está pendiente

Aplica a la liquidación aprobada y desaprobada de tipo `NORMAL` y `LLM`. La recuperación (`LIVES`) no usa hold.

- Si no existe ningún hold para esa cuenta y ese intento (nunca se reservó, o Motor manda un `id_attempt` que no corresponde), el motivo es `LIFE_HOLD_NOT_FOUND`.
- Si el hold existe pero ya no está `PENDING` (ya se resolvió o se anuló antes), el motivo es `LIFE_HOLD_INVALID_STATE`. El job de expiración por TTL ya no existe: la #110 (diseño de tpi-accounting#97, 2026-10-07) lo eliminó. Desde la #242, un segundo cierre sale como `ATTEMPT_ALREADY_SETTLED` o `ATTEMPT_ALREADY_ABORTED`; este motivo queda para los intentos anteriores a la tabla.

En los dos casos se revierte la transacción, se publica `LIQUIDATION_REJECTED` en una transacción nueva y no hay reintentos ni DLT. El rechazo es terminal para ese `eventId`. No queda ningún cambio a medias: en un aprobado no se acreditan monedas, en un `DISAPPROVE` no se debita la vida y los ítems no se tocan (ya estaban liberados o nunca existieron).

`LIFE_HOLD_INVALID_STATE` mezcla causas que Motor no puede distinguir entre sí: ya resuelto, anulado antes y, hoy, liberado por el job de TTL (esta última la elimina el diseño de tpi-accounting#97). Desde la #242 ya no mezcla ya resuelto con anulado antes: lo decide `challenge_settlements` antes de mirar el hold.

**Proponemos:** dejarlo como está y corregir el texto del modelo, que describe `LIFE_HOLD_NOT_FOUND` como "no hay ningún hold `PENDING`". El código lo lanza solo cuando no existe ninguna fila, y con una fila no `PENDING` sale `LIFE_HOLD_INVALID_STATE`.

> **Nota (2026-10-14):** `LIFE_HOLD_INVALID_STATE` ya no mezcla "ya resuelto" con "anulado antes": antes de mirar el hold, `challenge_settlements` rechaza con `ATTEMPT_ALREADY_SETTLED` (lo cerró una liquidación) o `ATTEMPT_ALREADY_ABORTED` (lo cerró una anulación). Queda como defensa de respaldo para los intentos cerrados antes de la tabla, que no tienen fila (sin backfill).

### Cuando los datos de vidas no cuadran

Hay tres invariantes que, si se rompen, se tratan como fallo técnico:
- Un hold que no reserva exactamente 1 vida.
- Un `reservedLives` menor que lo que reserva el hold.
- En un `DISAPPROVE`, vidas actuales que no cubren las reservas que quedan.

Las tres escriben un log `CRITICAL` en el log técnico (no en `accounting.audit`: es una alarma para quien opera el servicio, no un hecho sobre el evento recibido) y lanzan una excepción. Nunca se corrige el valor en silencio. También es técnico un asiento inválido en el ledger de vidas, pero ese no escribe el `CRITICAL`.

No son errores de Motor ni del alumno: son datos rotos nuestros. Por eso no corresponde un `LIQUIDATION_REJECTED`, que le diría a Motor algo que no es verdad.

**Proponemos:** mantenerlo como fallo técnico (reintentos y DLT), igual que el ítem con 0 cargas. Los reintentos no lo arreglan pero tampoco hacen daño.

## ÍTEMS

Al iniciar el desafío se reservan los ítems equipados que aplican al desafío según su alcance (`applicable_challenge_scope` y el `content_type` del desafío) y, si el pedido trae `item_filter`, según esa política. Los de alcance `NO_EXAMS` se reservan salvo que el pedido traiga `is_exam: true`; con `false` o sin el campo se reservan como los `ALL` (ver `accounting-modelo.md`, 4.b.b.b). Lo que Accounting no reservó, Motor nunca lo recibe en `reservedItems`, así que nunca debería devolverlo.

Un ítem reservado queda atado a un intento (`reserved_challenge_id` = el `id_attempt` de Motor). Los ítems de otro intento de la misma cuenta no se tocan.

### Cuando el intento se cierra con `CHALLENGE_COMPLETED` (NORMAL o LLM)
El orden es fijo: primero se resuelve la vida y después los ítems, todo en la misma transacción.

### Flujo normal

### 1. **Ids de `active_item` que sí están reservados** Cada uno gasta una carga (`remaining_uses` baja en 1).
   - Si llega a 0, el ítem pasa a `CONSUMED`, guarda el `consumed_challenge_id` y sale `ITEM_CONSUMED`.
   - Si todavía le quedan cargas (ejemplo: un escudo de 2 cargas), vuelve a su fila (`EQUIPPED`) y **no sale ningún evento**. Queda abierto si alguien necesita enterarse de un uso que no agota el ítem.

### 2. `active_item` vacío con ítems reservados: es válido 
- Una lista vacía con ítems reservados para ese intento significa "no se usaron": los `RESERVED` vuelven a su fila (`EQUIPPED`).
- No se valida ni se avisa. No es distinguible de un olvido de Motor, así que un error de Motor de este lado no lo podemos cubrir.
- Sin cambio de código.

### 3. **Ids repetidos en la lista** 
- Se tratan como uno solo: una sola carga. Pendiente: documentar

### 4. **El escudo** 
- El escudo es el ítem con efecto `ABSORB_FAILURE` (se detecta por el efecto, como hace Motor, no por el tipo). Accounting no decide si el escudo se usó: lo sabe por `active_item`, que es lo que Motor reporta. El escudo actúa solo al cierre de un desaprobado con vida en juego: no hay fallas intermedias (decisión 2026-10-07; confirmado por Motor como parte de su contrato en [tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123) (2026-10-09) y escrito en `docs/G09-ACUERDO-EFECTOS-ITEMS.md` de su repo; el código se verificó en `AttemptClosureEventAssembler.completed`, `develop` `d07cdbb`, 2026-10-07).

- **Cuando el intento es aprobado y el escudo viene en `active_item`.** El escudo no actúa sobre un aprobado: no se gasta, vuelve a su fila (`EQUIPPED`) con sus cargas y queda la línea de auditoría `SHIELD_KEPT_ATTEMPT_APPROVED` (sin hold, `SHIELD_KEPT_NO_LIFE_AT_STAKE`). La vida se libera siempre con `CHALLENGE_APPROVED` y se acreditan las monedas.

- **Cuando el intento es `DISAPPROVE` y el escudo viene en `active_item`.** Si había hold, el escudo absorbe la falla: el hold se libera con `SHIELD_APPLIED`, la vida se conserva (sin asiento, `totalLivesLost` no sube) y el escudo gasta una carga (decisión 2026-10-07, [#134](https://github.com/2026-P4-BE/tpi-accounting/issues/134)). El escudo se detecta por el ítem, no por `subtract_live`. Sin hold (`lifeAtStake = false`) no hay vida que proteger y el escudo no se gasta. 
- **Cuando el escudo está reservado pero no viene en `active_item`.** Vuelve a su fila (`EQUIPPED`) sin gastar carga, como cualquier ítem no usado.

- **Cuando el id del escudo no está reservado.** Se ignora y se audita (ver el apartado de ids no reservados). En un desaprobado con hold, sin ningún escudo reservado y listado, la vida se pierde (`CHALLENGE_FAILED`); también si hay un escudo reservado que Motor no listó.

- **Cuando vienen dos escudos en la lista.** En un desaprobado con hold alcanza con que uno sea un escudo reservado y listado para resolver `SHIELD_APPLIED`. Cada uno gasta su propia carga. PENDIENTE: DECISIÓN DE NEGOCIO: ¿se puede impedir que se equipen al mismo tiempo dos instancias del mismo tipo de ítem?

### Errores

### 1. `active_item` con ids que no están `RESERVED` para esa cuenta e intento 
- Hecho confirmado por el equipo: Motor solo puede devolver ids que le dimos nosotros en la respuesta de la reserva (`reservedItems`). No los persiste, los tiene durante el intento. Por lo tanto un id fuera de lo reservado solo puede venir de un error de Motor.
- Hoy esos ids se ignoran con un `WARN` suelto, sin más detalle.
- Propuesta: La liquidación sigue normal y los ids no reservados se ignoran, pero el error de Motor queda auditado. En lugar del `WARN` actual se escribe una línea en el logger `accounting.audit` con el `eventId`, la cuenta, el `attemptId` y la lista de ids ignorados, con un motivo codificado (por ejemplo `ACTIVE_ITEM_NOT_RESERVED`). Así se le puede mostrar a Motor, con datos, qué está mandando mal.
- Si la lista mezcla ids válidos e inválidos, los válidos se procesan normal y solo los inválidos se ignoran.
- No hay motivo de rechazo nuevo ni cambio de contrato con Motor.
- Solo aplica a `CHALLENGE_COMPLETED`: `CHALLENGE_ABORTED` no recibe ids de ítems consumidos, todos los reservados pasan a available, sin gastar cargas.

### 2. `active_item: [null]` 
- Hoy `UUID.fromString(null)` lanza `NullPointerException`, que el handler no atrapa: va a reintentos y DLT.
- Propuesta: tratarlo como un campo mal formado de Motor: `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` y `invalidFields = ["resources.active_item"]` (ver el apartado de tipos de datos), con un test.

### 3. Un `active_item` que no es UUID
- Hoy va al DLT como mal formado.
- Propuesta: igual que el `null`, `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` y `invalidFields = ["resources.active_item"]`.

### 4. Cuando un ítem reservado tiene 0 cargas

Un ítem reservado nunca debería tener 0 cargas: cuando `remaining_uses` llega a 0, el ítem pasa a `CONSUMED` en el mismo paso y de ahí no sale. Si aun así aparece uno, al liquidarlo `InventoryItemEntity.resolve` lanza `IllegalStateException`. Hoy ese error no está mapeado: se revierte toda la liquidación, se reintenta (3 intentos en total) y va al DLT.

La base no lo impide: el `CHECK` dice que `CONSUMED` exige 0 cargas, pero no que 0 cargas exija `CONSUMED`. Un ítem `EQUIPPED` o `RESERVED` con 0 cargas solo puede ser un bug o una edición manual.

No es un caso de negocio: no es un error de Motor ni del alumno, es un dato roto nuestro. Por eso no corresponde un `LIQUIDATION_REJECTED`, que le diría a Motor algo que no es verdad.

**Proponemos:** dejarlo como fallo técnico (reintentos y DLT), pero que no pase en silencio. Se escribe un log `CRITICAL` en el log técnico (no en la auditoría) con el id del ítem, la cuenta y el `attemptId`, igual que en las otras invariantes rotas del servicio. Así alguien lo ve antes de revisar el DLT.

- **Implementado (2026-10-09):** `InventoryItemServiceImpl.resolveReservedItemsForChallenge` escribe el `CRITICAL` (`log.error`, con el id del ítem, la cuenta, el intento y las cargas: `remaining_uses` de `max_charges`) para **cada ítem reservado del intento que ya no tiene cargas**, esté o no en `active_item`. Mirar solo los listados no alcanza: el liquidador saca los escudos de la lista en tres caminos, y el escudo es el ítem multi-carga que más probablemente quede roto. La alarma sale antes de resolver, así que reporta todos los rotos aunque `resolve` falle en el primero. `resolve` sigue lanzando `IllegalStateException` solo cuando el ítem se gasta. Probado contra la base en `InventoryItemServiceIntegrationTest`. El `eventId` no se imprime todavía: el método no lo recibe, y se suma cuando cambie su firma (HU63 T02).
- Los reintentos no lo arreglan, pero tampoco hacen daño (unos segundos): no se justifica una excepción especial para saltearlos.
- La asimetría sigue abierta, pero ya no es silenciosa: si el ítem con 0 cargas no viene en `active_item` (o es un escudo que no se gasta), vuelve a su fila (`EQUIPPED`) sin error y deja el `CRITICAL`. La fila sigue rota y queda equipable: se resuelve con el `CHECK` de la base y con `reserve`, que no se tocan acá.

Queda abierto, para Julieta: si conviene que el `CHECK` también prohíba que un ítem con 0 cargas esté en cualquier estado que no sea `CONSUMED`, y si `reserve` debería rechazar un ítem sin cargas. Implica una migración.

### 5. `subtract_live` en un `DISAPPROVE`

> **Nota (2026-10-09):** `subtractLive` y `addLive` son banderas, no campos que rechazan. Esta propuesta los trataba como campos de tipo booleano obligatorio: un valor mal tipado iba a `INVALID_PAYLOAD`. Quedó superado por la decisión del 2026-10-07 (#134, #145), que vale en `CLAUDE.md` y en `docs/accounting-modelo.md`, 4.b.b.c.b: ninguna de las dos decide nada (la vida de un desaprobado la decide el hold y el escudo, y la de una recuperación la decide `result.status`); nunca van al DLT ni rechazan la liquidación ni cambian su resultado; solo se controlan: si no coinciden con lo que Accounting resolvió, queda una línea de auditoría `CHALLENGE_FLAG_MISMATCH` (result `SUCCESS`, actor `SERVICE`, el motivo en `reason`). Ausente o `null` vale `false`, sin línea. Si llegan con un tipo que no es booleano (texto, número u objeto), se leen como `false`, la liquidación sigue y queda una línea con el motivo `SUBTRACT_LIVE_NOT_BOOLEAN` o `ADD_LIVE_NOT_BOOLEAN`. `subtractLive` y `addLive` no forman parte de `invalidFields`.


- **Superado (2026-10-07, PR del escudo en desaprobado):** Accounting sigue sin decidir con `subtract_live`, pero ahora lo controla con una línea de auditoría única, `CHALLENGE_FLAG_MISMATCH`, con el motivo en `reason`: en un `DISAPPROVE` con hold, si hay escudo y llega `true` (`SUBTRACT_LIVE_TRUE_WITH_SHIELD`) o si no hay escudo y no llega `true` (`SUBTRACT_LIVE_NOT_TRUE_WITHOUT_SHIELD`); y en un aprobado con hold que llega `true` (`SUBTRACT_LIVE_TRUE_IN_APPROVED`, antes un `WARN`). `add_live` recibe el mismo trato. El escudo se detecta por el ítem y resuelve `SHIELD_APPLIED`. No se distingue "ausente" de `false` (el handler sigue leyendo un booleano), por eso el motivo dice "no llegó en true" y no "llegó en false". Lo que sigue es el texto original de la propuesta.
- Accounting no decide nada con `subtract_live`: en un `DISAPPROVE` la vida se debitaba siempre (`CHALLENGE_FAILED`), y en un aprobado el campo solo dispara un aviso si llega `true`.
- Hoy no se puede distinguir "vino `false`" de "no vino": el handler convierte un campo ausente en `false` y el servicio ni recibe el valor en la rama desaprobada.
- Con un escudo en `active_item` es el caso más delicado: si Motor manda `subtract_live=false` para decir que el escudo absorbió la falla, Accounting hacía lo contrario (debitaba la vida y además consumía el escudo); ya no. 

**(HISTÓRICO, no implementar tal cual: lo implementado es `CHALLENGE_FLAG_MISMATCH`, ver la nota "Superado" de arriba. No se distingue ausente de `false` y no existen los motivos `SUBTRACT_LIVE_FALSE_IGNORED` ni `SUBTRACT_LIVE_MISSING`.)** **Proponemos:** leer `subtract_live` como nullable (`Boolean`, con `null` si falta), pasarlo hasta `handleChallengeDisapproved` y, en un `DISAPPROVE`:
- **`false` explícito:** se liquida normal y se deja una línea en `accounting.audit` con un motivo codificado (por ejemplo `SUBTRACT_LIVE_FALSE_IGNORED`), indicando que la vida se debitó igual (y, si había escudo, que también perdió una carga).
- **Ausente:** se liquida normal y se deja una línea en `accounting.audit` con otro motivo (por ejemplo `SUBTRACT_LIVE_MISSING`). Los dos motivos son distintos para que la auditoría no diga que Motor mandó `false` cuando el campo ni vino. No es un error de payload: Accounting no usa el campo para decidir, y rechazar la liquidación por eso frenaría el resultado del alumno.
- **`true`:** se liquida normal, sin auditoría.
- **Tipo equivocado** (por ejemplo `"si"`): `INVALID_PAYLOAD`, como dice la tabla de tipos de datos.
- **Solo cuando hay hold.** Con la #107 (mergeada el 2026-10-06), un intento sin hold (`lifeAtStake = false`) descarta `subtract_live` y no se audita: la auditoría de arriba vale solo si hay hold (R7 de la #107). Motor ya manda `subtract_live = false` siempre que no hay hold, así que no se pierde nada.

Es un hecho sobre el evento recibido, por eso va a la auditoría. Si Motor omitiera el campo en todos sus desaprobados, cada uno dejaría una línea; si resultara ruidoso, se puede bajar a un solo aviso. Queda abierto, para Motor, qué significa `subtract_live` en un `DISAPPROVE` (pregunta 3 de la sección 4). 

## MONEDAS

### Cuando un aprobado trae monto 0, negativo o sin `coins`

Aplica a un `CHALLENGE_COMPLETED` aprobado de tipo `NORMAL`: desde 2026-10-13 un LLM aprobado se liquida sin acreditar con cualquier monto (ver la decisión de Flor más abajo). En un `DISAPPROVE`, `coins = 0` es el valor normal y no dispara nada; si trae un monto positivo, se ignora.

**Cómo se detecta.** `applyChallengeCredit` valida `coins > 0` antes de tocar el saldo. Si el monto es 0, negativo o falta (el bloque `resources` existe pero no trae `coins`, que se lee como 0), lanza `InvalidChallengeCreditAmountException`. Un `resources` ausente entero se trata aparte (motivo `INVALID_PAYLOAD`, ver el apartado del payload).

**Qué pasa.**
1. Se revierte la transacción del intento entera: no se acredita nada, no se resuelve la vida ni se tocan los ítems.
2. En una transacción nueva se registra la idempotencia y se publica `LIQUIDATION_REJECTED` con `reason = INVALID_COINS_AWARDED` y el `correlationId` del evento original.
3. No hay reintentos ni DLT: el mensaje queda resuelto y se confirma.

**Qué queda en la cuenta.** El hold sigue `PENDING`, la vida sigue reservada y los ítems siguen `RESERVED`. Antes el job de expiración por TTL los liberaba con el tiempo; la #110 (diseño de tpi-accounting#97) lo eliminó: la reserva queda abierta hasta que Motor la cierre o la repare (R4 de la #107). Un test fija que no se libera al rechazar. El rechazo es terminal para ese `eventId`: para resolverlo, Motor tendría que reenviar el resultado con uno nuevo mientras el hold siga vivo; hoy no lo hace ni tiene flujo de reparación (su `develop` `c7b46ab`), así que queda así hasta otro cierre o la baja de la cuenta.

**Orden en que se valida.** La validación del monto va después de la de la cuenta y antes de la del hold: `INVALID_PAYLOAD`, `ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `ATTEMPT_ALREADY_SETTLED` o `ATTEMPT_ALREADY_ABORTED` (desde 2026-10-14, el registro de cierres), `INVALID_COINS_AWARDED`, `LIFE_HOLD_NOT_FOUND`, `LIFE_HOLD_INVALID_STATE`. Si un evento tiene dos problemas a la vez, sale el motivo que aparece primero.

**Decisión de Flor (2026-10-13), LLM aprobado con cualquier monto:** según Motor ([issue #218](https://github.com/2026-P4-BE/tpi-accounting/issues/218), sección 3.3) un LLM otorga solo XP y nunca monedas, así que lo publica con `coins = 0` (es lo que informa Motor, no un contrato firmado). Por eso un LLM aprobado nunca acredita monedas, sea cual sea el monto. `ChallengeAttemptSettler` no llama a `applyChallengeCredit`: no hay asiento de monedas ni `BALANCE_CREDITED`, los ítems se resuelven y sale `LIQUIDATION_APPLIED`. Con `0`, `null` o ausente no pasa nada más; con un monto distinto de 0, positivo o negativo, queda una línea `CHALLENGE_FLAG_MISMATCH` con el motivo `COINS_IGNORED_IN_LLM` y el monto en `coins`. Un `coins` que no es número (o con más de 2 decimales o fuera de rango) sigue siendo `INVALID_PAYLOAD`. `NORMAL` con 0, negativo o sin `coins` sigue rechazado. Consecuencia aceptada: sin crédito de monedas desaparece el rastro que la guarda de monedas daba a un LLM aprobado sin hold; un cierre repetido suyo con otro `eventId`, sin hold ni ítem `CONSUMED`, se procesaba de nuevo, sin efectos. Desde el 2026-10-14 lo rechaza `challenge_settlements` con `ATTEMPT_ALREADY_SETTLED`.

**Decisión de equipo (Planning del 2026-09-30):** un aprobado sin monto es un rechazo de negocio, no un mensaje roto. Hoy esto vale para un `resources` presente sin `coins`; un `resources` ausente entero pasa a `INVALID_PAYLOAD` (ver el apartado del payload).

**Proponemos:** dejarlo como está.

### Cuando un `DISAPPROVE` trae `coins` mayor que 0

> **Nota (2026-10-09):** implementado, pero con la acción `CHALLENGE_FLAG_MISMATCH` y el motivo `COINS_IGNORED_IN_DISAPPROVE` en vez de una acción propia (misma familia: un dato de Motor que no coincide con lo que Accounting resolvió). Resultado `SUCCESS`, actor `SERVICE` (el `producer`), la cuenta, el `attemptId` como referencia, el `eventId` y el monto ignorado en el detalle `coins`. No sale con `0`, ausente o ilegible, ni en un aprobado, y no cambia el resultado: no se acredita nada. Una recuperación `LIVES` con monto positivo deja `COINS_IGNORED_IN_LIVES`.


Un `CHALLENGE_COMPLETED` desaprobado nunca acredita monedas: el valor normal de `coins` es 0. Si llega con un monto positivo, Accounting lo ignora: el handler lo lee, pero la rama desaprobada no lo usa, y hoy no queda ningún aviso. Un monto positivo en un desaprobado es una inconsistencia de Motor: o el resultado o el monto están mal.

**Proponemos:** que el caso no pase en silencio. Se escribe una línea en `accounting.audit` con el `eventId`, la cuenta, el `attemptId`, el monto ignorado y un motivo codificado (por ejemplo `COINS_IGNORED_IN_DISAPPROVE`), indicando que no se acreditó nada. Es un error de Motor, por eso va a la auditoría y no al log técnico (ver los criterios generales). No cambia el contrato ni el resultado de la liquidación.

---

## CRITERIOS GENERALES

**Criterio para decidir dónde se escribe un aviso:**
- A `accounting.audit` va un hecho sobre el evento que recibimos y que se le puede mostrar a Motor (ids de ítem ignorados, `subtract_live` y `add_live` que no coinciden con el resultado (`CHALLENGE_FLAG_MISMATCH`), `subtract_live` ausente o en `false` en un desaprobado, monto positivo en un desaprobado ignorado, recuperación sin necesidad, intento ya liquidado en `LIVES`), y el resultado de una acción (liquidación aplicada o rechazada). Hoy el flujo de desafíos ya escribe una línea en ese logger: `LIFE_CHALLENGE_DEDUCTED`, que deja el ledger de vidas al debitar una vida en un `DISAPPROVE`. Las demás líneas de esta propuesta son nuevas.
- Al log técnico (`ERROR` con prefijo `CRITICAL`) va un dato roto nuestro que necesita que alguien intervenga.

**Criterio general para los fallos técnicos** (vale para monedas, vidas, ítems y para el outbox):
- Si falla algo que no es un motivo de rechazo de negocio (el asiento del ledger, el outbox, la base, una invariante rota), el tratamiento es siempre el mismo: se revierte toda la transacción del intento, el mensaje no se confirma, se reintenta (3 intentos en total, con 2 s de espera) y después va al DLT.
- No se publica `LIQUIDATION_REJECTED`: ese evento es solo para los motivos de negocio acordados, y un fallo técnico no es un error de Motor ni del alumno.
- No hay cambios de código por este criterio: es lo que ya hace el sistema. Hay que dejarlo escrito para que nadie lo trate como un rechazo.
- Los reintentos ayudan en una falla transitoria (base caída, timeout) y no arreglan una falla determinística (dato roto). En ese caso el mensaje termina en el DLT, y el DLT hoy no tiene reproceso ni dueño documentado (queda abierto).

---

## 3. Pendiente de revisar con el equipo

### Campos ausentes
- `subtract_live`: no decide nada en COMPLETED. En aprobado solo escribe un `WARN` si viene `true`; en `DISAPPROVE` ni se lee y la vida se pierde siempre. Confirmar con Motor que ese campo no tiene semántica de este lado, y documentarlo como campo ignorado. — PROPUESTO: en un `DISAPPROVE`, `false` y ausente dejan una línea de auditoría con motivos distintos (ver ítems). Falta confirmar con Motor qué significa

> **Nota (2026-10-09):** `subtractLive` y `addLive` son banderas, no campos que rechazan. Esta propuesta los trataba como campos de tipo booleano obligatorio: un valor mal tipado iba a `INVALID_PAYLOAD`. Quedó superado por la decisión del 2026-10-07 (#134, #145), que vale en `CLAUDE.md` y en `docs/accounting-modelo.md`, 4.b.b.c.b: ninguna de las dos decide nada (la vida de un desaprobado la decide el hold y el escudo, y la de una recuperación la decide `result.status`); nunca van al DLT ni rechazan la liquidación ni cambian su resultado; solo se controlan: si no coinciden con lo que Accounting resolvió, queda una línea de auditoría `CHALLENGE_FLAG_MISMATCH` (result `SUCCESS`, actor `SERVICE`, el motivo en `reason`). Ausente o `null` vale `false`, sin línea. Si llegan con un tipo que no es booleano (texto, número u objeto), se leen como `false`, la liquidación sigue y queda una línea con el motivo `SUBTRACT_LIVE_NOT_BOOLEAN` o `ADD_LIVE_NOT_BOOLEAN`. `subtractLive` y `addLive` no forman parte de `invalidFields`.

- `coins > 0` en `DISAPPROVE` se ignora sin log. — PROPUESTO: pasa a una línea en `accounting.audit` (ver el apartado de monedas)
- `UUID.fromString` es laxo (acepta formas no canónicas) y el `eventId` del sobre se valida con regex estricta. — PROPUESTO: solo se documenta (ver tipos de datos)

### Monto inválido (`INVALID_COINS_AWARDED`)
- Orden de prioridad en el flujo aprobado: `INVALID_PAYLOAD`, `ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `ATTEMPT_ALREADY_SETTLED` o `ATTEMPT_ALREADY_ABORTED` (desde 2026-10-14, el registro de cierres), `INVALID_COINS_AWARDED`, `LIFE_HOLD_NOT_FOUND`, `LIFE_HOLD_INVALID_STATE`. — Ya vale en `develop`: la cuenta se valida antes que el monto desde la #76, e `INVALID_PAYLOAD` va primero desde la #84. Falta pasar al modelo el orden completo
- Un aprobado con monto 0 rechaza toda la liquidación (vida e ítems incluidos) y deja el hold `PENDING` hasta que Motor cierre o repare la reserva. Pregunta para Motor: ¿puede un aprobado traer 0 monedas legítimamente? — RESPONDIDA (2026-10-13): sí, un LLM aprobado, según Motor en [issue #218](https://github.com/2026-P4-BE/tpi-accounting/issues/218) (sección 3.3: XP solo, nunca monedas; es lo que informa Motor, no un contrato firmado). Un LLM aprobado se liquida sin acreditar con cualquier monto; un `NORMAL` con 0 sigue rechazado.
- El rechazo es terminal para ese `eventId`: reenviar con el mismo se descarta como duplicado. Hay que decirlo en el contrato. — PROPUESTO
- Monto no numérico (`"abc"`): hoy va al DLT como malformado. — PROPUESTO: sale `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` (ver tipos de datos), no `INVALID_COINS_AWARDED` como decía el plan de Flor (F1.1)
- Escala o magnitud del monto: la base no lo redondea; hoy más de 2 decimales o un monto fuera de rango es un fallo técnico (`ArithmeticException` o `IllegalArgumentException`), con reintentos y DLT. — PROPUESTO: `INVALID_PAYLOAD` con `invalidFields = ["resources.coins"]` (ver tipos de datos)

### Otros puntos
- ABORTED con cuenta inexistente o inactiva (caso 12): decisión del 2026-10-02, implementada y mergeada en la #76: se trata como la liquidación, con `LIQUIDATION_REJECTED` (`ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE`). — RESUELTO; Motor ya recibe y guarda el rechazo por una anulación; Notifications ya lista `LIQUIDATION_REJECTED` en `contratos-kafka`
- `resources` ausente: la #79 lo mandó al DLT, siguiendo el plan de Flor (F0.5a) y contradiciendo la Planning del 2026-09-30 (rechazo con `INVALID_COINS_AWARDED`). Esta propuesta lo pasa a `INVALID_PAYLOAD`, y la #84 (mergeada) ya lo implementa y actualizó `CLAUDE.md`, el modelo y el AsyncAPI. — HECHO en el código; Motor acepta el motivo para `resources` y guarda `invalidFields`; falta acordar la extensión a los otros campos
- La recuperación con `currentLives != 0` ya no es fallo técnico: IMPLEMENTADO como opción A (2026-10-15), acredita 1 vida truncada al máximo y en el máximo no asienta y audita `LIFE_RECOVERY_AT_MAXIMUM`.
- Payload del rechazo sin `lifeHoldId`: el modelo lo dice a propósito, y el AsyncAPI ya declara el esquema del rechazo desde la #95, sin ese campo. Confirmar con Motor. — ABIERTO
- Versión del sobre: los comentarios del código todavía dicen `contratos-kafka` v3 (`KafkaMessagingConfig`, `EventEnvelope`), y el modelo también lo menciona en varios lugares (por ejemplo en los apartados de equipar ítems). `CLAUDE.md` ya habla de v5. — PROPUESTO: corregir los textos
- El `develop` de Motor publica `event_id` y `event_type` y el payload de cierre en `snake_case` desde su PR #211 (mergeada el 2026-10-11). Su PR #66 se cerró sin mergear el 2026-10-04; su #82 (mergeada el 2026-10-05, `ac8dd25`) había pasado el `producer` a `tema-03-challenges-service` y el payload de cierre a `camelCase` (`Event.DEFAULT_PRODUCER`, `ChallengeClosurePayload`), que Accounting aceptaba por los alias de la #84. Hoy Accounting lee solo `snake_case` (#222). La skill `contratos-kafka` v8 (§4.1) ya lista el payload de cierre en `snake_case`, con las mismas claves que el esquema de cierre de Motor (`docs/contracts/eventos-cierre-schema.json`; comparado el 2026-10-14); difieren el enum de `difficulty` (`EASY | MEDIUM | HARD` en la skill, `BASIC | MEDIUM | ADVANCED` en Motor) y el `producer` del ejemplo (`tema-09-challenge-engine`, cuando Motor publica `tema-03-challenges-service`). Roadmap ya lee las dos grafías, pero conviene confirmarlo con ellos. No hay test contra `contratos-kafka` (Motor sí tiene tests de serialización y un archivo golden del sobre). — ABIERTO
- DLT sin reproceso: no hay mecanismo ni dueño documentado. — ABIERTO
- El patrón común de rechazo de negocio ya está documentado (#73, mergeada) y nombra a `publishRejection` como una de las formas a seguir. Lo que sigue abierto es que su Javadoc todavía dice `PROVISORIO`. — ABIERTO (menor)

---

## 4. Preguntas para Motor
1. ¿`active_item` puede traer ids que no estaban en `reservedItems`? (Respuesta interna: no. Falta confirmación de Motor; en tpi-engine-challenge#74 dicen que todavía no envían escudos en `active_item` y que habilitarlos necesita un acuerdo específico.)
2. ¿Un aprobado puede traer 0 monedas legítimamente? (Respondida el 2026-10-13: sí, un LLM aprobado, que según Motor otorga solo XP y nunca monedas; ver el apartado del monto 0. Un `NORMAL` aprobado con 0 sigue rechazado. Antes se respondió en tpi-engine-challenge#74 que hoy `NORMAL` y `LLM` aprobados dan 50 o 100 monedas y `LIVES` da 0.)
3. ¿`subtract_live` tiene alguna semántica para Accounting, sobre todo en `DISAPPROVE`? (Respondida en tpi-engine-challenge#74 con el comportamiento de entonces: `true` al reprobar `NORMAL`/`LLM`. Hoy Motor lo manda `true` solo en un desaprobado `NORMAL` con hold y sin escudo; `AttemptClosureEventAssembler.completed`, verificado el 2026-10-09.)
4. (Respondida en tpi-engine-challenge#74.) Motor confirmó que va a consumir `LIQUIDATION_REJECTED`: usa `correlationId` para ubicar su evento de cierre y verifica `attemptId`, `studentId` y `courseId`. Registra el rechazo aparte del veredicto académico. Lo consume desde el 2026-10-06 y, desde el 2026-10-09, también `LIQUIDATION_APPLIED` (su PR #129). Aylen confirmó el 2026-10-04 que el tópico existe y que la publicación está habilitada en la mesh (un `ACCOUNT_NOT_FOUND` llegó a `LIQUIDATION_REJECTED`).
5. (Respondida en parte.) El `producer` y el payload de cierre ya se alinearon con la #82 y la #211 de Motor (mergeadas el 2026-10-05 y el 2026-10-11): `tema-03-challenges-service` y `snake_case` (v8). Queda pedir a Notifications que la skill `contratos-kafka` describa el payload real.
6. (Respondida en parte en tpi-engine-challenge#74.) Motor acepta `INVALID_PAYLOAD` con `invalidFields = ["resources"]`. Falta que acepte la extensión a `resources.coins`, `active_item`, `challenge_type` y `result.status`.
7. (Respondida en tpi-engine-challenge#74.) Motor confirmó que le interesa recibir `LIQUIDATION_REJECTED` también para los rechazos de `CHALLENGE_ABORTED`.
8. (Ya no aplica: la #107 entró el 2026-10-06.) Motor pidió sacar el TTL del inicio de desafío (tpi-accounting#101) y ya manda `life_at_stake`. Los holds de vida no vencen por tiempo y todo lo que tiene que ver con `LIFE_HOLD_EXPIRED` dejó de valer.
## 5. Cambios de código y doc que salen de esta propuesta
De lo que propone este documento ya está en `develop`: la anulación de una cuenta inexistente o inactiva (#76), el rechazo por `resources` ausente (#84) y `attemptId` en `LIQUIDATION_REJECTED` (#95). El resto no está hecho. Lo que trajo la #107 (mergeada el 2026-10-06) no es parte de esta propuesta.

> **Nota (2026-10-09), qué quedó hecho y qué sigue pendiente.**
>
> **Hecho:**
> - `INVALID_PAYLOAD` para los demás campos de Motor: `challenge_type`, `result.status`, `resources`, `resources.coins` (solo en un aprobado de `NORMAL` o `LLM`) y `resources.active_item`, todos juntos y en orden fijo.
> - DTO reducido: el payload se lee como árbol (`ChallengeClosurePayloadReader`) y se valida solo lo que usa Accounting. `ChallengeClosedPayload` se eliminó.
> - Identidad con sus límites: `userId`, `courseId` y `attemptId` son texto de 1 a 36 caracteres. Se aplicó el límite del `attemptId` (`CHAR(36)`) a los tres ids, que es más estricto que los 99 combinados de `userId` y `courseId` de esta propuesta; fuera de eso va al DLT.
> - Auditoría de `subtractLive` y `addLive` mal tipadas (`SUBTRACT_LIVE_NOT_BOOLEAN`, `ADD_LIVE_NOT_BOOLEAN`).
> - Auditoría de un monto positivo en un desaprobado (`COINS_IGNORED_IN_DISAPPROVE`) y en una recuperación (`COINS_IGNORED_IN_LIVES`).
> - El detalle `invalidFields` en la línea de auditoría del rechazo, y un test que verifica que todo motivo de rechazo mide 64 caracteres o menos (Motor lo guarda en `VARCHAR(64)`).
> - Documentación: `CLAUDE.md`, `docs/accounting-modelo.md`, el AsyncAPI (1.7.0) y `audit.md`.
>
> **Pendiente:**
> - Red de contención para `LIVES`, recuperación con vidas distintas de 0 y renombre a `attemptId` en `LIFE_HOLD_RELEASED`: dueño de vidas (Isma).
> - Renombre a `attemptId` en `ITEM_CONSUMED`, auditoría de los ids no reservados y log `CRITICAL` del ítem con 0 cargas: dueño de ítems (Juli). El log de 0 cargas ya está en `develop` (#171).
> - Los comentarios del código que todavía dicen `contratos-kafka` v3.
> - Resuelto: Notifications ya incluye `LIQUIDATION_REJECTED` y `LIQUIDATION_APPLIED` en `contratos-kafka` y remite a nuestro AsyncAPI para los motivos (tpi-notifications#126).
> - Límite conocido: los decimales llegan como `double` por el mapper común, y un monto con más de 15 a 17 dígitos significativos se acepta redondeado. Corregirlo toca el lector del sobre, que es compartido.


**Código:**
- Handler y servicio: publicar `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` y `invalidFields` para los campos de Motor mal formados o ausentes. La parte de `resources` ausente ya está en la #84 (mergeada). Falta lo demás: los otros campos (`result.status`, `challenge_type`, `coins` con más de 2 decimales o fuera de rango, `subtract_live`, `active_item`), validar la identidad (`id_attempt` hasta 36 caracteres, `id_user` más `id_course` hasta 99 combinados) y reducir el DTO a los campos que usa Accounting. Para `challenge_type` y `result.status` hay que leerlos como texto y validarlos después, para que un valor desconocido no impida leer los ids y se pueda rechazar en lugar de ir al DLT. Con tests.
- Monedas: una línea en `accounting.audit` cuando un `DISAPPROVE` trae `coins` mayor que 0 (hoy se ignora sin ningún aviso).
- `subtract_live`: leerlo como nullable (`Boolean`), pasarlo hasta `handleChallengeDisapproved` y dejar una línea en `accounting.audit` en un `DISAPPROVE` cuando viene `false` o ausente, con motivos distintos.

> **Nota (2026-10-09):** `subtractLive` y `addLive` son banderas, no campos que rechazan. Esta propuesta los trataba como campos de tipo booleano obligatorio: un valor mal tipado iba a `INVALID_PAYLOAD`. Quedó superado por la decisión del 2026-10-07 (#134, #145), que vale en `CLAUDE.md` y en `docs/accounting-modelo.md`, 4.b.b.c.b: ninguna de las dos decide nada (la vida de un desaprobado la decide el hold y el escudo, y la de una recuperación la decide `result.status`); nunca van al DLT ni rechazan la liquidación ni cambian su resultado; solo se controlan: si no coinciden con lo que Accounting resolvió, queda una línea de auditoría `CHALLENGE_FLAG_MISMATCH` (result `SUCCESS`, actor `SERVICE`, el motivo en `reason`). Ausente o `null` vale `false`, sin línea. Si llegan con un tipo que no es booleano (texto, número u objeto), se leen como `false`, la liquidación sigue y queda una línea con el motivo `SUBTRACT_LIVE_NOT_BOOLEAN` o `ADD_LIVE_NOT_BOOLEAN`. `subtractLive` y `addLive` no forman parte de `invalidFields`.

- Red de contención solo para `LIVES`: buscar un `CHALLENGE_RECOVERY_CREDIT` del intento en el ledger de vidas antes de acreditar (consulta nueva por `source_reference_id`, del dueño de vidas).
- Renombre a `attemptId` en los eventos de salida, solo en el campo que sale hacia otros servicios (el nombre interno sigue siendo `challengeId` hasta el refactor):
  - `LIQUIDATION_REJECTED`: hecho en la #95.
  - `LIFE_HOLD_RELEASED`: lo hace el dueño de vidas. `LIFE_HOLD_EXPIRED` no se renombra: se elimina con el diseño de tpi-accounting#97.
  - `ITEM_CONSUMED`: lo hace el dueño de ítems.
- Ítems: reemplazar el `WARN` de los ids no reservados por una línea en `accounting.audit` (pendiente). El log `CRITICAL` para el ítem con 0 cargas ya está (#171).
- Vidas (dueño de vidas): la recuperación con `currentLives != 0` se implementó como opción A (2026-10-15): acredita 1 vida truncada al máximo y en el máximo no asienta y audita `LIFE_RECOVERY_AT_MAXIMUM` (`LifeCreditServiceImpl.applyRecoveryCredit`), con el cambio de su test y E2E nuevos.

**Documentación:**
- Modelo: orden de validaciones, texto de `LIFE_HOLD_NOT_FOUND`, `subtract_live` como campo ignorado, versión del sobre (v3 a v5), el motivo `INVALID_PAYLOAD` y el campo `invalidFields`.
- AsyncAPI: el contrato nuevo de `LIQUIDATION_REJECTED`, en el mismo PR que el código.
- Modelo y AsyncAPI: el campo `attemptId` en `LIQUIDATION_REJECTED`, en los eventos de life hold y en `ITEM_CONSUMED`, en el mismo PR que cada cambio de código.
- `CLAUDE.md`: la regla de mal formado, solo para `challenges.events` (ahí queda para el sobre y la identidad; en `market.events` y `accounting.events` no cambia), y la nota sobre `resources` ausente.
- Plan de Flor (F0.5a).
- **Skill `contratos-kafka` (Notifications, copia en `.skill-hub/contratos-kafka.md`): hay que modificarla.** Es la fuente de verdad del contrato de Kafka de toda la plataforma, y hay que pedirle a Notifications que la actualice. Hoy:
  - Para `challenges.events` lista solo `CHALLENGE_COMPLETED`, con un payload (`studentId`, `challengeId`, `score`, `attemptNumber`, `language`) que no coincide con el real de Motor.
  - No menciona `CHALLENGE_ABORTED`.
  - No menciona `LIQUIDATION_REJECTED`.

  Qué tendría que incluir después de esta propuesta: el payload real de Motor (con `id_attempt`, `resources` y `result.status`), `CHALLENGE_ABORTED`, y `LIQUIDATION_REJECTED` con todos sus motivos (incluidos `INVALID_PAYLOAD` y el campo `invalidFields`) y con el id del intento como `attemptId`.

**Pedidos a otros equipos:**
- **Issue a Motor para que consuma `LIQUIDATION_REJECTED`.** Hecho: Motor ya escucha `accounting.events` y consume `LIQUIDATION_REJECTED` y `LIQUIDATION_APPLIED` (tpi-engine-challenge#74, #123 y su PR #129). Lo que se pidió, y lo que sigue abierto:
  - Hecho: que consuma `LIQUIDATION_REJECTED` y use el `attemptId` y el motivo para ubicar el intento.
  - Hecho para `resources`: que acepte el motivo nuevo `INVALID_PAYLOAD` y el campo `invalidFields`.
  - Abierto (Motor aclara que todavía no hay un flujo de reparación): que, para corregir un resultado rechazado, lo reenvíe con un `eventId` nuevo: el del evento rechazado ya quedó registrado y se descartaría.

---

## 6. Nota: por qué no alcanza con el DLT para avisarle a Motor

Esta propuesta le avisa a Motor con un evento (`LIQUIDATION_REJECTED` con `INVALID_PAYLOAD`) cuando algún campo suyo viene mal, en lugar de mandar el mensaje al Dead Letter Topic (DLT). Esta nota explica por qué.

**Qué hace el DLT hoy.** Un mensaje mal formado o que agotó los reintentos termina en `challenges.events.DLT` (el nombre del tópico original más `.DLT`). El mensaje queda guardado ahí, con su clave y su valor originales. El manejador (`KafkaMessagingConfig.kafkaErrorHandler`) usa `DeadLetterPublishingRecoverer` sin personalizar los encabezados, así que valen los de Spring Kafka por defecto, que incluyen la excepción y el tópico, la partición y el offset de origen. Es un destino interno: Motor no lo recibe ni se entera de que el mensaje está ahí.

Los reintentos son 3 intentos con 2 s fijos. Un mensaje mal formado (`MalformedInboundEventException`) no se reintenta y va directo al DLT.

**Qué hay y qué falta para que el DLT sirva como aviso.** Según el código y la documentación de mensajería (#98 y #99):
- **Hay** una métrica, `accounting_messaging_dlt_total` (con los tags `topic` y `reason`: `malformed` o `retries_exhausted`), y un procedimiento documentado para mirar el DLT sin tocar los offsets del grupo de Accounting. La consulta y la alerta están descritas en el handoff de mensajería.
- **El DLT es del tópico, no nuestro:** `challenges.events.DLT` también recibe mensajes de otros consumidores (hoy tiene uno de Roadmap), y lo de Accounting se reconoce por el header `kafka_dlt-original-consumer-group`.
- **Falta** un responsable que lo revise y decida qué hacer: error de Motor, error nuestro o falla pasajera.
- **Falta** una herramienta de reproceso. Hoy se corrige y se reenvía a mano: si el mensaje llegó mal formado, lo reenvía quien lo produjo con un `eventId` nuevo; si fue un fallo técnico, se vuelve a publicar el mismo mensaje una vez arreglada la causa.
- No hay un consumidor del DLT que avise a Motor (`src/main` no tiene ninguno).

Para usarlo como canal hacia Motor haría falta trabajo, manual o automático:
- **Manual:** una persona lee el DLT, ve que el error es de Motor y se lo avisa por el canal que tengan. Es lo más barato, pero depende de que alguien lo mire y no deja un aviso estructurado.
- **Automático:** un consumidor del DLT que detecte los mensajes mal formados (y no los fallos técnicos nuestros, que no son de Motor) y publique un aviso para Motor. Necesita un canal acordado con Motor, o sea un contrato nuevo, tan grande como el motivo `INVALID_PAYLOAD`, pero más indirecto y con demora: el aviso saldría recién después de agotar el procesamiento.

**Por qué preferimos el evento directo.**
- Reutiliza el mecanismo que ya existe para los demás rechazos (`LIQUIDATION_REJECTED`) y el contrato necesita solo un motivo y un campo nuevos.
- Es inmediato y estructurado: Motor recibe el motivo y los campos que fallaron (`invalidFields`).
- Es coherente con lo que ya hacemos con `resources` ausente, monto inválido, cuenta inexistente o inactiva y hold inexistente o en estado inválido.

**Lo que queda para el DLT.** Los mensajes cuya identidad no se puede leer (sobre roto, ids vacíos, `id_attempt` de más de 36 caracteres o `id_user` más `id_course` de más de 99), porque no hay a quién ni cómo responder, y los fallos técnicos que agotan los reintentos. Para esos sigue haciendo falta un dueño y una herramienta de reproceso, además de la alerta que ya tiene su consulta documentada.

**Condición.** Todo esto sirve porque Motor consume `LIQUIDATION_REJECTED` (confirmado por escrito en tpi-engine-challenge#74; lo consume desde el 2026-10-06). Falta acordar con ellos los motivos nuevos más allá de `resources` (sección 4).
