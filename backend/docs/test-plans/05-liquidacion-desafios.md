# 05 — Liquidación y anulación de intentos (`challenges.events`)

## Alcance

`CHALLENGE_COMPLETED` (`NORMAL`, `LLM`, `LIVES`; `APPROVED` / `DISAPPROVE`; con o sin hold) y
`CHALLENGE_ABORTED`. `ChallengeEventsInboundHandler` → `ChallengeResolutionServiceImpl`
(fachada) → `ChallengeLiquidationFlow` o `ChallengeAbortFlow` (READ COMMITTED, mecánica común en
`ChallengeClosureTransactions`) → colaboradores → `ChallengeLiquidationReporter`. Registro de cierres
`challenge_settlements`. Respuestas `LIQUIDATION_APPLIED` / `LIQUIDATION_REJECTED`
(`correlation_id` = `event_id` de Motor, publica `attempt_id`). Lector `ChallengeClosurePayloadReader`
(solo snake_case: `id_user`, `id_course`, `id_attempt`).

## Cobertura existente

Muy alta: `ChallengeFlowEndToEndMySqlIntegrationTest` (32 tests), `ChallengeSettlementKafkaMySqlIntegrationTest`,
`ChallengeRejectionsKafkaMySqlIntegrationTest`, `ChallengeSettlementRejectionsMySqlIntegrationTest`,
`ChallengeSettlementAtomicityMySqlIntegrationTest`, `ChallengeAbortMySqlIntegrationTest`,
`ChallengeIgnoredDataAuditMySqlIntegrationTest`, `CoinsChallengeCreditOnceMySqlIntegrationTest`,
`LivesAuditSettlementMySqlIntegrationTest`, `ItemConsumptionAuditRollbackMySqlIntegrationTest`,
`ChallengeEventsInboundHandlerTest` con los mensajes reales de `src/test/resources/challenges/motor/`.

Cada caso cita su test. La tabla es el inventario de lo que la suite debe garantizar.

## Matriz principal (`CHALLENGE_COMPLETED`, todos INT; los marcados K también por broker)

Dado: `S1/C1` con `current_lives=2`, saldo 0, intento `A1` reservado según la columna "hold".

