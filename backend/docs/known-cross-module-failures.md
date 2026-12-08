# Escenarios del ciclo de desafíos que fallan por lógica de otro módulo

Catálogo de lo que pasa en Accounting cuando el problema no es nuestro: un dato que llega mal
de otro módulo, una decisión que sigue abierta con otro equipo o una dependencia que todavía no
cambió. Cada ficha dice cómo reproducirlo, qué se espera que pase y quién tiene que actuar.

Alcance: solo el ciclo de desafíos (reserva, cierre, anulación y liquidación). Las fuentes de la
verdad son `CLAUDE.md` y [accounting-modelo.md](accounting-modelo.md) (4.b.b.b y 4.b.b.c), que la
corrección del contrato de Motor (PR #184, mergeada el 2026-10-11) dejó alineadas con lo que Motor
publica; si algo cambia allá, se corrige acá.

Qué está acordado y con quién (cada ficha dice lo que falta):

- **Con Motor:** `LIQUIDATION_APPLIED`, `ATTEMPT_ALREADY_SETTLED` (también para desaprobados), la
  regla del escudo y el LLM sin vida en juego
  ([tpi-engine-challenge#123](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/123),
  cerrado el 2026-10-09). Motor consume `LIQUIDATION_APPLIED` desde su PR #129 (2026-10-09) y manda
  `life_at_stake` desde su PR #100 (2026-10-06). `LIQUIDATION_REJECTED` con `INVALID_PAYLOAD` e
  `invalidFields` está acordado solo para `resources`
  ([tpi-engine-challenge#74](https://github.com/2026-P4-BE/tpi-engine-challenge/issues/74), cerrado
  el 2026-10-06): la extensión a `challenge_type`, `result.status`, `resources.coins` y
  `resources.active_item` no está acordada.
- **Con Notifications, que mantiene `contratos-kafka`:** que liste los eventos de Accounting y
  remita a nuestro AsyncAPI para los motivos
  ([tpi-notifications#126](https://github.com/2026-P4-BE/tpi-notifications/issues/126), cerrado el
  2026-10-09). Los valores de `invalidFields` figuran solo en nuestro AsyncAPI.
- **Con Motor, sin acuerdo escrito:** los motivos de la reserva `CHALLENGE_ALREADY_RESOLVED`,
  `RESERVATION_IN_PROGRESS` e `INVALID_REQUEST`, y los nombres de `item_filter`. Motor los usa según
  su código y su doc de integración (`develop` `895ae75`, leído el 2026-10-15).
- **Nuevo, sin avisar todavía:** el motivo `ATTEMPT_ALREADY_ABORTED` (2026-10-14) y que
  `LIQUIDATION_REJECTED` también salga por una anulación: se le avisa a Motor y a Notifications
  al mergear.

## Cómo leer las fichas

- **Nombres de campo:** van como en el código (camelCase). En el cable de Kafka son snake_case
  (`challenge_type`, `active_item`, `invalid_fields`) y la identidad de Motor llega como `id_user`,
  `id_course` e `id_attempt`.
- **Reproducción:** cómo provocar el caso. Se indica el test que ya lo ejecuta, cuando existe. Los
  mensajes de Motor de los tests salen de `src/test/resources/challenges/motor/` (su README dice el
  commit).
- **Resultado esperado:** lo que hace Accounting hoy (o lo que debería hacer, si el estado dice
  "abierto").
- **Responsable:** el módulo que tiene que corregir o decidir. Lo que se resuelve de nuestro lado
  figura como Accounting.
- **Estado:** `Implementado` (funciona y está probado en Accounting; lo que falta acordar con otro
  equipo se dice en la ficha), `Abierto` (sin resolver) o `Asumido` (riesgo aceptado por decisión
  del equipo).

## Resumen

| # | Escenario | Resultado en Accounting | Responsable | Estado |
| --- | --- | --- | --- | --- |
| 1 | Campo de Motor faltante o mal formado | `LIQUIDATION_REJECTED` `INVALID_PAYLOAD` + `invalidFields` | Motor | Implementado |
| 2 | Identidad rota o payload que no es un objeto | Dead Letter Topic (DLT), sin reintentos | Motor | Implementado |
| 3 | Aprobado con `coins` en `0` o ausente | `NORMAL` con `0`: se liquida sin acreditar; `NORMAL` ausente, `null` o negativo: `LIQUIDATION_REJECTED` `INVALID_COINS_AWARDED`; LLM: se liquida sin acreditar, con cualquier monto | Motor | `NORMAL` con `0` aceptado desde 2026-10-15; LLM aprobado aceptado con cualquier monto desde 2026-10-13 |
| 4 | Cierre repetido con otro `eventId` | `LIQUIDATION_REJECTED` `ATTEMPT_ALREADY_SETTLED`, para todos los tipos (registro `challenge_settlements`) | Motor | Implementado |
| 5 | Cierre o anulación después de un `CHALLENGE_ABORTED` | `LIQUIDATION_REJECTED` `ATTEMPT_ALREADY_ABORTED`, con y sin hold | Motor | Implementado |
| 6 | Banderas o `coins` incoherentes | Auditoría `CHALLENGE_FLAG_MISMATCH` | Motor | Implementado |
| 7 | LLM con vida en juego | No descuenta; `CHALLENGE_FLAG_MISMATCH` | Motor | Implementado |
| 8 | Escudo listado que no corresponde | No se gasta; vuelve a su fila | Motor | Implementado |
| 9 | Escudo reservado y no listado | `CHALLENGE_FAILED`, la vida se pierde | Motor | Implementado |
| 10 | Cierre o anulación de cuenta inexistente o inactiva | `LIQUIDATION_REJECTED` `ACCOUNT_NOT_FOUND` / `ACCOUNT_INACTIVE` | Cursos / Motor | Implementado |
| 11 | Intento nunca reservado o de otro alumno | Se liquida | Motor | Asumido |
| 12 | Reserva sin `life_at_stake` | 400 `INVALID_REQUEST`, nada se reserva | Motor | Implementado |
| 13 | Motor nunca cierra un intento con hold | Vida e ítems quedan reservados; `StaleReservationReleaseJob` los libera cuando se prenda | Motor | Asumido (mitigación apagada) |
| 14 | Reintento de la reserva sin hold sobre un intento resuelto | Se rechaza con 409 `CHALLENGE_ALREADY_RESOLVED` | Accounting | Implementado (2026-10-15, PR 2 de 3, #249); límite: sin backfill |

## Fichas

### 1. Campo de Motor faltante o mal formado en un `CHALLENGE_COMPLETED`

- **Reproducción:** publicar en `challenges.events` un `CHALLENGE_COMPLETED` con identidad válida y
  alguno de estos campos mal: `challengeType` ausente o distinto de `NORMAL`/`LLM`/`LIVES`;
  `result` que no es un objeto o `status` distinto de `APPROVED`/`DISAPPROVE`; `resources`
  ausente, `null` o que no es un objeto (en `NORMAL` y `LLM`); `resources.coins` que no es un
  número, con más de 2 decimales o que pasa de 9999999999.99 (solo en un aprobado);
  `resources.active_item` que no es un array o con un elemento que no es un UUID. Tests:
  `ChallengeClosurePayloadReaderTest` (`allTheInvalidFieldsAreCollected...`, `aBadActiveItemIsInvalid`),
  `ChallengeEventsInboundHandlerTest` (`completedOfNormalOrLlmWithoutResourcesIsRejectedAsInvalidPayload`,
  `unknownStatusIsRejected`, `nonUuidActiveItemIsRejected`) y
  `ChallengeSettlementRejectionsMySqlIntegrationTest`
  (`aNormalAttemptWithoutResourcesIsRejectedAsInvalidPayloadAndChangesNothing`).
- **Resultado esperado:** no se toca la base. Sale `LIQUIDATION_REJECTED` con motivo
  `INVALID_PAYLOAD` e `invalidFields` con los nombres de **todos** los campos inválidos juntos (sin
  repetir, en orden fijo, solo nombres y nunca valores). Sin reintentos ni DLT. Se revisa antes que
  la cuenta: con la cuenta inexistente o inactiva sigue saliendo `INVALID_PAYLOAD`. El hold de vida
  queda `PENDING` y los ítems `RESERVED`, y Motor hoy no reenvía ni repara (ficha 13).
- **Responsable:** Motor corrige el payload que manda. Motor consume `LIQUIDATION_REJECTED` y guarda
  `reason` e `invalidFields` (tabla `attempt_liquidation_rejection`, visible en su historial). El
  `reason` se guarda en `VARCHAR(64)`: todo motivo nuevo tiene que tener 64 caracteres o menos
  (`LiquidationRejectionReasonsLengthTest`).
- **Estado:** Implementado. Con Motor solo está acordado `resources`; el resto de los nombres de
  `invalidFields` está sin acordar (ver el encabezado).

### 2. Identidad rota o payload que no es un objeto

- **Reproducción:** publicar un `CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED` con el sobre roto
  (`event_id` ausente o que no es un UUID, `event_version` distinto del entero 1, `producer` vacío,
  `payload` que no es un objeto), o con `id_user`, `id_course` o `id_attempt` ausente, que no es
  texto, vacío o de más de 36 caracteres, o con los campos en camelCase (llega sin identidad,
  porque Accounting lee solo snake_case). Tests: `ChallengeEventsInboundHandlerTest`
  (`aClosureInCamelCaseIsMalformed`, `missingIdsAreMalformed`,
  `completedWithAPayloadThatIsNotAnObjectIsMalformed`), `ChallengeClosurePayloadReaderTest`
  (`aPayloadWithoutIdentityIsMalformed`, `aBrokenIdentityWinsOverInvalidFields`) y
  `ChallengeRejectionsKafkaMySqlIntegrationTest` (`anEnvelopeWithoutEventIdGoesStraightToTheDlt`,
  `aPayloadWithoutAttemptIdGoesStraightToTheDlt`) contra un broker real.
- **Resultado esperado:** `MalformedInboundEventException`, directo a `challenges.events.DLT`, sin
  reintentos y sin tocar la base: sin identidad no hay a quién responder. La identidad se revisa
  antes que los campos de Motor, así que gana a la ficha 1. Una `CHALLENGE_ABORTED` solo necesita la
  identidad.
- **Responsable:** Motor corrige y reenvía con un `eventId` nuevo. Falta definir quién revisa el
  DLT ([manejo-errores-eventos-challenges.md](propuestas/manejo-errores-eventos-challenges.md)).
- **Estado:** Implementado; el responsable de revisar el DLT está abierto.

### 3. Aprobado con `resources.coins` en `0` o ausente

- **Reproducción:** `CHALLENGE_COMPLETED` aprobado con `resources.coins` en `0` o sin el campo.
  Tests: `ChallengeSettlementRejectionsMySqlIntegrationTest` (rechazo `INVALID_COINS_AWARDED` y
  el `NORMAL` con `0`, con y sin vida en juego, y su segundo cierre) y
  `ChallengeResolutionServiceImplTest`. El LLM aprobado (con `0`, sin `coins` o con un monto) se prueba en
  `ChallengeFlowEndToEndMySqlIntegrationTest` (con y sin hold de vida), y su cierre repetido en
  `ChallengeSettlementRejectionsMySqlIntegrationTest`, que lo rechaza con `ATTEMPT_ALREADY_SETTLED`
  aunque no haya dejado ningún rastro (lo decide `challenge_settlements`, ficha 4).
- **Resultado esperado:** en un `NORMAL` con `coins = 0` exacto (decisión de Flor, 2026-10-15:
  Motor deja configurar 0 monedas, `SettingsValidation.java:59`, `develop` e95adac), se liquida sin
  acreditar, como un LLM: sin asiento ni `BALANCE_CREDITED`, con la vida con hold, el escudo y los
  ítems resueltos como siempre, y sale `LIQUIDATION_APPLIED`. Sin `coins` (ausente o `null`) o
  con un monto negativo, `LIQUIDATION_REJECTED` con `INVALID_COINS_AWARDED`: no se acredita nada
  ni se consume vida o ítems; el hold y los ítems quedan como estaban. Sin reintentos ni DLT. Un
  monto presente que no es un número válido es otro caso: es
  `INVALID_PAYLOAD` con `resources.coins` (ficha 1), también en un LLM. **Excepción, un LLM
  aprobado (decisión 2026-10-13):** según Motor
  ([issue #218](https://github.com/2026-P4-BE/tpi-accounting/issues/218), sección 3.3) un LLM
  otorga solo XP y nunca monedas, así que lo publica con `coins = 0` (es lo que informa Motor,
  no un contrato firmado). Nunca acredita, sea cual sea el monto: se liquida sin asiento de
  monedas ni `BALANCE_CREDITED`, con la vida con hold, el escudo y los ítems resueltos como
  siempre, y sale `LIQUIDATION_APPLIED`. Con un monto distinto de `0`, positivo o negativo,
  además queda una línea de auditoría `COINS_IGNORED_IN_LLM` con el monto.
- **Responsable:** Motor (decide cuántas monedas da el desafío). Confirmado por todo el equipo en
  la Planning del 2026-09-30; la excepción del LLM la decidió Flor el 2026-10-13.
- **Estado:** Implementado para `NORMAL`; LLM aprobado aceptado con cualquier monto desde 2026-10-13.

### 4. Cierre repetido del mismo intento con otro `eventId`

- **Reproducción:** enviar dos cierres del mismo intento con `eventId` distintos, cuando el primero
  fue un `CHALLENGE_COMPLETED`: otro `CHALLENGE_COMPLETED` (de `NORMAL`, `LLM` o `LIVES`, aprobado
  o desaprobado, con o sin hold) o un `CHALLENGE_ABORTED`. Tests:
  `ChallengeSettlementRejectionsMySqlIntegrationTest`
  (`aSecondCompletedEventForAnAlreadySettledAttempt...`,
  `aSecondCompletedEventForAnAttemptWithoutAHold...`, `aSecondDisapprovedEvent...`,
  `aSecondApprovedLlmEvent...`, `anAbortedEventForAnAlreadySettledAttemptIsRejectedAsAlreadySettled`),
  `LivesCycleEndToEndMySqlIntegrationTest` (`aSecondRecoveryOfTheSameAttempt...`,
  `aReplayedRecoveryAfterLosingTheLifeAgain...`, `anApprovedRecoveryAfterADisapprovedOne...`),
  `ChallengeFlowEndToEndMySqlIntegrationTest.anotherEventIdOfADisapprovedAttemptWithShield...` y,
  con los dos cierres al mismo tiempo,
  `ChallengeSettlementAtomicityMySqlIntegrationTest.twoClosuresOfTheSameAttemptWithDifferentEventIds...`.
- **Resultado esperado:** el segundo se rechaza con `ATTEMPT_ALREADY_SETTLED` y no cambia nada (ni
  segundo crédito de monedas, ni segunda vida, ni una anulación tardía que libere algo). Mismo
  `eventId`: se descarta sin rechazo. Desde 2026-10-14 lo decide la tabla `challenge_settlements`:
  una fila por cuenta e intento por cada cierre procesado sin rechazo, escrita en la transacción
  del cierre. Antes se deducía del hold o de un ítem `CONSUMED`, y un intento sin ningún rastro (un
  desaprobado sin hold ni ítems, un LLM aprobado) o un `LIVES` se procesaban de nuevo.
- **Límite conocido:** no hay backfill: un intento cerrado antes de la tabla no tiene fila, y para
  él quedan solo las defensas de respaldo (la guarda de monedas y el estado del hold).
- **Responsable:** Motor (no debería reenviar un cierre ya enviado). Motor lo cubre también para
  desaprobados y lo guarda como rechazo con ese `reason`.
- **Estado:** Implementado.

### 5. Cierre o anulación después de un `CHALLENGE_ABORTED`

- **Reproducción:** enviar `CHALLENGE_ABORTED` y después, con otro `eventId`, un
  `CHALLENGE_COMPLETED` u otro `CHALLENGE_ABORTED` del mismo intento, con o sin hold. Tests:
  `ChallengeSettlementRejectionsMySqlIntegrationTest`
  (`aCompletedEventAfterAnAbortWithAHoldIsRejectedAsAlreadyAborted`,
  `anApprovedEventAfterAnAbortWithoutAHoldIsRejectedAsAlreadyAbortedAndCreditsNothing`,
  `aSecondAbortedEventWithAnotherEventIdIsRejectedAsAlreadyAbortedAndReleasesOnlyOnce`).
- **Resultado esperado:** `LIQUIDATION_REJECTED` con `ATTEMPT_ALREADY_ABORTED` (2026-10-14). No se
  acredita nada ni se descuenta una vida, y los ítems quedan como los dejó la anulación. Lo decide
  `challenge_settlements` antes de mirar el hold. Antes, con hold salía `LIFE_HOLD_INVALID_STATE`, y
  **sin hold el aprobado acreditaba las monedas**, porque nada recordaba la anulación; una segunda
  anulación respondía `LIQUIDATION_APPLIED`.
- **Responsable:** Motor (cerró el mismo intento de dos maneras, o dos veces).
- **Estado:** Implementado.

### 6. Banderas o `coins` que no coinciden con lo resuelto

- **Reproducción:** `CHALLENGE_COMPLETED` cuyo `subtractLive`/`addLive` contradice el resultado (por
  ejemplo `subtractLive = true` en un aprobado), que llegan con un tipo que no es booleano, o con un
  `coins` positivo en un desaprobado o en `LIVES`. Tests: `ChallengeResolutionServiceImplTest`
  (`captureFlagAudit`, `assertFlagMismatch`), `ChallengeAttemptSettlerAuditTest`
  (`anUnreadableFlagIsAuditedAndTheSettlementGoesOn`, `aDisapprovedAttemptWithCoinsAuditsTheIgnoredAmount`)
  y `ChallengeIgnoredDataAuditMySqlIntegrationTest`.
- **Resultado esperado:** una línea de auditoría `CHALLENGE_FLAG_MISMATCH` con el motivo en
  `reason`. Nunca un rechazo ni DLT, y no cambia el resultado: la recuperación de vida la decide
  `result.status`. Una bandera ausente o `null` vale `false` y no deja una línea `_NOT_BOOLEAN`,
  pero puede dejar la de otro motivo si ese `false` no coincide con lo resuelto. Los motivos de
  bandera son `SUBTRACT_LIVE_TRUE_IN_APPROVED`, `SUBTRACT_LIVE_TRUE_WITH_SHIELD` y
  `SUBTRACT_LIVE_NOT_TRUE_WITHOUT_SHIELD` (un desaprobado con hold, según haya o no escudo),
  `ADD_LIVE_TRUE_IN_NORMAL_ATTEMPT`, `ADD_LIVE_FALSE_IN_APPROVED_RECOVERY` y
  `ADD_LIVE_TRUE_IN_DISAPPROVED_RECOVERY`. Por ejemplo, `subtractLive` ausente en un desaprobado con
  hold y sin escudo deja `SUBTRACT_LIVE_NOT_TRUE_WITHOUT_SHIELD`, y `addLive` ausente en una
  recuperación aprobada deja `ADD_LIVE_FALSE_IN_APPROVED_RECOVERY`. Una bandera que no es booleana
  se lee como `false` y deja `SUBTRACT_LIVE_NOT_BOOLEAN` o `ADD_LIVE_NOT_BOOLEAN`. Un monto positivo
  en un desaprobado o en `LIVES` nunca se acredita y deja `COINS_IGNORED_IN_DISAPPROVE` o
  `COINS_IGNORED_IN_LIVES` con el monto en el detalle `coins` (`0`, ausente o ilegible no dejan
  nada). Una `CHALLENGE_ABORTED` no audita banderas ni montos.
- **Responsable:** Motor (es un error suyo y es un dato que se le puede mostrar). Hoy Motor manda
  `subtractLive` solo con vida en juego: queda como control de auditoría.
- **Estado:** Implementado.

### 7. LLM con vida en juego

- **Reproducción:** `CHALLENGE_COMPLETED` con `challengeType = LLM` sobre un intento que tiene hold.
  Tests: `ChallengeFlowEndToEndMySqlIntegrationTest.aDisapprovedLlmWithAHoldKeepsTheLifeAndDoesNotSpendTheShield`
  y `ChallengeResolutionServiceImplTest`.
- **Resultado esperado:** no se descuenta la vida; el hold se libera con `CHALLENGE_APPROVED`, el
  escudo listado no se gasta y queda `CHALLENGE_FLAG_MISMATCH` con `LLM_WITH_LIFE_AT_STAKE`.
- **Responsable:** Motor. Manda siempre `lifeAtStake = false` para un LLM; esto no debería llegar.
- **Estado:** Implementado.

### 8. Escudo listado en `activeItem` que no corresponde

- **Reproducción:** cierre con el escudo en `activeItem` en un aprobado con hold, o en un aprobado
  o desaprobado sin hold. Tests: `ChallengeFlowEndToEndMySqlIntegrationTest`
  (`anApprovedAttemptWithShieldDoesNotSpendItAndStillCreditsTheCoins`,
  `aDisapprovedAttemptWithoutALifeAtStakeDoesNotSpendTheShieldMotorListed`,
  `anApprovedAttemptWithoutALifeAtStakeDoesNotSpendTheShieldButCreditsTheCoins`).
- **Resultado esperado:** el escudo no se gasta y vuelve a su fila con las cargas intactas.
  Queda `SHIELD_KEPT_ATTEMPT_APPROVED` (aprobado con hold) o `SHIELD_KEPT_NO_LIFE_AT_STAKE` (sin
  hold). Las monedas se acreditan igual.
- **Responsable:** Motor (`activeItem` es lo que él informa). Desde la #148, entre los listados, un boost
  `CONSUME_ON_PASS_ONLY` no se gasta en un desaprobado: la regla de consumo la aplica Accounting.
  Hoy este es el camino normal y no un error de Motor: lista en `activeItem` todos los ítems que
  Accounting le devolvió en la reserva (`AttemptOpeningTransactions.applyReservedItems` y
  `AttemptClosureEventAssembler`, `develop` `3a9bd7a`, 2026-10-14), escudos incluidos, y el escudo
  solo se gasta en un desaprobado con hold.
- **Estado:** Implementado.

### 9. Escudo reservado pero no listado en un desaprobado con hold

- **Reproducción:** desaprobado con hold, escudo `RESERVED` y `activeItem` sin el escudo. Test:
  `ChallengeFlowEndToEndMySqlIntegrationTest.aDisapprovedAttemptWithAShieldReservedButNotListedLosesTheLifeAndKeepsTheShield`.
- **Resultado esperado:** la liquidación se resuelve como `CHALLENGE_FAILED` (es el nombre interno
  de `LifeResolution`): la vida se pierde y el escudo vuelve a su fila. Lo que se observa es un
  asiento `CHALLENGE_DEDUCT` en `lives_ledgers`, el evento `LIFE_DEBITED` y `LIQUIDATION_APPLIED`.
- **Responsable:** Motor (no informó el escudo). El error sería de Motor, no de Accounting, pero
  hoy no lo produce: lista en `activeItem` todos los ítems reservados (ficha 8). Queda como defensa
  de Accounting, por si Motor cambia.
- **Estado:** Implementado.

### 10. Cierre o anulación sobre una cuenta inexistente o inactiva

- **Reproducción:** `CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED` de un alumno sin cuenta o con la
  cuenta dada de baja. Tests: `ChallengeSettlementRejectionsMySqlIntegrationTest`
  (`anUnknownAccountIsRejectedAsAccountNotFound`,
  `aDisapprovedAttemptOfAnInactiveAccountIsRejectedAsAccountInactive`,
  `aDisapprovedRecoveryChallengeOfAnInactiveAccountIsRejectedAsAccountInactive`,
  `anAbortedEventOfAnUnknownAccountIsRejectedAsAccountNotFound`,
  `anAbortedEventOfAnInactiveAccountIsRejectedAndReleasesNothing`) y
  `ChallengeRejectionsKafkaMySqlIntegrationTest` contra un broker real.
- **Resultado esperado:** se revierte la transacción del intento y sale `LIQUIDATION_REJECTED`
  con `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE` (`correlationId` = `eventId` del cierre), sin
  reintentos ni DLT. Un `INVALID_PAYLOAD` se informa antes que esto.
- **Responsable:** Cursos si el alta o la baja de la matrícula no llegó o llegó fuera de orden
  (ver `account-closeout.md`); Motor, que cerró un intento de una cuenta que ya no existe.
  Motor ya consume `LIQUIDATION_REJECTED`.
- **Estado:** Implementado.

### 11. Intento nunca reservado, o de otro alumno

- **Reproducción:** `CHALLENGE_COMPLETED` con un `attemptId` que nunca pasó por la reserva, o con un
  `userId` equivocado, sobre una cuenta activa. Test:
  `ChallengeSettlementRejectionsMySqlIntegrationTest.anApprovedAttemptThatWasNeverReservedIsSettledWithoutALifeAndNotRejected`.
- **Resultado esperado:** se liquida como un intento sin hold (monedas e ítems sí, vida no). Ya
  no existe `LIFE_HOLD_NOT_FOUND` en la liquidación.
- **Responsable:** Motor. Es un costo asumido: se perdió esa señal de error. Decidido el 2026-10-17 (R10,
  decisión de Flor): lo valida Motor y Accounting confía en ellos. Criterio de equipo: no proyectar
  los intentos de Motor en Accounting.
- **Estado:** Asumido.

### 12. Reserva sin `life_at_stake`

- **Reproducción:** `POST .../challenge-reservations` sin `lifeAtStake`, o con un valor que no es
  booleano. Tests: `ChallengeReservationControllerTest` (`aMissingLifeAtStakeIs400`,
  `aLifeAtStakeThatIsNotABooleanIs400`) y `ChallengeReservationEndpointMySqlIntegrationTest`
  (`aMissingLifeAtStakeIs400AndNothingIsReserved`, `aLifeAtStakeThatIsNotABooleanIs400`).
- **Resultado esperado:** 400 con `INVALID_REQUEST`, sin reservar nada. No hay valor por defecto.
- **Responsable:** Motor. Su `ChallengeReservationRequest` ya manda `life_at_stake` y no
  `ttl_seconds` (`tpi-engine-challenge#100`); en Accounting entró con la #107 (2026-10-06). El caso
  solo vuelve a aparecer si Motor deja de mandar el campo.
- **Estado:** Implementado.

### 13. Motor nunca cierra un intento con hold

- **Reproducción:** reservar con `lifeAtStake = true` y no enviar nunca `CHALLENGE_COMPLETED` ni
  `CHALLENGE_ABORTED`. No tiene test: el caso es la ausencia de un evento, y no hay nada que
  ejecutar.
- **Resultado esperado:** el `life_hold` queda `PENDING` y los ítems `RESERVED` indefinidamente,
  hasta que llegue el cierre de Motor o la baja de la cuenta (`ACCOUNT_DEACTIVATED`), que también
  libera el hold. También queda así tras cualquier `LIQUIDATION_REJECTED` (por ejemplo, ficha 1):
  Motor no reenvía ni tiene flujo de reparación (`docs/ACCOUNTING-REJECTION-PERSISTENCE.md` de
  Motor, `develop` `c7b46ab`). Accounting no tiene TTL propio.
- **Red de seguridad (apagada):** `StaleReservationReleaseJob` (`app.challenges.stale-reservations.enabled`,
  06:00 UTC). No es un TTL: pasadas 24 h (`min-age`) le pregunta a Motor si el intento terminó
  (`engine-challenge.attempt.status.read`, tpi-engine-challenge#433) y libera con
  `STALE_RESERVATION` solo si Motor dice que no existe o que cerró hace más de `closed-margin`.
  Está apagado hasta que el scope figure en `tpi-system-compose` y el endpoint de Motor esté
  desplegado (`application.properties`, `docs/app_doc/feature-flags.md`). Tests:
  `StaleReservationReleaseJobTest` y `StaleReservationReleaseMySqlIntegrationTest`.
- **Responsable:** Motor (debe cerrar o anular todo intento abierto). Riesgo asumido mientras el
  job siga apagado; propuestas en `accounting-modelo.md` 4.b.b.b.
- **Estado:** Asumido; mitigación implementada y apagada.

### 14. Reintento de la reserva sin hold sobre un intento ya resuelto

- **Reproducción:** reservar con `lifeAtStake = false`, cerrar el intento y repetir el `POST` de
  reserva del mismo `challengeId`. Antes de la #249, sin hold la reserva no consultaba ningún registro
  que lo marcara como resuelto.
- **Resultado esperado hoy:** 409 `CHALLENGE_ALREADY_RESOLVED`, con o sin hold, si el intento tiene un
  cierre registrado (liquidación o anulación). Sin hold lo fijan
  `ChallengeReservationEndpointMySqlIntegrationTest.reservingASettledAttemptWithoutAHoldIs409AndReservesNothing`
  y `reservingAnAbortedAttemptWithoutAHoldIs409AndReservesNothing`; con hold,
  `reservingAnAttemptThatWasAlreadySettledIs409AndChangesNothing` fija el resultado (el estado del hold da el
  mismo motivo). Los cierres repetidos los rechaza `challenge_settlements` desde 2026-10-14 (fichas 4 y 5).
- **Límite conocido:** no hay backfill. Un intento cerrado antes de la tabla no tiene fila: con hold lo
  rechaza el estado del hold, sin hold se vuelve a aceptar
  (`anAttemptClosedBeforeTheRegistryExistedIsStillReservedAgain`).
- **Solución:** la reserva consulta `challenge_settlements` (`requireNotClosed`), con la cuenta
  bloqueada y antes de mirar el hold, y rechaza un intento que ya tiene un cierre. Reemplazó a la
  propuesta anterior de una tabla de transiciones de ítems en inventario (R5).
- **Responsable:** Accounting. Motor no debería reintentar la reserva de un intento cerrado.
- **Estado:** Implementado (2026-10-15, PR 2 de 3, #249), salvo el límite de arriba.
