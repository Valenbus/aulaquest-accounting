# 11 — Jobs, auditoría, retención, salud y métricas

## Alcance

Jobs: `CoinsReconciliationJob` (04:00 UTC), `LivesReconciliationJob` (04:30), `CoinHoldExpirationScheduler`,
`OutboxRelay`, `OutboxCleanupJob`, `OutboxBacklogMetricsJob`, `AuditTableSizeMetricsJob`, `AuditRetentionJob`
(05:30, PAR-16 de Backoffice), `AccountArchiveRecoveryDispatcher`, `KafkaTopicCheck`.
Auditoría: `AuditLogger` → log + `audit_entries`; `GET .../{studentId}/audit-trail` (ADMIN).
Salud: `GET /api/accounting/public/ping`, Actuator en 8091.

## Cobertura existente

`AuditRetentionMySqlIntegrationTest`, `AuditTableSizeMetricsMySqlIntegrationTest`,
`AuditTrailCorrelationMySqlIntegrationTest`, `JdbcAuditEntry*`, `AuditLoggerSingleWriterTest`,
`GrafanaDashboardTest`, `ExhaustedPoolHealthMySqlIntegrationTest`, `MysqlTimeoutsIntegrationTest`,
tests de conciliación (ver 07 y 09).

## Auditoría

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| AUD-01 | E2E-SVC | Flujo crítico (liquidación, compra, reversión, equipar) seguido de `GET audit-trail` | Las líneas aparecen con actor, acción, resultado, `trace_id`, `request_id`; más nueva primero | P1 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| AUD-02 | E2E-SVC | Cada consulta al audit-trail | Su propia `AUDIT_TRAIL_QUERY` aparece en la siguiente | P2 | ✅ |
| AUD-03 | INT | `record` dentro de una transacción que se revierte | La línea no queda en `audit_entries` | P0 | ✅ `ItemConsumptionAuditRollback...` |
| AUD-04 | INT | `recordNow` (rechazos en transacción propia) | Queda aunque la del negocio se revierta | P1 | ✅ `recordNowSurvivesTheRollbackOfTheCaller` |
| AUD-05 | INT | Falla el insert en `audit_entries` | El llamador no se entera; el negocio confirma | P0 | ✅ `aFailedInsertDoesNotRollBackTheCaller` |
| AUD-06 | E2E-SVC | Línea de un job de cohorte (sin cuenta) | No sale en el audit-trail de un alumno | P2 | ✅ |
| AUD-07 | INT | Ninguna línea contiene texto libre de Motor ni listas de ids (equipar) | Verificación de contenido | P1 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| AUD-08 | E2E-SVC | ADMIN de otra organización | audit-trail | Página vacía/404 sin filtrar datos | P0 | ✅ `OrganizationIsolationEndToEndMySqlIntegrationTest` |

## Retención

| ID | Nivel | Dado | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| RET-01 | INT | Cohorte archivada `COMPLETED` hace > PAR-16 años, sin cuentas activas | Borra filas `*_audit` y `audit_entries` de esas cuentas en lotes de `batch-size`; ledgers intactos | P0 | ✅ |
| RET-02 | INT | Igual pero con una cuenta reactivada (`is_active=true`) | No borra nada | P0 | ✅ |
| RET-03 | INT | Job `PENDING` / dentro del plazo | No borra | P0 | ✅ `readsOnlyCompletedArchivesOldestFirst` |
| RET-04 | INT | Backoffice caído / PAR-16 inválido | No borra; sin default | P0 | ✅ `unreachableBackofficeDeletesNothing`, `invalidParametersDeleteNothing` |
| RET-05 | INT | Tablas excluidas (`outbox_events_audit`, `processed_events_audit`, `life_parameters_audit`, líneas sin cuenta) | Nunca se tocan | P0 | ✅ `everyAuditTableIsCoveredOrExcluded` |
| RET-06 | INT | Dos corridas simultáneas | Idempotente (a lo sumo línea de auditoría duplicada) | P2 | ✅ `AuditRetentionConcurrencyMySqlIntegrationTest` |

## Jobs y salud

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| JOB-01 | INT | `scheduling-enabled=false` | Ningún `@Scheduled` corre; outbox no publica | P2 | ✅ `MessagingStartupSwitchesTest` |
| JOB-02 | Carga manual | Conciliaciones con miles de cuentas | Transacción corta por cuenta, READ COMMITTED, solo WARN; las operaciones concurrentes terminan | P1 | ✅ `LivesReconciliationBenchmark` con 2000 cuentas para vidas y monedas, 10 compras concurrentes y límites de tiempo; `reconciliationDoesNotBlockCoinOperations` cubre escritura de monedas concurrente a menor escala. No corre en `mvn test` salvo `-Dtest=LivesReconciliationBenchmark` |
| JOB-03 | INT | Archivado `PENDING` al reiniciar o al vencer `app.accounts.archive-retry-fixed-delay` | `AccountArchiveRecoveryDispatcher` lo reintenta; una cuenta fallida no impide procesar las siguientes y el job solo termina cuando no quedan cuentas sin archivar | P0 | ✅ `partialArchiveResumesAfterRestartWithoutRepeatingCompletedAccount`, `AccountArchivePeriodicRetryTest`, `AccountArchiveWorkerTest.aFailedAccountDoesNotPreventFollowingAccountsAndLeavesJobPending` |
| HLT-01 | E2E-SVC | `GET /public/ping` sin headers | 200 `{status: UP}` sin datos; con DB caída `DOWN` | P1 | ✅ `PublicHealthControllerTest` (`unhealthyServiceAnswers503`) y `ExhaustedPoolHealthMySqlIntegrationTest` |
| HLT-02 | INT | Pool agotado | Health no `DOWN` por algo que no impide HTTP; 503 `SERVICE_BUSY` con `Retry-After` | P1 | ✅ |
| HLT-03 | INT | Lock no conseguido a tiempo | 503 `RESOURCE_BUSY` con `Retry-After` | P1 | ✅ `ChallengeReservationConcurrencyMySqlIntegrationTest`, `LockContentionErrorResponseTest` |

## Métricas

| ID | Verificación | Prio | Estado |
|---|---|---|---|
| MET-01 | Ninguna métrica `accounting.*` tiene tag con id (`studentId`, `holdId`, ...) — recorrer el registry tras correr los escenarios de 99 | P1 | ✅ `ReadModelsEndToEndMySqlIntegrationTest` |
| MET-02 | Las métricas de liquidación cuentan después del commit (no en rollback) | P1 | ✅ |
| MET-03 | Cada métrica del catálogo tiene panel en el dashboard | P2 | ✅ `GrafanaDashboardTest` |
