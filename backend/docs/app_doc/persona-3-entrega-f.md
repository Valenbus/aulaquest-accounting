# Persona 3 — Entrega F: conciliación de vidas (y dónde quedó la reversión)

## Alcance

La Entrega F del plan tiene dos partes. **Esta entrega implementa solo la conciliación.** La reversión de vidas no se implementa: `CLAUDE.md` la deja en Fase 2, junto con el caso `ATTEMPT_CANCELED` / `CHALLENGE_ABORTED`, y pide hacer las dos partes (monedas por evento y vidas) juntas.

**Actualización (2026-10-01, Entrega G):** `CHALLENGE_ABORTED` ya no es parte de la reversión. Desde el contrato con Motor del 2026-09-27 es una liberación de hold, porque el intento anulado nunca se liquidó. Lo que sigue en Fase 2 es revertir un intento **ya liquidado**: hoy no tiene disparador, y monedas, vidas e ítems se implementan juntos. La reversión de vidas no se va a hacer en este momento (decisión del 2026-10-01).

**Actualización (2026-10-21, PR #356):** la reversión de vidas ya existe, como parte de la reversión de un intento ya liquidado. Ver "Reversión de vidas" al final.

La conciliación se armó en dos PR:
- La primera (Entrega F) dejó el diagnóstico por cuenta y por cohorte.
- La PR #34 (G12-HU04b) agregó el job programado sobre todas las cuentas, el reporte para ADMIN y la foto consistente frente a escrituras concurrentes.

Las correcciones de la review de la #34 (validar `batch-size` al arrancar y quitar los valores por defecto del código) llegaron después, en `fix/lives-reconciliation-job-review`.

## Archivos

| Archivo | Qué es |
|---|---|
| `services/lives/LivesReconciliationService.java` + `services/impl/lives/LivesReconciliationServiceImpl.java` | Diagnóstico por cuenta (`reconcileAccount`), por cohorte (`reconcileCohort`) y de todas las cuentas (`reconcileAll`). |
| `services/impl/lives/LivesReconciliationJob.java` | Corrida programada de `reconcileAll` (PR #34). |
| `controllers/lives/LivesReconciliationController.java` | Reporte de una cohorte, solo para ADMIN (PR #34). Delega en `requestCohortReport`, que concilia y audita el pedido en el servicio. |
| `dtos/lives/LivesReconciliationResult.java` | Resultado por cuenta: valores observados, reconstruidos y diferencias por separado. |
| `dtos/lives/LivesReconciliationStatus.java` | `CONSISTENT`, `DISCREPANCY` o `INCONCLUSIVE`. |
| `dtos/lives/LivesCohortReconciliationReport.java` | Resultado de toda una cohorte. |
| `dtos/lives/LivesReconciliationRunSummary.java` | Resumen de una corrida del job: totales por estado, cuentas marcadas, inicio y fin (PR #34). |
| `exceptions/lives/InvalidLivesReconciliationRequestException.java` | Lote fuera de rango en el reporte: `400 INVALID_QUERY` (PR #34). |
| `repositories/lives/LivesLedgerRepository.java` / `JpaLivesLedgerRepository.java` | Dos lecturas nuevas: `sumQuantity` y `sumNetLivesLost`. |
| `AccountAccessService.findAccountIds(after, limit)` (Persona 1) | Recorrido global por keyset, con cuentas activas e inactivas. Lo necesita el job (PR #34). |
| `services/impl/lives/LivesReconciliationMetrics.java` | Métricas de la conciliación (G12-HU83): corridas, cuentas, descuadres, duración y última corrida. Ver "Métricas". |
| `test/.../lives/LivesReconciliationIntegrationTest.java` | 13 tests contra MySQL 8. |
| `test/.../lives/LivesReconciliationJobTest.java` | Tests unitarios del job, con sus métricas de corrida. |
| `test/.../lives/LivesReconciliationJobWiringTest.java` | Cuándo se crea el job (los dos flags) y que `main` lo traiga prendido. |
| `test/.../lives/LivesReconciliationMetricsTest.java` | Nombres, tags y series de las métricas, que son el contrato con Grafana. |

## Configuración

En el código, todo está apagado por defecto. En `application.properties` se usa el mismo criterio que en monedas. El reporte para ADMIN se prendió en la Entrega G (2026-10-01). La corrida programada se prendió el 2026-10-07 (G12-HU83 T01), cuando monedas prendió la suya (#121).

| Propiedad | Valor en `application.properties` | Qué hace |
|---|---|---|
| `app.lives.reconciliation.enabled` | `true` | Prende el servicio y el reporte para ADMIN. |
| `app.lives.reconciliation.job-enabled` | `true` | Prende además la corrida programada. El job necesita los dos flags. |
| `app.lives.reconciliation.cron` | `0 30 4 * * *` (UTC) | Horario de la corrida, fuera de los picos de uso. |
| `app.lives.reconciliation.batch-size` | `200` | Cuentas por lote, de 1 a 500. |
| `spring.task.scheduling.pool.size` | `4` | Una corrida larga no frena al relay del outbox, que comparte el scheduler. |

`cron` y `batch-size` **no tienen valor por defecto en el código**. Si el job está prendido y falta alguna de las dos, o `batch-size` está fuera de 1 a 500, el servicio no arranca, en vez de fallar en cada corrida nocturna. El `application.properties` de test no las trae, así que cada test que prende el job las declara.

## Fórmulas

- **currentLives** = `SUM(quantity)` de todos los asientos de la cuenta, incluidos los de cantidad cero, los originales revertidos y sus reversiones. La base es cero antes de `INITIAL_CREDIT`, no el `initialLives` actual de PAR-12. No se usa `maxLives`: una cuenta que quedó por encima de un máximo que Backoffice bajó sigue siendo consistente si el ledger la respalda (PR #33).
- **totalLivesLost** = magnitud de los `CHALLENGE_DEDUCT` menos **una** pérdida por cada `LIFE_REVERSAL` cuyo original, en el mismo ledger y la misma cuenta, es un `CHALLENGE_DEDUCT` (PR #356). Se resta 1 y no la `quantity` de la reversión, porque esa `quantity` puede valer 0 si la cuenta estaba en el máximo y la pérdida igual se olvida. Las compras, las recuperaciones, el crédito inicial y las reversiones de créditos no cuentan. El original se busca dentro del ledger, nunca en `life_holds`.
- `reservedLives` no se concilia, porque depende de `life_holds` (Persona 6).

Estas fórmulas valen para el modelo actual: pérdidas de `-1`, reversiones truncadas en el máximo (PR #356) y sin cadenas (una reversión no se revierte, lo exige `LivesLedgerEntryEntity.reversal`). Si se aprueban reversiones encadenadas, hay que revisarlas.

## Resultado

- `CONSISTENT`: los dos contadores coinciden.
- `DISCREPANCY`: al menos uno no coincide. El detalle dice cuál (`currentLives`, `totalLivesLost` o los dos) y las diferencias se informan por separado.
- `INCONCLUSIVE`: la cuenta no tiene `INITIAL_CREDIT` (historial incompleto: no se inventa una diferencia corregible) o falló la lectura. Un fallo no es una discrepancia.

**Nunca corrige un contador.** Cada resultado que no es `CONSISTENT` deja una línea `WARN` con una etiqueta fija que se puede buscar: `LIVES_RECONCILIATION_DISCREPANCY` o `LIVES_RECONCILIATION_INCONCLUSIVE`. La línea incluye cuenta, alumno, curso y, para cada contador, el valor observado y el reconstruido. No se armó otro sistema de alertas.

## Foto consistente

Cada cuenta se concilia en su propia transacción corta (`TransactionTemplate`, porque una auto-invocación saltearía `@Transactional`), en **READ COMMITTED** y en el mismo orden que monedas:

1. `AccountAccessService.lockById` (`SELECT ... FOR UPDATE`) sobre la cuenta.
2. Después, las sumas del ledger.

Mientras la conciliación tiene el lock, ningún asiento de vidas de esa cuenta puede confirmarse, porque toda escritura de vidas toma primero ese lock. Así, contadores y sumas salen del mismo momento. Una liquidación en curso sobre esa cuenta tiene el lock y la conciliación la espera.

**Por qué READ COMMITTED (PR #34):** con el nivel por defecto de InnoDB (REPEATABLE READ), `lockById` lee la cuenta sin lock antes de su `FOR UPDATE`. Esa primera lectura fijaba la foto de las sumas antes de esperar el lock, y el test de concurrencia mostró falsas discrepancias. En READ COMMITTED cada lectura ve lo confirmado hasta ese momento, así que las sumas, leídas con el lock ya tomado, coinciden con los contadores bloqueados.

Se bloquea una cuenta por vez, nunca el curso entero ni todas las cuentas.

### Recorridos

- `reconcileCohort(courseCohortId, batchSize)` recorre una cohorte en lotes con `findAccountIdsByCohort` (keyset, hasta 500), incluidas las cuentas inactivas y sin mezclar cohortes.
- `reconcileAll(batchSize)` recorre todas las cuentas con `findAccountIds` (keyset global) y devuelve un `LivesReconciliationRunSummary`.

En los dos, un fallo en una cuenta queda como `INCONCLUSIVE` y el recorrido sigue. Un `batchSize` fuera de 1 a 500 se rechaza.

## Job programado

`LivesReconciliationJob` (el `LivesReconiliationJob` del modelo, §2.a) corre `reconcileAll` con el `cron` configurado, en UTC:
- La corrida lleva su propio `requestId` en el MDC (`lives-reconciliation-<uuid>`), porque sin request HTTP no hay `traceparent` para juntar sus líneas de log. Lo limpia al terminar, aunque la corrida falle.
- Al final deja una línea `INFO` con los totales: cuentas revisadas, consistentes, con discrepancia y no concluyentes.
- Solo diagnostica: nunca corrige.

El scheduler lo habilita `MessagingSchedulingConfig`. El job necesita además sus dos flags (`enabled` y `job-enabled`).

## Métricas

Salen por `/actuator/prometheus`, en el puerto de management (`8091`), con la convención del plan de Bruno (S5): nombres `accounting.lives.reconciliation.*` y tags de pocos valores, nunca una cuenta ni un alumno. Siguen el esquema de la conciliación de monedas (`CoinsReconciliationMetrics`, #121). El código está en `LivesReconciliationMetrics`. Todas las series se registran en 0 al arrancar, para que `increase()` vea el primer evento de cada pod.

| Métrica (como la ve Prometheus) | Tipo | Tags | Qué mide | Dónde se mide |
|---|---|---|---|---|
| `accounting_lives_reconciliation_discrepancies_total` | counter | `result`: `discrepancy`, `inconclusive` | Cada cuenta que deja una línea `LIVES_RECONCILIATION_*`: la del job y la del reporte del ADMIN. Solo diagnostica: nunca corrige | `LivesReconciliationServiceImpl`, junto a la línea `WARN` |
| `accounting_lives_reconciliation_runs_total` | counter | `result`: `completed`, `failed` | Cada corrida del job | `LivesReconciliationJob` |
| `accounting_lives_reconciliation_accounts_total` | counter | `result`: `consistent`, `discrepancy`, `inconclusive` | Cuentas que recorrió cada corrida completa del job | `LivesReconciliationJob` |
| `accounting_lives_reconciliation_duration_seconds` | timer | — | Duración de cada corrida completa | `LivesReconciliationJob` |
| `accounting_lives_reconciliation_last_run_seconds` | gauge | — | Segundos epoch del final de la última corrida, termine como termine; 0 si no hubo | `LivesReconciliationJob` |

Para leerlas bien:
- **Los descuadres se cuentan donde sale la alerta**, no en el resumen del job, así que suman igual si los detecta el job o el reporte del ADMIN, y nunca dos veces. Por eso `discrepancies` puede crecer sin que haya corrido el job.
- **`accounts` es solo del job:** el reporte del ADMIN no la mueve.

Paneles: fila **Vidas** del dashboard "Accounting" (`docs/observability/grafana/accounting-dashboard.json`, G12-HU83 T04): "Última conciliación", "Descuadres (24 h)", "Corridas de la conciliación" y "Duración de la conciliación", con las mismas consultas que la conciliación de monedas y filtradas por `{job="$job"}`. La plataforma lo provisiona desde `tpi-system-compose`. Consultas de referencia:

| Panel | Consulta |
|---|---|
| Descuadres de vidas | `sum by (result) (increase(accounting_lives_reconciliation_discrepancies_total[1d]))` |
| Corridas del job | `sum by (result) (increase(accounting_lives_reconciliation_runs_total[1d]))` |
| Cuentas por corrida | `sum by (result) (increase(accounting_lives_reconciliation_accounts_total[1d]))` |
| Duración de la corrida | `rate(accounting_lives_reconciliation_duration_seconds_sum[1d]) / rate(accounting_lives_reconciliation_duration_seconds_count[1d])` |
| Hace cuánto corrió | `time() - accounting_lives_reconciliation_last_run_seconds` |

**Para alertar:** si `discrepancies` con `result="discrepancy"` crece, hay una cuenta cuyas vidas no explica el ledger, y la corrección solo la puede hacer un ADMIN. Si `time() - accounting_lives_reconciliation_last_run_seconds` supera un día y unas horas, el job no está corriendo. Si crece `runs` con `result="failed"`, el job se corta.

## Reporte para ADMIN

`GET ${app.api.private-path}/courses/{courseId}/lives-reconciliation?batchSize=` concilia la cohorte a pedido, con el mismo servicio que el job, y devuelve el `LivesCohortReconciliationReport`.

- Es de solo lectura: no corrige nada.
- `@PreAuthorize("hasRole('ADMIN')")`: ALUMNO y PROFESOR reciben `403`, y sin identidad `401`.
- `batchSize` es opcional (`200` si no se manda) y va de 1 a 500. Fuera de rango responde `400 INVALID_QUERY`. Una cohorte sin cuentas devuelve un reporte vacío.
- Existe solo con `app.lives.reconciliation.enabled=true`.

## Pruebas

| Caso del plan (grupo H) o de la HU04b | Test |
|---|---|
| H.72, H.73, H.75: el inicial, la compra de cero y las pérdidas reconstruyen los dos contadores | `consistentAccount` |
| H.74: una pérdida revertida se compensa en los dos contadores | `revertedLossIsCompensated` |
| H.76 y H.78: detecta una diferencia de `currentLives` y no corrige | `detectsCurrentLivesDiscrepancy` |
| H.77 y H.78: detecta una diferencia de `totalLivesLost` aunque `currentLives` coincida | `detectsLostDiscrepancyAlone` |
| H.80: historial incompleto | `missingInitialCreditIsInconclusive` |
| Recorrido por cohorte en lotes, inactivas incluidas, sin mezclar | `reconcilesWholeCohortInBatches` |
| HU04b T01: el job recorre todas las cohortes en lotes, marca las discrepancias y no corrige | `reconcilesEveryCohortInBatches` |
| HU04b T03: una discrepancia deja el `WARN` con los dos valores de cada contador | `discrepancyLogsAnAlertWithBothValues` |
| HU04b T03: ADMIN recibe el reporte de la cohorte, sin correcciones | `adminReadsCohortReport` |
| HU04b T03: el reporte es solo para ADMIN (`403` / `401`) | `reportIsAdminOnly` |
| Lote inválido (`400`) y cohorte vacía | `rejectsInvalidBatchAndReportsEmptyCohort` |
| H.79 / HU04b T06: la conciliación en paralelo no bloquea ni rechaza pérdidas, compras ni reservas, y no da falsos positivos | `reconciliationDoesNotBlockLifeOperations` |
| Job: delega con el lote configurado, marca el `requestId` y lo limpia aunque falle | `LivesReconciliationJobTest` |
| Job: un `batch-size` fuera de 1 a 500 impide crearlo | `LivesReconciliationJobTest.rejectsBatchSizeOutOfRange` |
| HU83 T05: un descuadre suma en `accounting.lives.reconciliation.discrepancies` sin corregir ninguna cuenta (MySQL) | `LivesReconciliationIntegrationTest.discrepancyIsCountedAndNothingIsCorrected` |
| HU83 T01: el job se crea solo con los dos flags, y `main` los trae prendidos | `LivesReconciliationJobWiringTest` |
| HU83: la corrida completa y la fallida cuentan sus métricas | `LivesReconciliationJobTest.delegatesWithConfiguredBatchSize`, `clearsMdcOnFailure` |
| HU83: nombres, tags y series en 0 desde el arranque; una cuenta consistente no es una alerta | `LivesReconciliationMetricsTest` |

## Reversión de vidas

Hasta la PR #356 esta sección listaba lo pendiente de Fase 2. Quedó así:

- **Disparador y servicio.** `CHALLENGE_REVERSED` de Motor, que pide un profesor o un ADMIN sobre un intento ya liquidado. Monedas, vida e ítems se revierten juntos en una transacción READ COMMITTED (`ChallengeAttemptReverser`). La parte de vidas es `LifeReversalServiceImpl.reverseAttemptEntry` y el asiento lo escribe `LivesLedgerWriteService.recordReversal` (PR #344). No hay endpoint. Detalle en `docs/accounting-modelo.md`, 4.b.b.f.
- **La contradicción del modelo** (reversión exacta contra el recorte a `[0, max]`) se resolvió el 2026-10-21 (decisión de Flor): la `quantity` es el cambio efectivo. Revertir una pérdida devuelve `max(0, min(1, maxLives − currentLives))` vidas y baja `totalLivesLost` en 1 igual; revertir una recuperación quita 1 vida entera y se rechaza con `REVERSAL_BLOCKED_BY_PENDING_HOLDS` si dejaría `currentLives` por debajo de `reservedLives` o de 0.
- **`performed_by_actor_id`** sale de `requested_by` del evento, con `performed_by_actor_role` `PROFESSOR` o `ADMIN` (`requested_by_role`). Accounting confía en Motor y no verifica que sea un profesor.
- **Conciliación:** las fórmulas de arriba ya contemplan la reversión truncada.

Límites que siguen abiertos, sin decisión del equipo (no resolverlos por cuenta propia):

- Revertir una recuperación con `currentLives = 0` y sin holds responde `REVERSAL_BLOCKED_BY_PENDING_HOLDS` aunque no haya ningún hold: la columna no admite vidas negativas y no hay un motivo propio.
- No existe un pedido directo de reversión de vidas por ADMIN, como `COIN_LEDGER_REVERSAL_REQUESTED` en monedas. Ningún requisito lo pide.
