# 99 — Escenarios e2e de punta a punta

Recorridos de negocio completos que cruzan varios flujos. Cada paso entra por la frontera real del
servicio (HTTP con headers de Gateway o mensaje Kafka) y se verifica por la frontera (respuesta HTTP y
eventos leídos de `accounting.events`), con los **invariantes del README** al final de cada escenario.

- **Nivel E2E-SVC**: `@SpringBootTest` con MySQL (Testcontainers), MockMvc con los headers del Gateway y Cursos
  simulado (membership y PAR-12). Los eventos entran por `InboundEventDispatcher`, como los entrega el listener, sin
  broker: un segundo contexto sobre el broker de `AbstractChallengeKafkaFlowMySqlIntegrationTest` compartiría su grupo
  y perdería mensajes, y esa base es privada del paquete `challenges`. El cable se prueba en INT-K (archivos 06 y 10).
  La base de test no trae los flags de `prod`: hay que prender cada uno (`queries-enabled`, comandos e historial,
  inventario, consulta de auditoría) y `AbstractMySqlIntegrationTest` prende `app.audit.store.enabled`.
- **Nivel E2E-MESH**: el mismo guion como runbook por el Gateway real (base: `compra-real-mesh.md`,
  `audit-trail-mesh.md`, `revocacion-items-mesh.md`), resultados en `docs/runbooks/resultados/`.

Existente: `ChallengeFlowEndToEndMySqlIntegrationTest`, `LivesCycleEndToEndMySqlIntegrationTest`,
`InventoryAccountEndToEndTest` cubren tramos. Ninguno recorre todo el ciclo ni combina HTTP + Kafka +
rectificación + reversión.

## Estado de los escenarios

