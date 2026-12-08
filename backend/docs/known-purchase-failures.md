# Escenarios de la compra con Mercado que fallan por lógica de otro módulo

Catálogo de lo que pasa en Accounting en la compra de ítems cuando el problema no es nuestro, o
cuando el caso depende de un acuerdo que sigue abierto con Mercado. Es el equivalente, para la
compra, de [known-cross-module-failures.md](known-cross-module-failures.md), que cubre el ciclo
de desafíos. Cada ficha dice cómo reproducirlo, qué se espera que pase y quién tiene que actuar.

Alcance: holds de monedas (`coin_holds`), los cinco comandos de Mercado en `accounting.events`,
el vencimiento por TTL, la liberación por baja de cuenta y la acreditación del ítem
(`ITEM_CONFIRMED`). Las fuentes de la verdad son `CLAUDE.md`, la
[doc de holds](app_doc/coin-holds-reference.md) y el
[AsyncAPI](contracts/accounting-service.asyncapi.yaml); si algo cambia allá, se corrige acá.
Estado al cierre del Sprint 2 (2026-10-10); la ficha 16 se revisó el 2026-11-18 (#531).

## Cómo leer las fichas

- **Reproducción:** cómo provocar el caso, con el test que ya lo ejecuta cuando existe. Los tests
  de holds están en `src/test/java/ar/edu/utn/frc/tup/p4/coinholds/` (los de métricas, en
  `services/impl/coinholds/`).
- **Resultado esperado:** lo que hace Accounting hoy.
- **Responsable:** el módulo que tiene que corregir o decidir. Lo que se resuelve de nuestro lado
  figura como Accounting.
- **Estado:** `Implementado` (probado), `Abierto` (sin resolver), `Asumido` (riesgo aceptado por
  decisión del equipo) o `Sprint 3`.

## Cómo es la compra hoy

```text
Mercado                                     Accounting
  | HOLD_CREATE_REQUESTED (orderId, DIRECT_PURCHASE) ->  reserva: reservedBalance += amount
  | <- HOLD_CREATED (holdId, expiresAt = ahora + 300 s)
  | ITEM_CONFIRMED (orderId) en market.events ->          acredita el ítem (AVAILABLE)
  | <- ITEM_CREDITED
  | HOLD_CONFIRM_REQUESTED (holdId) ->                    debita: DIRECT_PURCHASE_DEBIT en el ledger
  | <- HOLD_CONFIRMED
```

El orden de la saga lo decide Mercado (su "Propuesta C": reservar, acreditar y recién después
confirmar el débito). Accounting no ata la acreditación del ítem al hold: son dos flujos
independientes que Mercado coordina.

## Resumen

| # | Escenario | Resultado en Accounting | Responsable | Estado |
| --- | --- | --- | --- | --- |
| 1 | Mercado no publica `ITEM_CONFIRMED` | Las monedas se cobran y el ítem nunca llega | Mercado | Resuelto en Mercado, sin probar en la mesh |
| 2 | `ITEM_CONFIRMED` sin `maxCharges` | Va a `market.events.DLT`, sin reintentos | Mercado | Resuelto en Mercado, sin probar en la mesh |
| 3 | `ITEM_CONFIRMED` reintentado con otro `eventId` | Un solo ítem; se responde con el `ITEM_CREDITED` de la instancia existente | Accounting (inventario) | Implementado |
| 4 | Fallo al acreditar el ítem | Se responde `ITEM_CREDIT_FAILED` con el motivo, sin DLT | Accounting (inventario) | Implementado en el PR #246 |
| 5 | Confirmación después del vencimiento | `HOLD_REJECTED` `INVALID_HOLD_STATE` | Mercado | Implementado |
| 6 | Hold vencido y todavía no procesado por el job | `HOLD_REJECTED` `INVALID_HOLD_STATE`, sin débito; el job lo libera después | Accounting | Implementado (HU103, #279) |
| 7 | Saldo insuficiente al reservar | `HOLD_REJECTED` `INSUFFICIENT_BALANCE`, nada cambia | Mercado | Implementado |
| 8 | Cuenta inexistente o inactiva | `HOLD_REJECTED` `ACCOUNT_NOT_FOUND` / `ACCOUNT_INACTIVE` | Cursos / Mercado | Implementado |
| 9 | Segundo hold para la misma orden | `HOLD_REJECTED` `HOLD_ALREADY_EXISTS` | Mercado | Implementado |
| 10 | Doble confirmación del mismo hold | `HOLD_REJECTED` `INVALID_HOLD_STATE`, un solo débito | Mercado | Implementado |
| 11 | Comando repetido con el mismo `eventId` | La misma respuesta, sin doble efecto | Mercado | Implementado |
| 12 | Comando mal formado | `HOLD_REJECTED` `MALFORMED_COMMAND`, o DLT si el sobre está roto | Mercado | Implementado |
| 13 | Motivo de liberación reservado para Accounting | `HOLD_REJECTED` `MALFORMED_COMMAND` | Mercado | Implementado |
| 14 | Baja de la cuenta con holds pendientes | `HOLD_RELEASED` sin `correlationId`, uno por hold | Cursos | Implementado |
| 15 | Reserva concurrente con la baja de la cuenta | La baja ve y libera el hold recién confirmado, sin `CRITICAL` falso | Accounting | Implementado |
| 16 | Comando de subasta | Se procesa; probado de punta a punta contra un broker real | Mercado | Implementado |
| 17 | Saldo negativo al confirmar | `HOLD_REJECTED` `INSUFFICIENT_BALANCE` + `CRITICAL`; el hold sigue `PENDING` | Accounting | Implementado |

## Fichas

### 1. Mercado no publica `ITEM_CONFIRMED`

- **Reproducción:** hasta el 2026-10-13, una compra directa con el `develop` de Mercado, que tenía
  el flag `market.events.item-confirmed.enabled=false`. Hoy ese flag ya no aparece en ningún
  `application*.properties` de su `develop` (`030e12c6`, 2026-10-21).
- **Resultado esperado:** el hold se crea y se confirma, así que las monedas se debitan
  (`DIRECT_PURCHASE_DEBIT`), pero el ítem nunca entra al inventario. Accounting no puede
  detectarlo: los dos flujos son independientes.
- **Responsable:** Mercado (publicar el evento y ordenar la saga).
- **Estado:** Resuelto en Mercado: tpi-market#132 se cerró el 2026-10-13. Falta comprobarlo con una compra
  real en la mesh (`docs/runbooks/compra-real-mesh.md`).

### 2. `ITEM_CONFIRMED` sin `maxCharges`

- **Reproducción:** publicar en `market.events` un `ITEM_CONFIRMED` sin `maxCharges`, o con un
  valor menor o igual a 0. Lo valida `ItemConfirmedInboundHandler.requireReadable`.
- **Resultado esperado:** mensaje mal formado: va a `market.events.DLT`, sin reintentos y sin
  acreditar nada. Lo mismo pasa sin `orderId`, con un `orderId` que no es un UUID o con un
  `applicableChallengeScope` desconocido.
- **Responsable:** Mercado. Su PR #179 manda `max_charges` en `ITEM_CONFIRMED` y no emite ningún
  evento con `max_charges` nulo y sin `duration_minutes` (los boosts por tiempo, con `duration_minutes`, quedan bloqueados de su lado y se acreditan desde el #447), según el cierre de tpi-market#132.
- **Estado:** Resuelto en Mercado (tpi-market#132, cerrada el 2026-10-13). Falta comprobarlo con una compra
  real en la mesh.

### 3. `ITEM_CONFIRMED` reintentado con otro `eventId`

- **Reproducción:** publicar dos `ITEM_CONFIRMED` con el mismo `orderId` y distinto `eventId`.
- **Resultado esperado:** se acredita **un solo ítem** por cuenta y orden. `creditItem` bloquea la
  cuenta, busca con una lectura bloqueante la instancia de esa orden y, si existe del mismo ítem de
  catálogo, no crea nada y vuelve a publicar su `ITEM_CREDITED`, con un `eventId` derivado del nuevo
  mensaje, para que Mercado pueda cerrar su compra. La línea de auditoría `ITEM_CREDITED` queda con
  resultado `DUPLICATE`. Si la orden ya tenía otro ítem de catálogo, no acredita nada, deja un log
  `CRITICAL` y responde `ITEM_CREDIT_FAILED` con `ORDER_ITEM_MISMATCH`, con su línea `REJECTED`
  (desde el 2026-11-21, #521). La orden repetida se contesta igual con la cuenta dada de baja.
- **Segunda defensa en la base:** índice único `uq_inventory_items_account_order` (cuenta y orden).
  Es por cuenta y no global porque una compra colectiva puede acreditar la misma orden a varias cuentas.
- **Tests:** `InventoryItemServiceImplTest`, `ItemConfirmedHandlerImplTest`,
  `InventoryItemServiceIntegrationTest` y `InventoryCreditOrderConcurrencyMySqlIntegrationTest`
  (dos confirmaciones en paralelo contra MySQL real dejan una sola fila).
- **Responsable:** Accounting (inventario, Juli). Mercado tiene que reintentar con el mismo `eventId`
  cuando pueda, pero ya no depende de eso.
- **Estado:** Implementado (issue #210, 2026-10-11).

### 4. Fallo al acreditar el ítem

- **Reproducción:** un `ITEM_CONFIRMED` que no se puede acreditar por un motivo de negocio: cuenta
  inexistente o inactiva, ítem que no se puede guardar o ítem por tiempo inválido (duración fuera de 1 a 525600 minutos, que no es boost o sin `multiplier` válido).
- **Resultado:** Accounting responde `ITEM_CREDIT_FAILED` en `accounting.events` con `reason`
  (`ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `INVALID_ITEM`; `UNSUPPORTED_ITEM_MODE` ya no se emite) y no manda el
  mensaje al DLT. Mercado lo consume, cancela la orden y libera stock y hold. `TECHNICAL_FAILURE` (#508) es otra cosa: la falla técnica agotó los reintentos, no se acreditó nada y no es un motivo de negocio; Mercado reenvía o cancela según tpi-market#436, mergeada a su `develop` el 2026-11-22, que cerró tpi-market#427: reenvía con otro `event_id` o, en una meta colectiva, deja la orden `ITEM_FAILED` para resolución manual.
- **Responsable:** Accounting (inventario). El `ITEM_REVOKE_REQUESTED` de la "Propuesta C" de Mercado se
  atiende: quita el ítem si no se usó y responde `ITEM_REVOKED` o `ITEM_REVOKE_FAILED` (ver
  `docs/app_doc/persona-5-inventario.md`, 4.7). Un ítem ya consumido no se puede quitar: queda
  auditado para conciliar a mano.
- **Estado:** Implementado en el PR #246.

### 5. Confirmación después del vencimiento

- **Reproducción:** crear un hold, dejar que el job lo venza y confirmarlo. Tests:
  `HoldCommandsKafkaIntegrationTest.confirmAfterTheTtlIsRejected` y
  `HoldCommandsMySqlIntegrationTest.aConfirmAfterTheExpirationJobIsRejectedWithInvalidHoldState`.
- **Resultado esperado:** el job libera el hold con `TTL_EXPIRED` y publica `HOLD_EXPIRED`; la
  confirmación recibe `HOLD_REJECTED` con `INVALID_HOLD_STATE` y no se debita nada. Como una orden
  tiene un solo hold para siempre, ese `orderId` queda muerto.
- **Responsable:** Mercado (terminar su saga antes de los 300 s; su propuesta usa un plazo interno
  de 120 s, según su documento "Propuesta C de la saga de compra", compartido el 2026-10-10).
- **Estado:** Implementado.

### 6. Hold vencido que el job todavía no procesó

- **Reproducción:** confirmar un hold cuyo `expiresAt` ya pasó, antes de la corrida siguiente del
  job (`app.holds.expiration-delay`, 45 s por defecto).
- **Resultado esperado:** la confirmación responde `HOLD_REJECTED` con `INVALID_HOLD_STATE` y no
  se debita nada, aunque el hold todavía esté `PENDING`: `confirmHold` usa la misma regla que el job
  (`isExpiredAt`). El job lo libera después con `HOLD_EXPIRED`. Un hold que vence exactamente en el
  instante del confirm todavía se cobra. Tests: `aConfirmOfAnExpiredHoldIsRejectedBeforeTheJobReleasesIt`
  (Kafka) y `CoinHoldConfirmExpirationRaceMySqlIntegrationTest` (confirm y job a la vez).
- **Responsable:** Accounting.
- **Estado:** Implementado (HU103, #279). En el Sprint 2 estaba asumido: la confirmación entraba
  durante la ventana de hasta 45 s. Avisado a Mercado en #278.

### 7. Saldo insuficiente al reservar

- **Reproducción:** `HOLD_CREATE_REQUESTED` por más que el disponible. Tests:
  `HoldCommandsKafkaIntegrationTest.createWithoutBalanceIsRejected`,
  `HoldCommandsMySqlIntegrationTest.insufficientBalanceIsATerminalRejectionThatChangesNothing`.
- **Resultado esperado:** `HOLD_REJECTED` con `INSUFFICIENT_BALANCE`; no se crea el hold ni cambia
  ningún saldo. Un monto igual al disponible sí se acepta.
- **Responsable:** Mercado (mostrarle el rechazo al alumno).
- **Estado:** Implementado.

### 8. Cuenta inexistente o inactiva

- **Reproducción:** `HOLD_CREATE_REQUESTED` de un alumno sin cuenta en ese curso, o con la cuenta
  dada de baja. Tests: `HoldCommandsMySqlIntegrationTest.missingAccountIsRejected`,
  `HoldCommandsKafkaIntegrationTest.createOnAnInactiveAccountIsRejected`.
- **Resultado esperado:** `HOLD_REJECTED` con `ACCOUNT_NOT_FOUND` o `ACCOUNT_INACTIVE`.
- **Responsable:** Cursos (la cuenta se abre y se cierra con sus eventos); Mercado no debería
  ofrecer la compra a quien no está matriculado.
- **Estado:** Implementado.

### 9. Segundo hold para la misma orden

- **Reproducción:** otro `HOLD_CREATE_REQUESTED` con un `orderId` que ya tiene hold, en cualquier
  estado. Tests: `HoldTransactionServiceImplTest.anExistingHoldForTheOrderInAnyStatusIsRejected`,
  `HoldCommandsMySqlIntegrationTest.aReleasedOrderCannotGetASecondHold`.
- **Resultado esperado:** `HOLD_REJECTED` con `HOLD_ALREADY_EXISTS`. Una orden genera un único hold
  para siempre (`UNIQUE(account_id, order_id)`, decisión del 2026-09-22): un reintento de compra
  llega como una orden nueva.
- **Responsable:** Mercado (un `orderId` UUID nuevo por orden, su #95).
- **Estado:** Implementado.

### 10. Doble confirmación del mismo hold

- **Reproducción:** dos `HOLD_CONFIRM_REQUESTED` del mismo `holdId` con distinto `eventId`. Test:
  `HoldCommandsKafkaIntegrationTest.secondConfirmIsRejectedWithoutASecondDebit`.
- **Resultado esperado:** la primera debita; la segunda recibe `HOLD_REJECTED` con
  `INVALID_HOLD_STATE`, sin un segundo asiento.
- **Responsable:** Mercado.
- **Estado:** Implementado.

### 11. Comando repetido con el mismo `eventId`

- **Reproducción:** volver a publicar un comando ya procesado. Tests:
  `HoldCommandsKafkaIntegrationTest.redeliveredCommandRepublishesTheSameReply` y los
  `redelivered*` de `HoldCommandsMySqlIntegrationTest` (también para un comando rechazado y uno mal
  formado, #166).
- **Resultado esperado:** se reenvía la respuesta guardada con el mismo `eventId`, sin volver a
  aplicar nada. Mercado tiene que deduplicar las respuestas por `correlationId`.
- **Responsable:** Mercado (deduplicar). Del lado de Accounting lo hace `CommandReplyProcessor`.
- **Estado:** Implementado.

### 12. Comando mal formado

- **Reproducción:** un `orderId` o `holdId` que no es UUID, falta `amount`, un `orderType`
  desconocido. Tests: `HoldEventListenerTest` (`orderIdWithoutUuidFormat...`,
  `missingAmountOrUnknownOrderTypeIsMalformed`, `unknownEventTypeGoesToTheDeadLetterTopic`).
- **Resultado esperado:** si el sobre es válido, `HOLD_REJECTED` con `MALFORMED_COMMAND`, para que
  Mercado se entere. Si el sobre está roto (sin `eventId` UUID, sin `producer`, payload que no es
  un objeto), va a `accounting.events.DLT` sin reintentos.
- **Responsable:** Mercado.
- **Estado:** Implementado.

### 13. Motivo de liberación reservado para Accounting

- **Reproducción:** `HOLD_RELEASE_REQUESTED` con `TTL_EXPIRED` o `ACCOUNT_DEACTIVATED`. Test:
  `HoldEventListenerTest.releaseReasonsMarketMayNotSendAreRejected`.
- **Resultado esperado:** `HOLD_REJECTED` con `MALFORMED_COMMAND`, sin tocar el hold ni los
  saldos. Los motivos que Mercado sí puede mandar se aceptan: el hold pasa a `RELEASED`, el
  monto vuelve al disponible sin asiento en el ledger y sale `HOLD_RELEASED` con el motivo. Son
  `AUCTION_LOST`, `AUCTION_CANCELLED`, `AUCTION_BID_WITHDRAWN` (retiro de una oferta, sin
  reingreso; DEC-032 de Mercado, que todavía no lo implementó), `PURCHASE_NOT_COMPLETED` y los
  tres de la meta colectiva (`COLLECTIVE_GOAL_NOT_REACHED`, `COLLECTIVE_CANCELLED` y
  `COLLECTIVE_LATE_CONTRIBUTION`, #308). Tests: `HoldCommandParserTest` y
  `HoldCommandsMySqlIntegrationTest.aCollectiveContributionIsReleasedWithEachReasonOfTheGoal`.
- **Responsable:** Mercado.
- **Estado:** Implementado.

### 14. Baja de la cuenta con holds pendientes

- **Reproducción:** `STUDENT_UNENROLLED` en `courses.events` para un alumno con un hold
  `PENDING`. Test: `HoldCommandsKafkaIntegrationTest.deactivationReleasesThePendingHold`.
- **Resultado esperado:** cada hold pasa a `RELEASED` con `ACCOUNT_DEACTIVATED`, sale un
  `HOLD_RELEASED` por hold con `correlationId` nulo (no responde a ningún comando) y queda una
  línea `HOLDS_RELEASED_BY_DEACTIVATION`. No se escribe en el ledger.
- **Responsable:** Cursos (dispara la baja). Mercado resuelve un `HOLD_RELEASED` sin
  `correlationId` por `holdId` (su #116).
- **Estado:** Implementado.

### 15. Reserva concurrente con la baja de la cuenta

- **Reproducción:** un `HOLD_CREATE_REQUESTED` que confirma mientras la baja de la misma cuenta
  espera el lock. `AccountDeactivationMySqlIntegrationTest.unenrollmentSeesHoldCommittedAfterItsFirstAccountRead`
  y `archiveSeesHoldCommittedAfterItsFirstAccountRead` fuerzan ese orden contra MySQL.
- **Resultado esperado:** la baja ve el hold confirmado, lo libera con `ACCOUNT_DEACTIVATED` y
  deja `reservedBalance` en cero, sin `CRITICAL` falso.
- **Responsable:** Accounting. Las transacciones de baja y archivado usan `READ_COMMITTED`, como
  la reserva de desafío (#55), para leer el hold confirmado después de adquirir el lock.
- **Estado:** Implementado en el Sprint 3 (commit `c691ef6b`, H2 del
  [cierre](app_doc/cierre-sprint2-holds-y-desafios.md)).

### 16. Comando de subasta

- **Reproducción:** `HOLD_CREATE_REQUESTED` con `orderType = AUCTION_BID`, o un
  `HOLD_INCREASE_REQUESTED`. Tests: `HoldCommandsMySqlIntegrationTest.auctionBidIsCreatedIncreasedAndConfirmedWithOneLedgerDebit`
  y, de punta a punta contra un broker real, `HoldCommandsKafkaIntegrationTest.auctionBidIsCreatedIncreasedAndConfirmedWithOneAuctionWinDebit`.
- **Resultado esperado:** se procesan: `app.holds.commands.enabled` prende los comandos sin
  distinguir el tipo de orden. El increase conserva el vencimiento original; una oferta con
  `ttl_seconds` sobre el tope de 16 días, o una extensión más allá de él, responde
  `HOLD_REJECTED` `INVALID_TTL` (HU99 T05). Todo eso está probado contra el broker en
  `HoldCommandsKafkaIntegrationTest` (HU55 T03).
- **Responsable:** Mercado.
- **Estado:** Implementado.

### 17. Saldo negativo al confirmar

- **Reproducción:** confirmar un hold cuando `totalBalance` ya está por debajo de
  `reservedBalance` (un invariante roto). Test:
  `HoldCommandsMySqlIntegrationTest.negativeBalanceOnConfirmRollsBackEverythingAndLeavesTheHoldPending`.
- **Resultado esperado:** se revierte todo, el hold sigue `PENDING`, Mercado recibe `HOLD_REJECTED`
  con `INSUFFICIENT_BALANCE` y queda una línea `CRITICAL` en la auditoría y en el log. Nunca se
  ajusta el saldo en silencio.
- **Responsable:** Accounting (investigar el descuadre; no debería pasar).
- **Estado:** Implementado.
