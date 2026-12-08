# 09 — Consultas de cuenta, historial de monedas, ranking y economía

## Alcance

- `GET .../accounts/me` (STUDENT), `GET .../accounts/{studentId}` (ADMIN, PROFESSOR, GESTOR asignados).
- Ranking `GET /courses/{courseId}/accounts?page&size` (MS + `accounting.account.read`): `student_id`, `total_lives_lost`, `never_lost_a_life`, envoltura `content/page/size/has_next`.
- `GET .../{studentId}/public-detail` (MS).
- Historial de monedas `me/coins-movements`, `{studentId}/coins-movements` (ADMIN); conciliación de monedas.
- Economía: `GET /courses/{courseId}/economy/summary`, `/timeline`, `GET /economy/summary` (organización).
- Monedas movidas a mano: `POST .../coin-grants` y `GET .../coin-grants/policy` (ADMIN, PROFESSOR asignado; flag `app.coins.grant.enabled`, prendido en `prod` y apagado en el perfil base).

## Cobertura existente

`RankingSummaryIntegrationTest`, `RankingSummaryPerformanceIntegrationTest`, `CoinsHistoryIntegrationTest`,
`CoinsReconciliationMySqlIntegrationTest`, `CoinsLedgerReconciliationIntegrationTest`,
`CourseEconomyRepositoryMySqlIntegrationTest` (incluye `bothLedgersCountTheDayInUtcAroundMidnight`,
`thePlatformTotalsAreTheExactSumOfEveryCohort`), `CourseEconomyMovementClassificationTest`.

## Estado de cuenta

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| QRY-01 | E2E-SVC | `total=100`, `reserved=30`, vidas 2/1 reservada | `GET me` | `total_balance=100`, `reserved_balance=30`, `available_balance=70` (calculado, no persistido), `current_lives`, `reserved_lives`, `max_lives` de PAR-12 de la cohorte | P0 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| QRY-02 | E2E-SVC | `total=-20` por reversión | `GET me` | Negativo visible, `available=-20-reserved` | P1 | ✅ `ReadModelsEndToEndMySqlIntegrationTest` |
| QRY-03 | E2E-SVC | Cuenta inactiva con pertenencia vigente | `GET me` | 409 `ACCOUNT_INACTIVE` | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| QRY-04 | E2E-SVC | Cuenta inexistente | `GET me` / staff | `GET me`: 404 `ACCOUNTING_ACCOUNT_PROVISIONING` (se está creando); staff: 404 `ACCOUNT_NOT_FOUND` | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| QRY-05 | E2E-SVC | Cursos caído para PAR-12 | `GET me` | 503 `ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE` | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| QRY-06 | INT | `current_lives > max_lives` (máximo bajado) | `GET me` | Válido, sin error | P2 | ✅ `ReadModelsEndToEndMySqlIntegrationTest` |

## Ranking

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| RNK-01 | E2E-SVC | 3 activas + 1 inactiva en `C1`, 2 en `C2` | Ranking `C1` | Solo 3 activas de `C1`; `never_lost_a_life` = (`total_lives_lost==0`) | P0 | ✅ |
| RNK-02 | E2E-SVC | 1201 cuentas | `size=500` páginas 0..2 | `has_next` true/true/false; sin repetidos ni faltantes; orden estable | P1 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| RNK-03 | E2E-SVC | — | `size` 0 / 1001 (el máximo es 1000) | 400 | P2 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| RNK-04 | INT | 120 alumnos | Ranking | Tiempo bajo umbral (RF-NFR-03) | P2 | ✅ `RankingSummaryPerformance...` (benchmark: `-Dbenchmark=true`; en el build, el plan) |
| RNK-05 | E2E-SVC | Reversión baja `total_lives_lost` a 0 | Ranking | `never_lost_a_life=true` de nuevo | P1 | ✅ `ReadModelsEndToEndMySqlIntegrationTest` |

