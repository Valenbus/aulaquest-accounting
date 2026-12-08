# 07 — Vidas: compra, disponibilidad, historial y conciliación

## Alcance

- Compra (`LIFE_PURCHASE_CONFIRMED` en `market.events`): `LIFE_PURCHASE_CREDIT` truncado en `max_lives`
  (PAR-12 por `prefetch` antes de la transacción). Cuenta inexistente/inactiva → `LIFE_PURCHASE_REJECTED`.
- `GET .../{studentId}/lives-availability` (MS+scope o ADMIN), para el Gate de Roadmap.
- Historial `.../me/lives-movements` y `.../{studentId}/lives-movements` (ADMIN).
- Conciliación `GET .../lives-reconciliation` (ADMIN) y `LivesReconciliationJob` (04:30 UTC).
- `GET /life-holds/{id}` (MS+scope).

## Cobertura existente

`LivesPurchaseIntegrationTest`, `LivesPurchaseDispatchIntegrationTest`, `LivesHistoryIntegrationTest`,
`LivesReconciliationIntegrationTest`, `LivesLedger*`, `LivesOutboxAtomicityMySqlIntegrationTest`,
`LivesCycleEndToEndMySqlIntegrationTest`, `LifeHold*`.

## Casos — compra

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| LIV-01 | INT-K | `current=1`, `max=3` | Compra de 1 | `LIFE_PURCHASE_CREDIT +1`, `LIFE_CREDITED` | P0 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| LIV-02 | INT | `current=2`, `max=3` | Compra de 3 | Asiento con **delta real +1** (no el pedido) | P0 | ✅ |
| LIV-03 | INT | `current=3` (o 4 por máximo bajado) | Compra | Asiento de cantidad 0; nunca baja vidas | P0 | ✅ `purchaseAtMaximumRecordsZero`, `accountAboveMaximumIsNotClamped` |
| LIV-04 | INT-K | Cuenta inexistente / inactiva | Compra | `LIFE_PURCHASE_REJECTED` con `correlation_id`; nada acreditado; reentrega no publica un segundo rechazo | P1 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| LIV-05 | INT-K | Cursos caído en el prefetch | Compra | Rollback; reintentos ×3 (con Cursos caído, espera creciente hasta 60 s); DLT; responde `LIFE_PURCHASE_REJECTED` con `TECHNICAL_FAILURE` (#508) | P0 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| LIV-06 | INT-K | Mismo `event_id` | Reentrega | Una sola acreditación | P0 | ✅ `InboundWireKafkaMySqlIntegrationTest` |
| LIV-07 | INT | `cache-ttl=PT0S` y PAR-12 cambia entre compras | 2 compras | La 2.ª usa el valor nuevo | P2 | ✅ `CourseLifeParametersServiceTest` (`aZeroOrNegativeTtlTurnsTheCacheOff`) |
| LIV-08 | INT-K | Payload sin `student_id` / cantidad ≤ 0 | Compra | DLT sin reintentos (mal formado) | P1 | ✅ `InboundWireKafkaMySqlIntegrationTest` |

## Casos — consultas

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| LIV-20 | E2E-SVC | `lives-availability` como Roadmap con scope | Solo `current_lives` y `reserved_lives`, en snake_case; sin scope 403; ADMIN 200; ALUMNO 403 | P1 | ✅ |
| LIV-21 | E2E-SVC | `lives-availability` con Cursos caído | 200: esta consulta nunca llama a Cursos, a propósito (una caída no debe frenar el inicio de un desafío) | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| LIV-22 | E2E-SVC | Historial con `size=101` / `from` sin zona / `from>to` | 400 | P1 | ✅ |
| LIV-23 | E2E-SVC | Historial con 25 movimientos de tipos variados (inicial, deduct, recovery, compra, reversión, ajustes de rectificación) | Orden fijo, paginado, `from` incluido / `to` excluido, cada `movement_type` visible | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| LIV-24 | E2E-SVC | Historial `/me` sin cuenta | 404 `ACCOUNTING_ACCOUNT_PROVISIONING` (página vacía hasta el 2026-10-28) | P2 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| LIV-25 | E2E-SVC | Historial con solo `app.lives.history.enabled=true` | 404 (requiere también `queries-enabled`) | P2 | ✅ `LivesHistoryContextTest` |
| LIV-26 | E2E-SVC | `GET /life-holds/{id}` | Estado sin `expires_at`; inexistente 404 | P1 | ✅ |

## Casos — conciliación

| ID | Nivel | Dado | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| LIV-30 | INT | Cuentas con historia completa (incluye rectificaciones y reversiones con asiento 0) | Sin descuadres: `current_lives = SUM(quantity)`; `total_lives_lost = DEDUCT + LOSS_ADJ_DEBIT − LOSS_ADJ_CREDIT − reversiones de pérdida` | P0 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| LIV-31 | INT | Cuenta con `current_lives` alterado a mano | Una línea WARN por descuadre, **nada se corrige**; endpoint lo reporta | P0 | ✅ |
| LIV-32 | INT | `current_lives > max_lives` por baja del máximo | **No** es descuadre | P1 | ✅ `ReadModelsEndToEndMySqlIntegrationTest` |
| LIV-33 | E2E-SVC | `batchSize` 0 / 501 | 400 | P2 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
