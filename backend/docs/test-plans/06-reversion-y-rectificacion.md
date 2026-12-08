# 06 — Reversión (`CHALLENGE_REVERSED`) y rectificación (`CHALLENGE_RESULT_RECTIFIED`)

## Alcance

Dos correcciones de un intento ya liquidado que llegan de Motor por `challenges.events`
(detalle: `accounting-modelo.md` 4.b.b.f y 4.b.b.g).

- **Reversión** (`ChallengeAttemptReverser`): monedas (`COINS_REVERSAL` por asiento), vida
  (`LIFE_REVERSAL`, truncada en el máximo; `total_lives_lost -1`) e ítems (`CHARGE_RESTORED`, sin evento),
  todo junto en READ COMMITTED. Responde `LIQUIDATION_REVERSED` / `LIQUIDATION_REVERSAL_REJECTED`.
- **Rectificación** (`ChallengeResultRectifier` + `ChallengeLifeShieldAdjuster`): actúa solo si el
  veredicto cambia respecto del aplicado; orden monedas → vida/escudo → cargas. Responde
  `LIQUIDATION_ADJUSTED` (`coins_delta`, `coins_total`, `life_delta`) / `LIQUIDATION_ADJUSTMENT_REJECTED`.

## Cobertura existente

`ChallengeReversalMySqlIntegrationTest`, `ChallengeRectificationMySqlIntegrationTest`,
`ChallengeRectificationLivesMySqlIntegrationTest`, `CoinsLedgerReversalIntegrationTest`. **Ninguno pasa
por un broker real** (el AsyncAPI los marca `handler-only`): es el hueco P0 de este archivo.

## Datos base

`S1/C1`, `max_lives=3`. Cierres previos armados por el flujo real (no insertando filas a mano), para
que `challenge_settlements`, ledgers y transiciones sean los auténticos:
- `A_OK`: NORMAL aprobado 50, con hold, escudo `E` reservado (2 cargas) no gastado.
- `A_KO`: NORMAL desaprobado con hold, sin escudo → `CHALLENGE_DEDUCT`.
- `A_SH`: NORMAL desaprobado con hold y escudo listado → carga gastada.
- `A_LV`: LIVES aprobado con asiento; `A_LV_MAX`: LIVES aprobado en el máximo (sin asiento).
- `A_LLM`: LLM aprobado.
- `A_ABT`: anulado.

