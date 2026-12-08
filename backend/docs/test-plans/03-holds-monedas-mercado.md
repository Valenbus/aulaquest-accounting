# 03 — Holds de monedas con Mercado

## Alcance

Comandos de Mercado en `accounting.events` (`HoldCommandsInboundHandler`, `CommandReplyProcessor`):
`HOLD_CREATE_REQUESTED`, `HOLD_INCREASE_REQUESTED` (setea el total), `HOLD_CONFIRM_REQUESTED`
(único que asienta: `DIRECT_PURCHASE_DEBIT` o `AUCTION_WIN_DEBIT`), `HOLD_RELEASE_REQUESTED`,
`HOLD_EXPIRY_EXTEND_REQUESTED` (por orden). Meta colectiva: `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED`
(`CollectiveChargeInboundHandler`, todo o nada). Vencimiento por TTL (`CoinHoldExpirationScheduler`,
`HOLD_EXPIRED`). Consultas: `GET /holds/{holdId}` (MS), `GET .../me/coin-holds`, `GET .../{studentId}/coin-holds` (ADMIN).

Motivos de rechazo (`HOLD_REJECTED`): `ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `HOLD_ALREADY_EXISTS`,
`HOLD_NOT_FOUND`, `INVALID_HOLD_STATE`, `INSUFFICIENT_BALANCE`, `INVALID_AMOUNT`, `INVALID_ORDER_TYPE`,
`INVALID_TTL`, `MALFORMED_COMMAND`. El cobro en lote responde aparte, con `COLLECTIVE_PURCHASE_REJECTED`:
`HOLD_SET_MISMATCH`, `BATCH_TOO_LARGE`.

## Cobertura existente

`HoldCommandsKafkaIntegrationTest` (compra directa contra broker, TTL), `HoldCommandsMySqlIntegrationTest`,
`CoinHoldConcurrencyMySqlIntegrationTest`, `CoinHoldConfirmExpirationRaceMySqlIntegrationTest`,
`CoinHoldExpirationMySqlIntegrationTest`, `CoinHoldSingleDefenseMySqlIntegrationTest`,
`CoinHoldAccountQueryMySqlIntegrationTest`, `CollectiveChargeMySqlIntegrationTest`,
`CollectiveGoalKafkaIntegrationTest`, `CommandReplyReadCommittedMySqlIntegrationTest`,
`CoinsPurchaseDebit*`, `CoinsCollectiveDebitMySqlIntegrationTest`.

## Datos base

Cuenta `S1/C1` con `total_balance=100`, `reserved=0`. `S2/C1` con 50. `orderId` UUID nuevo por caso.
TTLs de fábrica: `app.holds.direct-purchase-ttl-seconds`, `auction-max-ttl-seconds` (16 días), `collective-max-ttl-seconds` (63 días). Los vigentes son `t08.holds.*`, por organización.

## Casos — compra directa

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| HLD-01 | INT-K | Saldo 100 | `CREATE` 30, `DIRECT_PURCHASE` | `HOLD_CREATED` con `correlation_id=event_id`, key `student_id:course_id`; hold `PENDING`, `expires_at=now+ttl`; `reserved=30`; sin asiento | P0 | ✅ |
| HLD-02 | INT-K | Hold `PENDING` 30 | `CONFIRM` | `HOLD_CONFIRMED`; `COMMITTED`; `total=70`, `reserved=0`; asiento `DIRECT_PURCHASE_DEBIT -30`; `BALANCE_DEBITED` | P0 | ✅ |
| HLD-03 | INT-K | Hold `PENDING` | `RELEASE` `PURCHASE_NOT_COMPLETED` | `HOLD_RELEASED`; `reserved=0`; sin asiento | P0 | ✅ `releaseReturnsTheReserveAndASecondReleaseIsRejected`, `aWithdrawnBidCannotBeMadeAgainIncreasedNorCharged` |
| HLD-04 | INT | Disponible 100 | `CREATE` 100 / 100.01 | OK / `INSUFFICIENT_BALANCE` (borde exacto) | P0 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| HLD-05 | INT | — | `CREATE` con `amount` 0, negativo, 3 decimales | `INVALID_AMOUNT` | P1 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| HLD-06 | INT | — | `CREATE` con TTL 0, negativo, > máximo del tipo | `INVALID_TTL` | P1 | ✅ `CoinHoldSingleDefenseMySqlIntegrationTest` |
| HLD-07 | INT | Hold de la orden en cualquier estado (`PENDING`/`COMMITTED`/`RELEASED`) | `CREATE` misma orden, otro `event_id` | `HOLD_ALREADY_EXISTS` (orden muerta) | P0 | ✅ `aReleasedOrderCannotGetASecondHold` |
| HLD-08 | INT | Cuenta inexistente / inactiva | `CREATE` | `ACCOUNT_NOT_FOUND` / `ACCOUNT_INACTIVE` | P1 | ✅ |
| HLD-09 | INT | Hold `COMMITTED` o `RELEASED` | `CONFIRM`, `RELEASE`, `INCREASE` | `INVALID_HOLD_STATE` | P0 | ✅ `secondConfirmIsRejectedWithoutASecondDebit`, `releaseReturnsTheReserveAndASecondReleaseIsRejected` |
| HLD-10 | INT | `holdId` inexistente | `CONFIRM` | `HOLD_NOT_FOUND` | P1 | ✅ `confirmOfAnUnknownHoldIsRejected` |
| HLD-11 | INT-K | Comando ya procesado | Mismo `event_id` reentregado | Se republica la respuesta guardada **con el mismo `event_id` de salida**; no se re-ejecuta; si la limpieza borró la fila del outbox, se reinserta | P0 | ✅ `redeliveredCommandRepublishesTheSameReply`, `redeliveredCommandReinsertsAPurgedReplyWithTheSameEventIdAndPayload` |
| HLD-12 | INT | Dos `CREATE` de la misma orden con distinto `event_id` en paralelo | Concurrencia | Uno `HOLD_CREATED`, otro `HOLD_ALREADY_EXISTS` (no falla técnica) | P0 | ✅ `CommandReplyReadCommitted...` |
| HLD-13 | INT | Dos `CREATE` de órdenes distintas que juntas superan el saldo | Concurrencia | Exactamente uno rechazado `INSUFFICIENT_BALANCE`; `reserved<=total` | P0 | ✅ `CoinHoldConcurrency...` |
| HLD-14 | INT-K | Fallo técnico tras crear el hold y antes del outbox | `CREATE` | Rollback total; reintento ×3; DLT; `reserved` sin cambio | P0 | ✅ `outboxFailureRollsBackHoldAndIdempotencyThenRetrySucceedsOnce` (MySQL), `failedOutboxWriteRetriesThreeTimesAndEndsInDltWithoutPartialHold` (Kafka + MySQL) |

## Casos — subasta

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| HLD-20 | INT | Hold `AUCTION_BID` 20 | `INCREASE` a 35 | `amount=35`, `reserved` +15; `HOLD_INCREASED` | P0 | ✅ `auctionBidIsCreatedIncreasedAndConfirmedWithOneAuctionWinDebit` |
| HLD-21 | INT | Hold 35 | `INCREASE` a 35 con otro `event_id` | `HOLD_REJECTED` `INVALID_AMOUNT`, `reserved` sin cambios (la idempotencia es solo por el mismo `event_id`) | P0 | ✅ `anIncreaseThatIsNotHigherOrNotCoveredIsRejected` |
| HLD-22 | INT | Hold 35 | `INCREASE` a 30 | `INVALID_AMOUNT` | P1 | ✅ `anIncreaseThatIsNotHigherOrNotCoveredIsRejected` |
| HLD-23 | INT | Disponible insuficiente para el delta | `INCREASE` | `INSUFFICIENT_BALANCE` (sobre el delta, no el total) | P0 | ✅ `anIncreaseThatIsNotHigherOrNotCoveredIsRejected` |
| HLD-24 | INT | Hold `DIRECT_PURCHASE` | `INCREASE` | `INVALID_ORDER_TYPE` | P1 | ✅ `anIncreaseOfADirectPurchaseIsRejected` |
| HLD-25 | INT | Ganador | `CONFIRM` | `AUCTION_WIN_DEBIT` | P0 | ✅ `auctionBidIsCreatedIncreasedAndConfirmedWithOneAuctionWinDebit` |
| HLD-26 | INT | Perdedores | `RELEASE` con `AUCTION_LOST` / `AUCTION_CANCELLED` / `AUCTION_BID_WITHDRAWN` | `release_reason` guardado tal cual | P1 | ✅ `aLostOrCancelledBidIsReleasedWithoutTouchingTheLedger` |

## Casos — extensión y vencimiento

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| HLD-30 | INT-K | Orden con holds `PENDING` de 3 alumnos | `HOLD_EXPIRY_EXTEND_REQUESTED` | `HOLDS_EXPIRY_EXTENDED` con key `course_id:order_id`; `expires_at` de los 3 actualizado; holds no `PENDING` intactos | P1 | ✅ `anAuctionBidExpirationIsExtendedForTheWholeOrder` |
| HLD-31 | INT | Nuevo vencimiento > tope del tipo | Extender | `INVALID_TTL` | P1 | ✅ `anExtensionBeyondTheTtlCapIsRejected` |
| HLD-32 | INT-K | Hold con `expires_at` pasado | Corre el scheduler | `RELEASED/TTL_EXPIRED`; `reserved` baja; `HOLD_EXPIRED` sin `correlation_id`, con `expires_at` y `expired_at` | P0 | ✅ |
| HLD-33 | INT | Hold vencido aún `PENDING` (antes del job) | `CONFIRM` | `INVALID_HOLD_STATE`, no cobra | P0 | ✅ `CoinHoldConfirmExpirationRace...` |
| HLD-34 | INT | Lote del job con un hold que falla | Corrida | El resto se vence igual (try/catch por hold) | P1 | ✅ `theJobExpiresEachDueHoldInItsOwnTransactionAndIsolatesFailures` |

## Casos — meta colectiva

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| HLD-40 | INT-K | Meta con aportes `PENDING` de `S1` (30) y `S2` (20) | `COLLECTIVE_PURCHASE_CONFIRM_REQUESTED` con los 2 `hold_ids`, `settlement` cumplida | `COLLECTIVE_PURCHASE_CONFIRMED`, key `course_id:order_id`; 2 asientos `COLLECTIVE_PURCHASE_DEBIT`; holds `COMMITTED` | P0 | ✅ |
| HLD-41 | INT | Meta fallida con pérdida | `settlement` forfeit | `COLLECTIVE_FORFEIT_DEBIT` | P0 | ✅ `aForfeitedGoalChargesWithItsOwnDebitType` |
| HLD-42 | INT | Lote con un hold de otra orden, o con otro total | Cobro | `COLLECTIVE_PURCHASE_REJECTED` `HOLD_SET_MISMATCH`; **nada** cobrado (todo o nada). Se valida lo que Mercado lista, no que estén todos los aportes: ver "Preguntas abiertas" | P0 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| HLD-43 | INT | Lote > `max-batch-size` (200) | Cobro | `BATCH_TOO_LARGE` | P1 | ✅ `aBatchOverTheLimitDoesNotChargeAnExistingContribution` (`CollectiveChargeMySqlIntegrationTest`) |
| HLD-44 | INT | Meta ya cobrada | Mismo lote, otro `event_id` | `COLLECTIVE_PURCHASE_CONFIRMED` con los datos del primer cobro, `event_id` nuevo, sin debitar | P0 | ✅ `aChargedGoalAskedAgainWithAnotherEventIdGetsTheOriginalConfirmation` |
| HLD-45 | INT | Contribución | `HOLD_CONFIRM_REQUESTED` individual | `INVALID_ORDER_TYPE` | P0 | ✅ `CoinHoldSingleDefenseMySqlIntegrationTest` |
| HLD-46 | INT | Dos lotes cruzados con cuentas en orden inverso | Concurrencia | Sin deadlock (locks ordenados) | P1 | ✅ `CollectiveChargeConcurrencyMySqlIntegrationTest` |
| HLD-47 | INT | Una cuenta del lote inactiva | Cobro | Fijar comportamiento (rechazo total) | P1 | ⏸ indefinido |

## Consultas

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| HLD-50 | E2E-SVC | `GET /holds/{id}` con MS+scope | Estado con campos snake_case; id inexistente → 404 `HOLD_NOT_FOUND`; id mal formado → 400 | P1 | ✅ |
| HLD-51 | E2E-SVC | `GET .../me/coin-holds` | Solo holds `PENDING` del alumno en esa cohorte, no de otra cohorte | P1 | ✅ |

## Invariante a verificar en todos

`reserved_balance == SUM(holds PENDING)` y `total_balance == SUM(coins_ledgers)` al final.

## Preguntas abiertas (no inventar)

- HLD-42: un lote que lista solo parte de los aportes de una meta hoy **se cobra**, y el resto queda reservado hasta su vencimiento. ¿Es lo esperado o debería rechazarse? No se fija en un test hasta definirlo.
- HLD-47: qué hace el lote si una cuenta está inactiva.