| ID | Tipo | Veredicto | Hold | Escudo reservado y listado | Esperado | Prio | Estado |
|---|---|---|---|---|---|---|---|
| LIQ-01 (K) | NORMAL | APPROVED, coins 50 | sí | — | `CHALLENGE_CREDIT +50`, `BALANCE_CREDITED`; hold `RELEASED/CHALLENGE_APPROVED`; vidas 2; `LIQUIDATION_APPLIED`; fila en `challenge_settlements` | P0 | ✅ `anApprovedClosurePublishedToTheBrokerIsSettledOnce`, `anApprovedAttemptCreditsTheCoinsFreesTheLifeAndConsumesTheItem` |
| LIQ-02 | NORMAL | APPROVED, coins 50 | no | — | Crédito; sin vida | P0 | ✅ `anApprovedAttemptWithoutALifeAtStakeCreditsTheCoinsAndConsumesTheItemWithoutTouchingTheLife` |
| LIQ-03 | NORMAL | APPROVED, coins **0** | sí | — | Sin asiento, sin `BALANCE_CREDITED`, sin métrica de crédito; hold liberado; `APPLIED`; sin auditoría | P0 | ✅ `anApprovedNormalWithZeroCoinsAndALifeAtStakeSettlesWithoutCrediting` |
| LIQ-04 | NORMAL | APPROVED, coins negativo / `null` / ausente | sí | — | `LIQUIDATION_REJECTED` `INVALID_COINS_AWARDED`; rollback: hold `PENDING`, ítems `RESERVED` | P0 | ✅ `ChallengeSettlementRejectionsMySqlIntegrationTest` |
| LIQ-05 | NORMAL | APPROVED, coins `"50"` / 3 decimales / > 9999999999.99 | — | — | `INVALID_PAYLOAD` con `invalid_fields=[resources.coins]` | P0 | ✅ `anApprovedEventWithABadAmountAndBadItemsIsRejectedWithBothInOrder`, `theCeilingIsExact` |
| LIQ-06 (K) | NORMAL | DISAPPROVE | sí | no | Hold `COMMITTED`/resuelto `CHALLENGE_FAILED`; `CHALLENGE_DEDUCT -1`; `total_lives_lost +1`; `LIFE_DEBITED` con `never_lost_a_life=false` | P0 | ✅ `aDuplicatePublishedDisapprovedClosureNeverSpendsASecondLife`, `aDisapprovedAttemptSpendsTheLifeAndReturnsTheUnusedItem` |
| LIQ-07 | NORMAL | DISAPPROVE | sí | sí | Hold `RELEASED/SHIELD_APPLIED`; vida conservada, **sin asiento**, `total_lives_lost` igual; escudo -1 carga (2 cargas → `AVAILABLE`, 1 → `CONSUMED` con `remaining_uses=0`) | P0 | ✅ `aDisapprovedAttemptWithShieldKeepsTheLifeAndSpendsOneChargeOfTheShield`, `aDisapprovedAttemptWithATwoChargeShieldReturnsItAvailableWithOneChargeLess` |
| LIQ-08 | NORMAL | DISAPPROVE | sí | reservado **no** listado | `CHALLENGE_FAILED`, vida perdida, escudo vuelve a su fila | P0 | ✅ `aDisapprovedAttemptWithAShieldReservedButNotListedLosesTheLifeAndKeepsTheShield` |
| LIQ-09 | NORMAL | APPROVED | sí | sí | Escudo no se gasta → `AVAILABLE`; auditoría `SHIELD_KEPT_ATTEMPT_APPROVED`; hold `CHALLENGE_APPROVED` | P0 | ✅ `anApprovedAttemptWithShieldDoesNotSpendItAndStillCreditsTheCoins` |
| LIQ-10 | NORMAL | DISAPPROVE | no | sí | Escudo no se gasta; `SHIELD_KEPT_NO_LIFE_AT_STAKE`; vida intacta | P0 | ✅ `aDisapprovedAttemptWithoutALifeAtStakeDoesNotSpendTheShieldMotorListed` |
| LIQ-11 | NORMAL | DISAPPROVE, coins 30 | — | — | No acredita; `CHALLENGE_FLAG_MISMATCH` `COINS_IGNORED_IN_DISAPPROVE` con `coins` | P1 | ✅ `aDisapprovedAttemptWithCoinsCreditsNothingAndAuditsTheIgnoredAmountOnce` |
| LIQ-12 | NORMAL | DISAPPROVE, coins `"x"` | — | — | Leído como 0, sin rechazo | P1 | ✅ `junkAmountInADisapprovedAttemptIsValidAndZero` |
| LIQ-13 | LLM | APPROVED, coins 50 | — | — | Sin crédito; `COINS_IGNORED_IN_LLM`; `APPLIED` | P0 | ✅ `anApprovedLlmWithCoinsCreditsNothingAndAuditsTheIgnoredAmountOnce` |
| LIQ-14 | LLM | APPROVED, coins 0 / null | — | — | Sin crédito, sin auditoría | P1 | ✅ `anApprovedLlmWithZeroCoinsSettlesWithoutCreditingAndConsumesTheItem`, `anApprovedLlmWithoutCoinsInResourcesSettlesWithoutCreditingAndConsumesTheItem` |
| LIQ-15 | LLM | DISAPPROVE | **sí** (error de Motor) | sí | Vida **no** se descuenta; hold `CHALLENGE_APPROVED`; escudo no se gasta; `LLM_WITH_LIFE_AT_STAKE` | P0 | ✅ `aDisapprovedLlmWithAHoldKeepsTheLifeAndDoesNotSpendTheShield` |
| LIQ-16 (K) | LIVES | APPROVED | no | — | `CHALLENGE_RECOVERY_CREDIT +1` truncado en `max_lives` (PAR-12 por prefetch) | P0 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest` |
| LIQ-17 | LIVES | APPROVED | — | — | Ya en el máximo (o `max=0`): sin asiento, `LIFE_RECOVERY_AT_MAXIMUM`, `APPLIED` | P0 | ✅ `anApprovedRecoveryAtTheMaximumLeavesNoEntryAndIsAudited` |
| LIQ-18 | LIVES | DISAPPROVE | — | — | Nada cambia; `APPLIED` | P1 | ✅ `aDisapprovedRecoveryChallengeChangesNothing` |
| LIQ-19 | LIVES | APPROVED, coins 30 | — | — | `COINS_IGNORED_IN_LIVES`; sin `resources` también válido | P1 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest` |
| LIQ-20 | LIVES | APPROVED, Cursos caído en el prefetch | — | — | Rollback; reintento ×3 (con Cursos caído, espera creciente hasta 60 s); DLT; no `LIQUIDATION_REJECTED` | P0 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest` |

### Ítems que no son escudo (`consumption_rule`, #148)

| ID | Esperado | Prio | Estado |
|---|---|---|---|
| LIQ-30 | Ítem listado y `RESERVED` con `ALWAYS_CONSUME` o sin regla → se gasta una carga (aprobado o desaprobado, con o sin hold); `ITEM_CONSUMED` publica `challenge_id` | P0 | ✅ `anApprovedAttemptCreditsTheCoinsFreesTheLifeAndConsumesTheItem`, `withoutALifeAtStakeTheOtherListedItemsAreStillConsumed` |
| LIQ-30b | Ítem listado y `RESERVED` con `CONSUME_ON_PASS_ONLY` → en un desaprobado (con o sin hold, también junto a un escudo) vuelve a su fila con sus cargas y deja `BOOST_KEPT_ATTEMPT_DISAPPROVED`; en un aprobado gasta una carga; la reversión no le devuelve ninguna | P0 | ✅ `ChallengeConsumptionRuleMySqlIntegrationTest`, `ChallengeResolutionServiceImplTest` |
| LIQ-31 | Ítem `RESERVED` no listado → `AVAILABLE` | P0 | ✅ `anApprovedAttemptReturnsTheReservedItemsMotorDidNotList` |
| LIQ-32 | Id listado que no está `RESERVED` para ese intento / de otra cuenta → ignorado | P0 | ✅ `ItemConsumptionAuditRollbackMySqlIntegrationTest` |
| LIQ-33 | Ítem de 3 cargas → `remaining_uses` 2, sigue `AVAILABLE` | P1 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest` |