## Historial de monedas

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| CNH-01 | E2E-SVC | Movimientos de todos los `CoinMovementType` (crédito, 4 débitos, 2 ajustes, reversión) | `me/coins-movements` | Todos visibles con su tipo y signo; orden fijo; montos `DECIMAL(12,2)` | P0 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| CNH-02 | E2E-SVC | — | `from`/`to` en el borde exacto | `from` incluido, `to` excluido | P1 | ✅ |
| CNH-03 | E2E-SVC | Movimientos en `C1` y `C2` del mismo alumno | `C1` | Solo `C1` (nunca mezcla cursos) | P0 | ✅ `AccountQueriesEndToEndMySqlIntegrationTest` |
| CNH-04 | E2E-SVC | ADMIN, alumno sin cuenta | `{studentId}/coins-movements` | 404 `ACCOUNTING_ACCOUNT_NOT_FOUND` y `COINS_HISTORY_QUERY` `REJECTED` (página vacía hasta el 2026-10-28) | P2 | ✅ |
| CNH-05 | INT | Conciliación de monedas con todos los tipos | Corrida | Sin descuadre; descuadre forzado → WARN, nada corregido | P0 | ✅ |

## Economía

Datos: cohorte `C1` con 4 cuentas (3 activas, 1 inactiva), créditos, compras directas, subasta,
meta colectiva (cumplida y forfeit), hold `PENDING`, rectificaciones (crédito y débito), reversiones
(de crédito y de débito), pérdidas de vida, ajustes de pérdida, recuperación. Movimientos repartidos en
3 semanas ISO y uno a las 23:59:59 UTC.

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| ECO-01 | E2E-SVC | `economy/summary` sin ventana | `earned` = créditos ± ajustes − reversiones; `spent` = 4 débitos − reversiones (positivo); `reserved` = holds `PENDING` (no en `spent`); `in_circulation = Σ total_balance = earned − spent` | P0 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-02 | E2E-SVC | Con `from`/`to` | Solo `earned`, `spent`, `lost_total` acotados; `in_circulation`, `reserved`, promedios, `students_without_lives` son la foto actual | P0 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-03 | E2E-SVC | `lost_total` | Cada pérdida cuenta 1 aunque el asiento valga 0; ajustes de recuperación no cuentan | P0 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-04 | E2E-SVC | Cuenta inactiva | En totales y `accounts.total`; fuera de promedios y `students_without_lives` | P1 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-05 | E2E-SVC | Cohorte sin cuentas / sin activas | `NO_DATA` / promedios `null` (nunca 0) | P1 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-06 | E2E-SVC | Respuesta | Sin ningún `student_id` ni id de cuenta | P0 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-07 | E2E-SVC | `timeline` `day`/`week`/`month` | Períodos ISO (`2026-W43`), relleno con ceros solo entre primero y último; orden ascendente; suma de puntos = summary con la misma ventana | P1 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-08 | E2E-SVC | `granularity=year` / `from>to` | 400 `INVALID_QUERY` | P2 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-09 | INT | Escritura concurrente durante la consulta | Foto única: `in_circulation == earned − spent` siempre | P1 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-10 | E2E-SVC | `GET /economy/summary` (ADMIN `ORG_A`) con cohortes en `ORG_A` y `ORG_B` | Solo `ORG_A`; cada total = suma exacta por cohorte; promedios sobre todas las activas; `cohorts.with_accounts` incluye archivadas | P0 | ✅ `OrganizationIsolationEndToEndMySqlIntegrationTest` |
| ECO-11 | E2E-SVC | GESTOR / PROFESSOR | `/economy/summary` | 403 | P1 | ✅ matriz |
| ECO-12 | E2E-SVC | PROFESSOR no asignado / ADMIN de otra organización | `courses/{C}/economy/summary` | 403 | P0 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-13 | E2E-SVC | Cada consulta | Auditoría `COURSE_ECONOMY_QUERY` / `PLATFORM_ECONOMY_QUERY` | P2 | ✅ `CourseEconomyEndToEndMySqlIntegrationTest` |
| ECO-14 | INT | `GET courses/{C}/economy/movements` sin filtros | Monedas, vidas e ítems de la cohorte, del más nuevo al más viejo, cada fila con su `student_id`; otra cohorte u organización nunca entra | P0 | ✅ `CourseMovementsRepositoryMySqlIntegrationTest` |
| ECO-15 | INT | Ítems reservados, liberados o cerrados sin gastar carga | No aparecen (mismos tipos que el historial de ítems del alumno) | P1 | ✅ `CourseMovementsRepositoryMySqlIntegrationTest` |
| ECO-16 | INT | `resource`, `movement_type`, `student_id`, `from`/`to`, página siguiente | Los filtros se suman; un ledger sin ninguno de los tipos pedidos no se lee; el orden se mantiene entre páginas | P1 | ✅ `CourseMovementsRepositoryMySqlIntegrationTest` |
| ECO-17 | API | `movement_type` o `resource` desconocido, `size=101` | 400 `INVALID_QUERY` con el parámetro, sin llamar al caso de uso | P2 | ✅ `CourseEconomyControllerTest` |
| ECO-18 | UNIT | PROFESSOR no asignado | Nada se lee; línea `COURSE_ECONOMY_QUERY` `REJECTED` con `view = MOVEMENTS` | P0 | ✅ `CourseEconomyServiceImplTest` |
| ECO-19 | INT | `economy/summary` | `items` cuenta las instancias de las cuentas activas por estado actual | P2 | ✅ `CourseMovementsRepositoryMySqlIntegrationTest` |
| ECO-20 | INT | `group=transaction`, páginas sucesivas | Cada página trae transacciones enteras (`size` transacciones, salvo la última); los totales cuentan transacciones; cada rectificación y la meta colectiva de cada alumno son transacciones aparte; `transaction_ref` por fila | P1 | ✅ `CourseMovementsByTransactionMySqlIntegrationTest` |
| ECO-21 | INT | `group=transaction` con ventana o filtros | La ventana se aplica a la primera parte (una compra que empezó antes no entra aunque su vida caiga adentro; una que empezó adentro viene completa); una transacción entra si alguna parte cumple el filtro y viene entera | P1 | ✅ `CourseMovementsByTransactionMySqlIntegrationTest` |
| ECO-22 | API | `group` desconocido / `group=Transaction` / sin `group` | 400 `INVALID_QUERY` con `group`; por transacción; por entrada | P2 | ✅ `CourseEconomyControllerTest` |
| ECO-23 | INT | `requested_by` por entrada y con `group=transaction` | Por entrada solo los asientos que hizo esa persona, nunca un ítem; por transacción, la transacción entera de un asiento suyo (la carga devuelta viene con su reversión); con `resource=ITEMS` no trae nada | P1 | ✅ `CourseMovementsRepositoryMySqlIntegrationTest.requestedByKeepsOnlyWhatThatPersonPerformedAndNeverAnItem`, `CourseMovementsByTransactionMySqlIntegrationTest.requestedByListsWholeTheTransactionsWithAnEntryThatPersonPerformed` |

