# 01 — Ciclo de vida de la cuenta (`courses.events`) + PAR-12 desde Cursos

## Alcance

- `STUDENT_ENROLLED` → alta (cuenta + `INITIAL_CREDIT` de vidas con el `initial_lives` de PAR-12 de la cohorte) o **reactivación** si ya existía.
- `STUDENT_UNENROLLED` → baja lógica reversible (`STUDENT_UNENROLLED`), libera holds de monedas y vidas, ítems `EQUIPPED`/`RESERVED` → `AVAILABLE`, `reserved_* = 0`, sin asiento.
- `COURSE_COHORT_ARCHIVED` → trabajo en `cohort_archive_jobs` (`OPEN → PENDING → COMPLETED`), baja masiva definitiva (`COURSE_ARCHIVED`), lock por cuenta; recuperación al arrancar y cada 5 minutos (`AccountArchiveRecoveryDispatcher`); guard que rechaza altas en cohorte archivada.
- Eventos ajenos (`PROFESSOR_ASSIGNED`, `PROFESSOR_UNASSIGNED`, otros) se ignoran y confirman.
- PAR-12: `GET /api/course/course-cohorts/{id}/parameters/PAR-12` antes de la transacción (`freshForCohort`).

Clases: `CoursesEventsListener`, `AccountLifecycleServiceImpl`, `AccountArchiveUnitImpl`, `CoinHoldDeactivationAdapter`, `LifeHoldDeactivationAdapter`, `CourseLifeParametersClient`, `LifeParametersProvider`.

## Cobertura existente

`CoursesEventsListenerIntegrationTest`, `AccountDeactivationMySqlIntegrationTest` (carreras baja/alta y baja/hold), `CoinHoldDeactivationMySqlIntegrationTest`, `AccountInventoryLifecycleIntegrationTest`, `ArchivedAccountProvenanceMySqlIntegrationTest`, `CohortLivesOutsideTransactionMySqlIntegrationTest`.

## Datos base

- Organización `ORG_A` (TUP) y `ORG_B`. Cohorte `C1` (PAR-12 `{initial_lives:3, max_lives:5}`), cohorte `C2` (override `{2,2}`).
- Alumno `S1`, `S2`. Stub de Cursos para PAR-12 (respuesta OK, 403, 404, timeout, cuerpo inválido).

## Casos