### Banderas `subtract_live` / `add_live`

| ID | Esperado | Prio | Estado |
|---|---|---|---|
| LIQ-40 | Con hold, `subtract_live` no coincide con lo resuelto → `CHALLENGE_FLAG_MISMATCH` con motivo; resultado sin cambio | P1 | ✅ `withAHoldAFlagThatDisagreesWithTheResultLeavesALineAndChangesNothing` |
| LIQ-41 | Sin hold, `subtract_live=true` → descartado, sin línea | P1 | ✅ `withoutAHoldSubtractLiveIsDiscardedWithoutALine` |
| LIQ-42 | `subtract_live="yes"` / `1` / `{}` → `SUBTRACT_LIVE_NOT_BOOLEAN`, liquidación sigue (igual `add_live`) | P1 | ✅ `aFlagThatIsNotABooleanLeavesALineAndTheAttemptIsSettledTheSame`, `eachBadFlagIsNotedOnItsOwn` |
| LIQ-43 | Ausente / `null` → `false`, sin línea | P2 | ✅ `absentOrNullFlagsAreFalseWithoutATrace` |

### Payload inválido

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| LIQ-50 | INT-K | Inválidos a la vez que el lector puede juntar: tipo y estado, o monto e ítems de un aprobado (`coins` solo se valida en un aprobado de `NORMAL` o `LLM`, y `active_item` con un tipo válido) | Un solo `LIQUIDATION_REJECTED` `INVALID_PAYLOAD` con `invalid_fields` en el orden fijo `challenge_type, result.status, resources, resources.coins, resources.active_item`, sin repetidos ni valores; idempotencia registrada; sin reintentos | P0 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest` |
| LIQ-51 | INT-K | `challenge_type` inválido sin `resources` | `resources` no se lista | P1 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest` |
| LIQ-52 | INT-K | Sin `id_user` / `id_course` vacío / `id_attempt` de 37 caracteres / no texto / payload no objeto / mensaje en camelCase | DLT sin reintentos, sin escritura | P0 | ✅ `ChallengeClosureWireKafkaMySqlIntegrationTest` |