| Escenario | Estado |
|---|---|
| E2E-01 | ✅ `StudentJourneyEndToEndMySqlIntegrationTest` (sin `items-movements`, hasta la PR #402) |
| E2E-02, E2E-03 | ✅ `AccountLifecycleEndToEndMySqlIntegrationTest` (el reinicio con archivado pendiente, en `partialArchiveResumesAfterRestartWithoutRepeatingCompletedAccount`) |
| E2E-04, E2E-05 | ✅ `MarketAndRecoveryEndToEndMySqlIntegrationTest` |
| E2E-06 | ✅ `OrganizationIsolationEndToEndMySqlIntegrationTest` |
| E2E-07 | ✅ `MarketAndRecoveryEndToEndMySqlIntegrationTest` (Cursos). Broker y lock: `OutboxRelayTest` y `ChallengeReservationConcurrencyMySqlIntegrationTest`. El reproceso desde el DLT queda en su runbook |
| Todos, nivel E2E-MESH | 🟡 manual, runbooks de `docs/runbooks/` |

## Servicios ajenos que necesita cada escenario en E2E-MESH

| Escenario | Hace falta |
|---|---|
| E2E-01 | Cursos, Mercado (pasos 3-4), Motor y una acción del profesor (pasos 9-10) |
| E2E-02, E2E-03 | Cursos, Mercado, Motor |
| E2E-04 | Mercado |
| E2E-05 | Motor, Mercado, Roadmap (lee `lives-availability`), Cursos (PAR-12) |
| E2E-06 | Identidad y dos organizaciones reales |
| E2E-07 | Cursos; Backoffice si se suma PAR-16 |

---

## E2E-01 — Ciclo completo del alumno (P0)

| # | Estímulo | Verificación |
|---|---|---|
| 1 | `STUDENT_ENROLLED` `S1/C1` (PAR-12 `{3,5}`) | `GET me` → `current_lives=3`, saldo 0; `LIFE_CREDITED` |
| 2 | `CHALLENGE_COMPLETED` NORMAL aprobado 100, sin hold (`A0`) | `BALANCE_CREDITED`, `LIQUIDATION_APPLIED`; `GET me` saldo 100 |
| 3 | `HOLD_CREATE_REQUESTED` 40 compra directa de escudo (orden `O1`) | `HOLD_CREATED`; `GET me` `reserved=40`, `available=60` |
| 4 | `HOLD_CONFIRM_REQUESTED` `O1` + `ITEM_CONFIRMED` escudo 2 cargas `O1` | `HOLD_CONFIRMED`, `BALANCE_DEBITED`, `ITEM_CREDITED`; saldo 60 |
| 5 | `PUT me/items/equipped` `[escudo]` | 200; `GET me/items` → `EQUIPPED` |
| 6 | `POST challenge-reservations` `A1`, `life_at_stake=true` | `life_hold_id`; escudo `RESERVED`; `reserved_lives=1` |
| 7 | `CHALLENGE_COMPLETED` `A1` desaprobado, escudo listado | Hold `SHIELD_APPLIED`; vidas 3; escudo 1 carga, `EQUIPPED` en su fila; `LIQUIDATION_APPLIED` |
| 8 | `POST challenge-reservations` `A2` (escudo re-equipado si hace falta) + `CHALLENGE_COMPLETED` desaprobado **sin** escudo listado | `CHALLENGE_DEDUCT`; vidas 2; `total_lives_lost=1`; `LIFE_DEBITED` `never_lost_a_life=false` |
| 9 | `CHALLENGE_RESULT_RECTIFIED` `A2` rev 2 `APPROVED` 30 | `LIQUIDATION_ADJUSTED` (`coins_delta=30`, `life_delta=+1`); vidas 3; `total_lives_lost=0` |
| 10 | `CHALLENGE_REVERSED` `A2` (payload original) | `LIQUIDATION_REVERSED`; monedas, vida y cargas netas revertidas |
| 11 | Consultas: `coins-movements`, `lives-movements`, `items-movements` (solo con la PR #402), ranking (MS), `economy/summary` (PROFESSOR asignado), `audit-trail` (ADMIN) | Cada historia cuenta exactamente los pasos 1–10; `earned − spent = in_circulation` |
| 12 | Conciliaciones de monedas, vidas y cargas | Sin descuadres |

## E2E-02 — Baja con todo en vuelo y rematriculación (P0)

1. Cuenta con saldo, hold de subasta `PENDING`, intento abierto con hold de vida e ítems `RESERVED`.
2. `STUDENT_UNENROLLED` → `HOLD_RELEASED` (`ACCOUNT_DEACTIVATED`, `correlation_id=null`), `LIFE_HOLD_RELEASED`, ítems `AVAILABLE`, `reserved_*=0`, sin asientos.
3. `CHALLENGE_COMPLETED` del intento abierto → `LIQUIDATION_REJECTED` `ACCOUNT_INACTIVE`, sin DLT.
4. `HOLD_CONFIRM_REQUESTED` del hold liberado → `HOLD_REJECTED` `INVALID_HOLD_STATE`.
5. `GET me` → 409 `ACCOUNT_INACTIVE`.
6. `STUDENT_ENROLLED` → reactivación sin `INITIAL_CREDIT` ni llamada a Cursos; saldo, vidas e ítems intactos.
7. Invariantes.

## E2E-03 — Archivado de cohorte con actividad concurrente (P0)

1. 120 cuentas en `C1`, 10 con holds; 5 cuentas en `C2`.
2. `COURSE_COHORT_ARCHIVED` `C1` mientras llegan `HOLD_CREATE_REQUESTED` de `C1` y compras en `C2`.
3. Todas las de `C1` `COURSE_ARCHIVED`, holds liberados (también los creados durante el archivado), `C2` intacto; job `COMPLETED`.
4. `STUDENT_ENROLLED` en `C1` → rechazado por el guard.
5. Reinicio simulado con job `PENDING` → recuperación completa.

## E2E-04 — Mercado: subasta y meta colectiva (P1)

1. Tres alumnos pujan (`AUCTION_BID`), `INCREASE` sucesivos, uno sin saldo para el delta.
2. Ganador `CONFIRM` (`AUCTION_WIN_DEBIT`); perdedores `RELEASE` (`AUCTION_LOST`); un postor no nombrado vence por TTL (`HOLD_EXPIRED`).
3. Meta colectiva de 4 aportes, `HOLD_EXPIRY_EXTEND_REQUESTED`, cobro en lote; repetición con otro `event_id` responde el primer cobro sin debitar.
4. `economy/summary` refleja `spent` y `reserved` correctos en cada momento.

## E2E-05 — Recuperación de vidas (P1)

1. Alumno llega a 0 vidas por desaprobados.
2. `POST challenge-reservations` con `life_at_stake=true` → 409 `INSUFFICIENT_LIVES`.
3. `CHALLENGE_COMPLETED` `LIVES` aprobado → +1 (`lives-availability` lo refleja para Roadmap).
4. `LIFE_PURCHASE_CONFIRMED` de 10 → acredita hasta el máximo.
5. Otro `LIVES` aprobado en el máximo → `LIFE_RECOVERY_AT_MAXIMUM`, sin asiento.
6. Rectificación de ese `LIVES` a desaprobado → no quita ninguna vida: el aprobado en el máximo no ganó una (#478).
7. Reversión de otro `LIVES` aprobado en el máximo → `LIQUIDATION_REVERSAL_REJECTED` `NOTHING_TO_REVERSE`, sin `LIFE_REVERSAL`.

## E2E-06 — Aislamiento multi-organización (P0)

1. `uq_student_accounts_student_course` es global, así que el mismo par no puede estar en dos organizaciones: el mismo alumno en otra cohorte, y otro alumno en la misma cohorte (dato forzado).
2. Eventos con `organization_id` de `ORG_A` nunca tocan filas de `ORG_B` (comparar snapshot completo de `ORG_B` antes y después). No afirmar cómo se responden: la decisión P8 los manda al DLT y hoy salen como cuenta inexistente (`identity-adoption-notes.md`, "Diferencias", 1).
3. Cada endpoint de persona con `X-Organization-Id=ORG_A` contra datos de `ORG_B` → 404 / 403; ranking y economía nunca mezclan.

## E2E-07 — Resiliencia (P1)

1. Cursos caído durante: alta (DLT, sin cuenta), compra de vida (DLT), `GET me` (503), autorización de PROFESSOR (503). Al volver Cursos, reprocesar desde el DLT (runbook `dlt-y-reprocesamiento.md`) deja el estado correcto sin duplicados.
2. Broker caído durante el relay: las filas quedan pendientes y salen al volver, en orden por key, con `published_at` posterior.
3. MySQL lento: lock timeout → 503 `RESOURCE_BUSY` y Kafka reintenta sin duplicar.

---

## Orden sugerido de implementación

1. Helper de invariantes (README) + `AbstractAccountingE2eTest`.
2. REV-01 / RCT-01 por broker (archivo 06): cierra el único `handler-only` con dinero en juego, y E2E-01 usa esos dos flujos.
3. E2E-01 y E2E-06 (P0, mayor valor).
4. E2E-02, E2E-03.
5. El resto por prioridad.