## Reversión

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| REV-01 | **INT-K** | `A_OK` | `CHALLENGE_REVERSED` coincidente, `reason` 20 chars, `PROFESSOR` | `COINS_REVERSAL -50` con `reversion_of_id`; `MOVEMENT_REVERSED`; `LIQUIDATION_REVERSED` leído del tópico con `correlation_id` y key `student_id:course_id`; métrica `result=reversed` | P0 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| REV-02 | INT | `A_KO`, `current_lives=1` | Revertir | `LIFE_REVERSAL +1`; `total_lives_lost -1`; `LIFE_MOVEMENT_REVERSED` con `never_lost_a_life` correcto | P0 | ✅ |
| REV-03 | INT | `A_KO`, `current_lives=3` (máximo) | Revertir | Asiento `LIFE_REVERSAL` cantidad **0**; `total_lives_lost -1` igual | P0 | ✅ |
| REV-04 | INT | `A_SH` (escudo `CONSUMED`) | Revertir | Fila `CHARGE_RESTORED` `charge_spent=0`; ítem → `AVAILABLE`, `consumed_challenge_id=null`; **sin** evento | P0 | ✅ |
| REV-05 | INT | `A_SH` con escudo luego `REVOKED` | Revertir | La carga no vuelve; monedas y vida sí | P1 | ✅ `aRevokedItemDoesNotGetItsChargeBackButTheCoinsDo` |
| REV-06 | INT | `A_LV` | Revertir | Quita 1 vida entera | P0 | ✅ |
| REV-07 | INT | `A_LV`, `current_lives = reserved_lives` | Revertir | `REVERSAL_BLOCKED_BY_PENDING_HOLDS`; nada escrito | P0 | ✅ `takingTheRecoveredLifeBackIsBlockedWhileAHoldNeedsIt` |
| REV-08 | INT | `A_LV_MAX` | Revertir | Sin vida ganada, nada que quitar: `LIQUIDATION_REVERSAL_REJECTED` `NOTHING_TO_REVERSE`, vidas intactas, sin `LIFE_REVERSAL` (#478) | P0 | ✅ `anApprovalAtTheMaximumWonNoLifeSoItsReversalHasNothingToReverse` |
| REV-08b | INT | `A_LV_MAX` rectificado a `DISAPPROVE` | Revertir | Mismo final que REV-08: `NOTHING_TO_REVERSE`, vidas en el máximo, sin pérdida (#478) | P0 | ✅ `anApprovalAtTheMaximumRectifiedAndThenReversedEndsAtTheMaximumWithNoLoss` |
| REV-08c | INT | `A_LV` (aprobado bajo el máximo, ganó 1 vida) | Revertir, revertir de nuevo, rectificar | Quita 1 vida con `LIFE_REVERSAL`; lo siguiente da `ATTEMPT_ALREADY_REVERSED` | P0 | ✅ `aRecoveryThatWonALifeIsReversedTakingItAndBlocksAnotherReversalAndRectification` |
| REV-09 | INT | `A_OK` pero saldo gastado: `total=50`, `reserved=30` | Revertir | `REVERSAL_BLOCKED_BY_PENDING_HOLDS`; holds intactos | P0 | ✅ |
| REV-10 | INT | `A_OK`, saldo 20 sin reservas | Revertir | `total_balance=-30` (negativo permitido) | P0 | ✅ `aBalanceLeftNegativeByAReversalIsShownAsItIs` |
| REV-11 | INT | Validaciones del lector, en orden | `requested_by` no UUID / rol `STUDENT` / sin `reason` / `reason` en blanco / 101 chars / `challenge_type` inválido | `UNAUTHORIZED_ACTOR` > `REASON_REQUIRED` > `REASON_TOO_LONG` > `REVERSAL_DATA_MISMATCH` (el primero que falle); idempotencia en transacción propia; auditoría con nombres de campo sin valores | P0 | ✅ `onlyAProfessorOrAnAdministratorWithAValidIdMayAsk`, `theReasonIsMandatoryAndAtMost100Characters`, `theFirstFailureWins` |
| REV-12 | INT | `A_OK` | Payload con coins 40 / veredicto distinto / tipo distinto | `REVERSAL_DATA_MISMATCH` | P0 | ✅ |
| REV-13 | INT | `A_SH` | `active_item` sin el escudo gastado / con ítems de más | Falta → `MISMATCH`; de más → OK (inclusión) | P0 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| REV-14 | INT | Revertido | Segundo `CHALLENGE_REVERSED` otro `event_id` | `ATTEMPT_ALREADY_REVERSED` | P0 | ✅ |
| REV-15 | INT | `A_ABT` / sin cierre | Revertir | `ATTEMPT_NOT_SETTLED` | P0 | ✅ |
| REV-16 | INT | NORMAL desaprobado sin hold, sin ítems | Revertir | `NOTHING_TO_REVERSE` | P1 | ✅ |
| REV-17 | INT | `A_LLM` sin hold ni ítems | Revertir | `NOTHING_TO_REVERSE` | P1 | ✅ `ReadModelsEndToEndMySqlIntegrationTest` |
| REV-18 | INT-K | Mismo `event_id` | Reentrega | Descartado | P0 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| REV-19 | INT-K | Cursos caído, `A_KO` | Revertir | Reintentos y DLT; nada escrito | P1 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| REV-20 | INT-K | Cursos caído, `A_OK` (sin pérdida) | Revertir | OK (`prefetch` no lanza) | P1 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| REV-21 | INT | Cuenta inactiva / inexistente | Revertir | `ACCOUNT_INACTIVE` / `ACCOUNT_NOT_FOUND` | P1 | ✅ `anAccountThatWasDeactivatedIsRejectedAsInactive`, `anUnknownAccountIsRejectedAsNotFound` |
| REV-22 | INT | Falla del outbox de `LIQUIDATION_REVERSED` | Revertir | Rollback de monedas, vida e ítems | P0 | ✅ `aTechnicalFailureAfterTheCoinsWereReversedLeavesNothingBehind` |
| REV-23 | INT | Auditoría | REV-01..04 | `COINS_REVERSAL`, `LIFE_REVERSAL`, `ITEM_CHARGE_RESTORED` con actor `requested_by` y rol, sin el motivo | P2 | ✅ `anApprovedAttemptGivesBackItsCoinsAndTheChargeOfItsItem` |
| REV-24 | INT-K | Cursos caído, `A_KO` | Revertir y agotar los reintentos | Además del DLT, `LIQUIDATION_REVERSAL_REJECTED` con `TECHNICAL_FAILURE` y el `correlation_id` del evento; `event_id` registrado; nada escrito en ledgers ni cuenta | P0 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest`, `ChallengeReversalMySqlIntegrationTest` |
| REV-25 | INT-K | Tras REV-24, Cursos de vuelta | El profesor pide de nuevo (otro `event_id`) | Se aplica: vida devuelta, `LIQUIDATION_REVERSED` | P0 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| REV-26 | UNIT | Reintentos agotados | El aviso lanza (por ejemplo, la base caída) | El recuperador no lanza; el mensaje queda en el DLT, contado y auditado; `ERROR` en el log | P0 | ✅ `DeadLetterMetricsRecovererTest` |
| REV-27 | UNIT | Mensaje mal formado, o tipo ajeno / otro tópico | Agota o no reintenta | `MALFORMED` no contesta; un tipo sin handler se ignora en silencio | P0 | ✅ `DeadLetterMetricsRecovererTest`, `InboundEventDispatcherTest` |
| REV-28 | INT-K | Cursos caído | Un `CHALLENGE_COMPLETED` o una rectificación agota los reintentos | Además del DLT, `LIQUIDATION_REJECTED` / `LIQUIDATION_ADJUSTMENT_REJECTED` con `TECHNICAL_FAILURE` y el `correlation_id` del evento; el `event_id` **no** queda registrado | P0 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest`, `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| REV-29 | INT-K | Tras REV-28 | Motor reenvía el cierre con el mismo `event_id`, o un `CHALLENGE_ABORTED` agotado | Se procesa una sola vez (un `CHALLENGE_CREDIT`; otro `event_id` da `ATTEMPT_ALREADY_SETTLED`); el hold sigue `PENDING` hasta el reenvío | P0 | ✅ `ChallengeTechnicalFailureMySqlIntegrationTest` |

## Rectificación

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| RCT-01 | **INT-K** | `A_OK` | rev 2 `DISAPPROVE`, `target_coins=0` | `CHALLENGE_ADJUSTMENT_DEBIT -50`; escudo `E` gastable → `RECTIFICATION_SPENT`, vida conservada; `LIQUIDATION_ADJUSTED` (`coins_delta=-50`, `coins_total=0`, `life_delta=0`) leído del tópico | P0 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| RCT-02 | INT | `A_OK` sin escudo | rev 2 `DISAPPROVE` | `CHALLENGE_LOSS_ADJUSTMENT_DEBIT -1`, `total_lives_lost +1`, `LIFE_DEBITED` `never_lost_a_life=false`, `life_delta=-1` | P0 | ✅ |
| RCT-03 | INT | `A_OK` sin escudo, `current_lives=0` | rev 2 `DISAPPROVE` | Asiento 0, `total_lives_lost +1`, evento publicado igual | P0 | ✅ |
| RCT-04 | INT | `A_OK`, `current_lives = reserved_lives` | rev 2 `DISAPPROVE` | `ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS`; **también** las monedas revertidas | P0 | ✅ |
| RCT-05 | INT | `A_KO` | rev 2 `APPROVED` 50 | `CHALLENGE_ADJUSTMENT_CREDIT +50`; `CHALLENGE_LOSS_ADJUSTMENT_CREDIT +1` truncado; `total_lives_lost -1` | P0 | ✅ |
| RCT-06 | INT | `A_SH` | rev 2 `APPROVED` | `RECTIFICATION_RESTORED`, escudo `CONSUMED → AVAILABLE` | P0 | ✅ |
| RCT-07 | INT | `A_OK` | rev 2 `DISAPPROVE`, rev 3 `APPROVED` | Neto vuelve al estado original; 2 filas en `challenge_result_revisions` | P0 | ✅ `approvedToDisapprovedToApprovedMovesCoinsEachTimeAndTheReversalGivesBackTheNet` |
| RCT-07b | INT | `A_OK`, escudo `E` de 2 cargas reservado por el intento siguiente | rev 2 `DISAPPROVE` | Vida conservada, `E` sigue `RESERVED` con 1 carga; si ese intento aprueba, vuelve a su fila | P0 | ✅ `aShieldReservedByTheNextAttemptSavesTheLifeAndGoesOnReserved` |
| RCT-07c | INT | `A_OK`, escudo `E` de 1 carga reservado por el intento siguiente | rev 2 `DISAPPROVE` y ese intento desaprueba | La vida de A se conserva, `E` queda `CONSUMED` y el intento siguiente pierde su vida | P0 | ✅ `theLastChargeReservedByTheNextAttemptSavesOneLifeOnly` |
| RCT-08 | INT | `A_OK` | rev 2 `APPROVED` con `target_coins=80` | Mismo veredicto: sin asiento, revisión registrada con `applied_coins=0`, deltas 0 | P0 | ✅ |
| RCT-09 | INT | `A_LV` | rev 2 `DISAPPROVE` | `CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT -1`, `total_lives_lost` igual | P0 | ✅ |
| RCT-10 | INT | `A_LV` con `current_lives=0` (ganó la vida y la gastó después) | rev 2 `DISAPPROVE` | `NO_LIFE_TO_TAKE` | P0 | ✅ `aRecoveryWithoutLivesToTakeIsRejectedWithItsOwnReasonAndNothingIsWritten` |
| RCT-10a | INT | `A_LV_MAX` | rev 2 `DISAPPROVE`, rev 3 `APPROVED` (sigue en el máximo) | Sin asiento ni cambio de vidas; `RECOVERY_FAILED` neto 0; luego asiento 0 con `RECOVERY_AT_MAXIMUM` y `life_recovered=false` (#478, #480) | P0 | ✅ `anApprovalAtTheMaximumWonNoLifeSoRectifyingItTakesNone` |
| RCT-10b | INT | `A_LV_MAX` rectificado a `DISAPPROVE`, alumno con 2 vidas | rev 3 `APPROVED` | Gana la vida: `CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT +1`, `LIFE_RECOVERED`, `life_recovered=true` | P1 | ✅ `anApprovalThatWonNothingWinsTheLifeIfTheStudentIsBelowTheMaximumWhenItComesBack` |
| RCT-11 | INT | LIVES desaprobado | rev 2 `APPROVED` | `CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT` 0 o +1 | P1 | ✅ `aDisapprovedRecoveryGivesItsLifeWhenItBecomesApprovedButNeverAboveTheMaximum` |
| RCT-12 | INT | `A_LLM` / NORMAL sin hold | Cambio de veredicto | Sin monedas (LLM) y sin vida/escudo (sin hold) | P0 | ✅ `anLlmNeverCreditsCoinsEvenWhenItIsRectified`, `anAttemptWithoutALifeAtStakeMovesNoLife` |
| RCT-13 | INT | rev 3 aplicada | rev 3 igual con otro `event_id` | `ADJUSTED` sin movimiento ni fila nueva | P0 | ✅ `theSameRevisionWithTheSameContentAndANewEventIdIsAnAdjustmentWithoutMovement` |
| RCT-14 | INT | rev 3 aplicada | rev 3 con otro veredicto/total | `REVISION_CONFLICT` | P0 | ✅ `theSameRevisionWithAnotherContentIsAConflictAndAnOlderOneIsStale` |
| RCT-15 | INT | rev 3 aplicada | rev 2 | `STALE_REVISION` | P0 | ✅ `theSameRevisionWithAnotherContentIsAConflictAndAnOlderOneIsStale` |
| RCT-16 | INT | — | `result_revision=0`, `status="ok"`, `target_coins=-1`, `DISAPPROVE` con `target_coins=5` | `INVALID_PAYLOAD`, `invalid_fields` en orden `result_revision, status, target_coins` | P1 | ✅ `aBadRevisionVerdictOrTotalIsRejectedBeforeTheDatabaseWithTheFieldNames` |
| RCT-17 | INT | `A_ABT` / sin cierre | Rectificar | `ATTEMPT_NOT_SETTLED`; `event_id` registrado; reenvío con **nuevo** `event_id` tras liquidar se procesa | P0 | ✅ `anAbortedAttemptIsNotRectified`, `aRejectionRegistersTheEventSoItIsNotAnsweredTwiceButANewEventIdIsApplied` |
| RCT-18 | INT | Revertido | Rectificar | `ATTEMPT_ALREADY_REVERSED` | P0 | ✅ |
| RCT-19 | INT-K | Rechazado | Mismo `event_id` | Descartado **sin responder** | P1 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| RCT-20 | INT-K | `A_KO`, Cursos caído | rev `APPROVED` | Reintentos y DLT (sin `ADJUSTMENT_REJECTED`); con `DISAPPROVE` nunca consulta Cursos | P1 | ✅ `ChallengeCorrectionsKafkaMySqlIntegrationTest` |
| RCT-21 | INT | `app.challenges.rectification.enabled=false` | Evento | El tipo no se reclama: va al DLT con `HANDLER_DISABLED` (MSG-06), sin `processed_events` | P2 | ✅ `theRectificationIsClaimedOnlyWithItsFlag` y `InboundEventDispatcherTest.ownCommandWithItsHandlerOffIsRejected` |

## Combinados (rectificación + reversión)

| ID | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| CMB-01 | `A_OK` + rev 2 `DISAPPROVE` (sin escudo: −50 monedas, −1 vida) | `CHALLENGE_REVERSED` con el payload **original** | Revierte el neto: un `COINS_REVERSAL` −50 por el crédito y otro +50 por el ajuste → neto 0 pero asientos escritos; revierte la pérdida del ajuste; no es `NOTHING_TO_REVERSE` | P0 | ✅ `approvedToDisapprovedToApprovedMovesCoinsEachTimeAndTheReversalGivesBackTheNet` |
| CMB-02 | `A_OK` + rev 2 `DISAPPROVE` con escudo gastado | Revertir | Cargas netas devueltas (`CHARGE_RESTORED`) | P0 | ✅ `theReversalGivesBackTheChargeThatARectificationSpentEvenIfMotorDidNotListIt` |
| CMB-03 | `A_KO` + rev 2 `APPROVED` + rev 3 `DISAPPROVE` | Revertir | Revierte el último asiento de la familia de pérdida | P0 | ✅ `ChallengeCorrectionsChainMySqlIntegrationTest` |
| CMB-04 | Todos los anteriores | Al final | Conciliación de vidas y de cargas (`max_charges − remaining_uses = SUM(charge_spent) − restaurados`) cuadra | P0 | ✅ `ChallengeCorrectionsChainMySqlIntegrationTest` |