### Cierres repetidos y rechazos de cuenta

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| LIQ-60 (K) | INT-K | Liquidado | Mismo `event_id` | Descartado, sin segundo `APPLIED` | P0 | ✅ `aDuplicatePublishedApprovedClosureNeverProducesASecondEffect` |
| LIQ-61 | INT | Liquidado (aprobado / desaprobado / LIVES / LLM) | Otro `event_id`, `COMPLETED` | `ATTEMPT_ALREADY_SETTLED`; nada escrito | P0 | ✅ `aSecondCompletedEventForAnAlreadySettledAttemptIsRejectedAsAlreadySettledWithoutDuplicatingEffects` |
| LIQ-62 | INT | Anulado | `COMPLETED` (con hold) | `ATTEMPT_ALREADY_ABORTED` (no `LIFE_HOLD_INVALID_STATE`) | P0 | ✅ `aCompletedEventAfterAnAbortWithAHoldIsRejectedAsAlreadyAborted` |
| LIQ-63 | INT | Liquidado | `ABORTED` | `ATTEMPT_ALREADY_SETTLED` | P0 | ✅ `anAbortedEventForAnAlreadySettledAttemptIsRejectedAsAlreadySettled` |
| LIQ-64 | INT | Dos `COMPLETED` del mismo intento con distinto `event_id` en paralelo | Concurrencia | Un crédito, un `APPLIED`, un `ATTEMPT_ALREADY_SETTLED` | P0 | ✅ `twoClosuresOfTheSameAttemptWithDifferentEventIdsApplyOnceAndRejectTheOther` |
| LIQ-65 (K) | INT-K | Cuenta inexistente / inactiva | `COMPLETED` y `ABORTED` | `LIQUIDATION_REJECTED` `ACCOUNT_NOT_FOUND`/`ACCOUNT_INACTIVE`; auditoría; sin DLT | P0 | ✅ `anApprovedClosureOfAnInactiveAccountIsRejectedWithoutRetriesNorDlt`, `anAbortOfAnAccountThatDoesNotExistIsRejectedWithoutRetriesNorDlt` |
| LIQ-66 | INT | Falla el outbox del `APPLIED` (último paso) | `COMPLETED` | Rollback total (crédito, hold, ítems, fila de settlements); reintento | P0 | ✅ `aFailureRightAfterLiquidationAppliedWasAppendedRevertsItWithTheRestAndTheRetrySettles` |
| LIQ-67 | INT | Intento cerrado antes de la tabla, hold `RELEASED` | `COMPLETED` | `LIFE_HOLD_INVALID_STATE` (respaldo) | P2 | ✅ `anAttemptClosedBeforeTheRegistryIsStoppedByTheStateOfItsHold` |

### Anulación (`CHALLENGE_ABORTED`)

| ID | Dado | Entonces | Prio | Estado |
|---|---|---|---|---|
| ABT-01 | Hold `PENDING` + ítems `RESERVED` | Hold `RELEASED/CHALLENGE_ABORTED`; ítems `AVAILABLE`; `LIFE_HOLD_RELEASED`; **sin** asientos; `reserved_lives` baja; `total_lives_lost` igual; `APPLIED` | P0 | ✅ `anAbortedAttemptReleasesTheLifeAndTheItemWithoutTouchingTheLedgers` |
| ABT-02 | Sin hold, ítems `RESERVED` | Ítems `AVAILABLE`; `APPLIED` | P0 | ✅ `anAbortWithoutAHoldReleasesTheItemsOfTheAttempt`, `anAbortWithoutAPendingHoldReleasesOnlyTheItemsAndAnnouncesNoHold` |
| ABT-03 | Sin nada | `APPLIED` (no-op) | P1 | ✅ `anAbortedAttemptThatWasNeverReservedChangesNothingAndIsNotRejected` |
| ABT-04 | Anulado | Segunda anulación otro `event_id` → `ATTEMPT_ALREADY_ABORTED` | P0 | ✅ `aSecondAbortedEventWithAnotherEventIdIsRejectedAsAlreadyAbortedAndReleasesOnlyOnce` |
| ABT-05 | Cualquier `closure_reason` | Mismo comportamiento | P2 | ✅ `anAbortDoesNotReleaseTheItemsOfAnotherAttemptOfTheSameAccount` parametrizado con `CANCELLED_BY_PROFESSOR`, `TIMEOUT` y `SYSTEM_ERROR` |

## Verificaciones comunes

- Métrica `accounting.challenges.liquidation{result,reason}` después del commit (sin ids).
- Línea de auditoría `LIQUIDATION_APPLIED`/`LIQUIDATION_REJECTED` con actor `SERVICE` = producer de Motor.
- Motivos ≤ 64 caracteres (`LiquidationRejectionReasonsLengthTest`).
- Invariantes del README al final de cada caso.