### Alta

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| ACC-01 | INT-K | No existe cuenta `S1/C1`; Cursos responde `{3,5}` | `STUDENT_ENROLLED` válido con `organization_id` | Cuenta activa con `current_lives=3`, `total_balance=0`; 1 asiento `INITIAL_CREDIT` +3; outbox `LIFE_CREDITED` con `never_lost_a_life=true`; `processed_events` registrado; offset confirmado | P0 | ✅ `enrollmentOpensAccountWithCohortLives`, `StudentJourneyEndToEndMySqlIntegrationTest` |
| ACC-02 | INT | Cohorte `C2` con override `{2,2}` | Alta | `current_lives=2` (se usa `value.initial_lives`, nunca default) | P0 | ✅ `LivesCycleEndToEnd...` (PAR-12 2/3, distinto del default) |
| ACC-03 | INT-K | Cursos caído / 403 / 404 / cuerpo con `initial>max` / `key` ≠ PAR-12 / `course_cohort_id` distinto | Alta | No se crea cuenta, **no** se registra idempotencia, 3 reintentos (2000 ms) y `courses.events.DLT` (con Cursos caído, espera creciente de 60 s más lo que dure cada intento); `WARN PAR-12 GET to Courses failed` o `...rejected` | P0 | ✅ `CourseLifeParametersClientTest` (cada respuesta inválida) y `enrollmentWithoutCoursesParametersEndsInDeadLetterTopic` (por broker) |
| ACC-04 | INT | Cursos lento (> read timeout 5 s) | Alta | No hay conexión de base tomada mientras espera (pool intacto) | P2 | ✅ `CoursesEventsListenerIntegrationTest.coursesIsAskedWithoutAnOpenTransaction` |
| ACC-05 | INT-K | Mismo `event_id` dos veces | Alta | Una sola cuenta, un solo `INITIAL_CREDIT`, segundo mensaje descartado sin llamar a Cursos | P0 | ✅ `redeliveryDoesNotDuplicate` |
| ACC-06 | INT | Otro `event_id`, misma matrícula ya activa | Alta | No duplica cuenta (`UNIQUE student+course`), no hay segundo `INITIAL_CREDIT`, no consulta Cursos | P0 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-07 | INT | Cohorte con trabajo de archivado aceptado | Alta | Rechazada por el guard; sin cuenta | P1 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-08 | INT-K | Payload sin `student_id` / ids no UUID / sobre en camelCase | Alta | DLT, sin escritura (que no se reintenta lo fija `MalformedInboundFailuresTest`; el broker no lo cuenta en este listener) | P1 | ✅ `invalidEnrollmentEndsInDeadLetterTopic`, `CoursesEventsMalformedKafkaIntegrationTest` |
| ACC-09 | INT-K | Sin `organization_id` | Alta | DLT (desde #405 no hay ventana de legado ni organización por defecto) | P1 | ✅ `CoursesEventsMalformedKafkaIntegrationTest` |
| ACC-11 | INT | Cuenta activa con otro `enrollment_id` | Alta | `AccountEnrollmentConflictException`: nada cambia; el evento se reintenta y va al DLT | P1 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-10 | INT | `created_user` | Alta | Guarda el `producer` del evento (comportamiento actual, pendiente de definición: documentar en el test) | P2 | ⏸ indefinido |

### Baja

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| ACC-20 | INT-K | Cuenta con 2 coin holds `PENDING`, 1 life hold `PENDING`, ítems `EQUIPPED` y `RESERVED` | `STUDENT_UNENROLLED` | `is_active=false`, `deletion_reason=STUDENT_UNENROLLED`, `deleted_datetime` poblado; holds `RELEASED/ACCOUNT_DEACTIVATED`; `reserved_balance=0`, `reserved_lives=0`; `total_balance`, `current_lives`, `total_lives_lost` sin cambio; ítems → `AVAILABLE`; **ningún asiento**; outbox: 2 `HOLD_RELEASED` (`correlation_id=null`), 1 `LIFE_HOLD_RELEASED`; auditoría `HOLDS_RELEASED_BY_DEACTIVATION` | P0 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-21 | INT | Cuenta inexistente | Baja | Comportamiento definido (no-op o DLT): fijar en test lo que hace el código | P1 | ⏸ indefinido |
| ACC-22 | INT | Baja repetida (otro `event_id`) | Baja | Idempotente: sin nuevos eventos | P1 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-23 | INT | `createHold` confirma mientras la baja espera el lock | Baja concurrente | La baja ve y libera el hold; sin `CRITICAL` | P0 | ✅ `unenrollmentSeesHoldCommittedAfterItsFirstAccountRead` |
| ACC-24 | INT | Fallo técnico a mitad de la baja (falla el outbox) | Baja | Todo revertido (holds siguen `PENDING`, cuenta activa); evento reintentado → DLT | P0 | ✅ `AccountDeactivationMySqlIntegrationTest.aFailureAfterAllReleasesRollsBackTheAccountAndEveryResource` |

### Reactivación

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| ACC-30 | INT-K | Cuenta dada de baja con saldo 50, vidas 1, `total_lives_lost=2`, ítems | `STUDENT_ENROLLED` | `is_active=true`, `deletion_reason/deleted_datetime=null`; saldo, vidas e inventario intactos; **sin** `INITIAL_CREDIT`; **sin** llamada a Cursos | P0 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-33 | INT | Cuenta dada de baja, rematriculación con otro `enrollment_id`; después llega una baja vieja con el id anterior | Alta | Reactiva y actualiza el id. La baja vieja es un conflicto (nada cambia): reentregada después de una reactivación con id nuevo va al DLT | P1 | ✅ `aReenrollmentWithAnotherEnrollmentIdReactivatesWithItAndAnOldUnenrollmentIsAConflict` |
| ACC-31 | INT | Baja confirma mientras el alta espera el lock | Alta concurrente | El alta reactiva | P0 | ✅ `reenrollmentSeesUnenrollmentCommittedAfterItsFirstAccountRead` |
| ACC-32 | INT | Cuenta archivada (`COURSE_ARCHIVED`) | `STUDENT_ENROLLED` | No se reactiva (archivado es definitivo) | P0 | ⏸ indefinido |

### Archivado

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| ACC-40 | INT-K | Cohorte con 120 cuentas (RF-NFR-03), algunas con holds | `COURSE_COHORT_ARCHIVED` | Job `COMPLETED` con `completed_datetime`; 120 cuentas `COURSE_ARCHIVED`; holds liberados; cuentas de **otra cohorte y otra organización intactas** | P0 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-41 | INT | Falla el archivado de una cuenta en el medio | Archivado | La cuenta fallida queda activa, las siguientes se procesan; job `PENDING`; el recovery de arranque o el reintento periódico termina después de corregir la causa, sin repetir las ya archivadas | P0 | ✅ `AccountArchiveWorkerTest.aFailedAccountDoesNotPreventFollowingAccountsAndLeavesJobPending`, `partialArchiveResumesAfterRestartWithoutRepeatingCompletedAccount` |
| ACC-42 | INT | Mismo evento repetido / dos eventos distintos de la misma cohorte | Archivado | Un solo job; idempotente | P1 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` |
| ACC-43 | INT | Hold que confirma durante el archivado | Archivado concurrente | Liberado sin `CRITICAL` | P0 | ✅ `archiveSeesHoldCommittedAfterItsFirstAccountRead` |
| ACC-44 | E2E-SVC | Cohorte archivada | `GET .../accounts/me` del alumno | Lectura permitida (RF-CUR-09) o 409 `ACCOUNT_INACTIVE` según regla vigente: fijar | P1 | ⏸ indefinido |

### Eventos ajenos

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| ACC-50 | INT-K | `PROFESSOR_ASSIGNED`, `PROFESSOR_UNASSIGNED`, tipo desconocido válido | Confirmado, sin `processed_events`, sin DLT | P1 | ✅ `otherCourseEventsAreIgnored` |
| ACC-51 | INT-K | Tipo ajeno sin `event_type` o JSON roto | DLT (ignorar no es excepción a mal formado) | P1 | ✅ `rejectsEnvelopeWithoutEventType`, `rejectsMalformedJson` |

## Preguntas abiertas (no inventar)

- ACC-21/32/44: confirmar el comportamiento esperado con el equipo si el código no lo define claramente.
- ACC-10: el test se escribe cuando se defina el valor: hoy fijaría uno provisorio.
- ACC-10: valor definitivo de `created_user` sin persona (pendiente en CLAUDE.md).