## Monedas movidas a mano

Flag `app.coins.grant.enabled` (prendido en `prod`; el permiso `accounting.coins.grant` ya está en Compose, tpi-system-compose#363). Reglas en
`docs/app_doc/coins-reference.md`, sección 12. Tests: `CoinGrantMySqlIntegrationTest` (escritura real),
`CoinGrantWriterTest`, `CoinGrantServiceImplTest`, `CoinsLedgerManualGrantTest`, `CoinGrantControllerTest` y la
matriz de `EndpointPermissionMatrixTest`.

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| GRT-01 | INT | Cuentas activas en la cohorte | Crédito `SINGLE` o `SELECTED` | Un `MANUAL_GRANT_CREDIT` por alumno con actor, rol y motivo; `BALANCE_CREDITED` en el outbox | P0 | ✅ `CoinGrantMySqlIntegrationTest.aCreditIsWritten` |
| GRT-02 | INT | Saldo con holds `PENDING` | Débito | Solo sobre lo disponible: el alumno sin disponible queda en `skipped`; nunca toca un hold ni deja el saldo negativo ni descuenta una parte | P0 | ✅ `aDebitIsWritten`, `aDebitRespectsWhatIsReserved` |
| GRT-03 | INT | Un alumno inexistente, inactivo o sin saldo | Operación | Ese alumno en `skipped`, el resto sigue; si no queda nadie, 422 sin escribir nada | P0 | ✅ `invalidStudentsStayOut`, `nobodyEligibleWritesNothing`, `aDebitWithNobodyEligibleIsRefused` |
| GRT-04 | INT | Un crédito dejaría un saldo por encima de 9.999.999.999,99 | Operación | 422 `ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW`; nadie recibe nada; el saldo justo en el máximo sí se acepta | P0 | ✅ `anOverflowRefusesTheWholeOperation`, `theMaximumBalanceIsReachable` |
| GRT-05 | INT | Falla después del primer asiento | Operación | Se revierte todo, también el registro del `grant_id` | P0 | ✅ `aFailureAfterTheFirstEntryRollsEverythingBack` |
| GRT-06 | INT | Mismo `grant_id` y mismo pedido / otro pedido | Reintento | 200 con la primera respuesta / 409; dos pedidos a la vez aplican una sola vez | P0 | ✅ `aRetryAnswersTheFirstResult`, `aReusedGrantIdIsAConflict`, `concurrentRequestsApplyOnce` |
| GRT-07 | INT | Cohorte archivada; lista sobre `max-students` | Operación | Rechazo sin ningún asiento; el tope de alumnos se rechaza además sin bloquear ninguna cuenta | P1 | ✅ `anArchivedCohortIsRefused`, `theLimitOfStudentsIsEnforced`; el lock, en `CoinGrantWriterTest.aCohortOverTheLimitIsRefusedWithoutLockingAnyAccount` y `tooManyListedStudentsAreRefusedBeforeReadingAnyAccount` |
| GRT-08 | UNIT | Tope `t08.coin_grants.max_amount` | Monto igual / mayor al tope | Igual pasa (inclusivo), mayor se rechaza | P0 | ✅ `CoinGrantWriterTest` |
| GRT-09 | UNIT | Débito apagado, destino apagado | Operación | Rechazo con su código, línea de auditoría y métrica | P1 | ✅ `CoinGrantWriterTest`, `CoinGrantServiceImplTest` |
| GRT-10 | UNIT | `concept` de la lista / `OTHER` | Operación | El `label` o el texto propio va al ledger; `OTHER` sin `reason` y otro concepto con `reason` son 400 | P1 | ✅ `CoinGrantServiceImplTest` |
| GRT-11 | INT | Cuenta de otra organización | Operación | Se lee como inexistente: sin otro alumno, 422 `NO_ELIGIBLE_STUDENTS` y nada escrito | P0 | ✅ `anotherOrganizationReadsAsMissing` |
| GRT-12 | API | STUDENT o GESTOR; PROFESSOR no asignado | `POST coin-grants` | 403 sin llegar al caso de uso / rechazo de Cursos | P0 | ✅ `CoinGrantControllerTest`, matriz; ⬜ PROFESSOR no asignado por HTTP con MySQL y Cursos simulado |
| GRT-13 | INT | Índice `uq_coins_ledgers_manual_grant` | Segundo asiento del mismo `grant_id` y cuenta | La base lo rechaza | P1 | ✅ `theIndexIsTheLastDefense` |
| GRT-14 | E2E-MESH | Flag prendido, permiso declarado, `authz.mode=on` | `POST` de un PROFESSOR asignado de punta a punta | 201 en snake_case, asiento, outbox y fila en `audit_entries` | P1 | ⬜ pendiente: runbook con Compose y Users reales (el permiso ya está en Compose, #363) y los packs de Users revisados (B3 de las notas de adopción) |
