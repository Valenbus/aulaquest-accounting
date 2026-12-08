# Persona 3 — Ciclo de vidas de punta a punta (G12-HU84)

## Alcance

Prueba el ciclo completo de las vidas de un alumno contra MySQL 8 real, con todas las piezas reales de Accounting, y cierra los casos del plan detallado de Persona 3 que ningún test cubría.

- **HU84:** T01 (alta con PAR-12, reserva e intento fallado), T02 (llegar a 0 vidas y recuperar), T03 (historial y conciliación sin descuadres) y T05 (este documento). La T04, el ciclo en la mesh con el Motor real, es una prueba manual en la plataforma y no está acá.
- **Plan detallado de Persona 3, sección 2:** C.26, C.27, I.88, G.65, I.83 y D.40 con un fallo real del outbox.

Lo único simulado es la autorización contra Cursos de las consultas de cuenta (`CourseAuthorizationPort`), para aislar este ciclo de la disponibilidad de Cursos. Accounting ya cuenta con el adaptador real. El historial de vidas no lo usa: hace falta solo porque las consultas de cuenta traen la identidad del alumno (ver la Entrega E, "Flags").

## Archivos

| Archivo | Qué prueba |
|---|---|
| `test/.../challenges/LivesCycleEndToEndMySqlIntegrationTest.java` | El ciclo completo (HU84 T01 a T03) y los casos C.26, C.27, I.88 y G.65. Extiende `AbstractChallengeFlowMySqlIntegrationTest`: la reserva entra por HTTP, los eventos de Motor y de Mercado por el despacho común, igual que los entrega el listener de Kafka. |
| `test/.../lives/LivesOutboxAtomicityMySqlIntegrationTest.java` | D.40 con un fallo real del outbox, con un `@MockitoSpyBean` sobre `OutboxEventPort` que falla justo al escribir `LIFE_CREDITED`. |
| `test/.../lives/LivesLedgerWriteIntegrationTest.java` | I.83: dos tests nuevos, `initializationRegistersNoIdempotency` y `challengeDeductRegistersNoIdempotency`. |

## Configuración

`LivesCycleEndToEndMySqlIntegrationTest` prende, además de los flags del flujo de desafíos:

| Flag | Para qué |
|---|---|
| `app.accounts.lifecycle-enabled=true` | El alta real de Persona 1 (`AccountLifecycleService.enroll` y `unenroll`), la misma que dispara `STUDENT_ENROLLED`. También arranca el `CoursesEventsListener`: sin broker, su contenedor no se inicia (`spring.kafka.listener.auto-startup=false`), igual que en `ChallengeSettlementAtomicityMySqlIntegrationTest`. |
| `app.lives.purchase.enabled=true` | La compra (`LIFE_PURCHASE_CONFIRMED` en `market.events`). |
| `app.lives.reconciliation.enabled=true` | `LivesReconciliationService.reconcileAccount`, que reconstruye vidas y pérdidas desde `lives_ledgers`. |
| `app.lives.history.enabled=true` y `app.accounts.queries-enabled=true` | El historial por HTTP. Son los dos flags que tiene prendidos el perfil de prod desde el 2026-10-09 (G12-HU82 T02); en el perfil base y en dev siguen en `false` (ver la Entrega E). |

PAR-12 se guarda en `life_parameters` antes de cada test, como lo dejaría Backoffice: la cuenta abre con 2 vidas y el máximo es 3. Estas propiedades le dan a la clase su propio contexto de Spring.

## Recorrido (HU84 T01, T02 y T03)

Test: `aStudentLosesEveryLifeRecoversOneBuysUpToTheMaximumAndTheLedgerExplainsIt`. Después de cada paso que escribe se verifican los contadores de la cuenta, el asiento y los eventos que el paso publicó, exactamente (`assertPublished`: un evento de más hace fallar el test). En el alta, como la cuenta no existía, se verifica que su outbox tenga solo el `LIFE_CREDITED`; en la recuperación, además, que no deja reserva ni hold nuevo.

| Paso | Qué entra | `currentLives` | `reservedLives` | `totalLivesLost` | Asiento | Evento |
|---|---|---|---|---|---|---|
| 1. Alta | `STUDENT_ENROLLED` (alta real de Persona 1) | 2 | 0 | 0 | `INITIAL_CREDIT` +2 | `LIFE_CREDITED` |
| 2. Reserva | `POST .../challenge-reservations` de Motor | 2 | 1 | 0 | — | — |
| 3. Intento fallado | `CHALLENGE_COMPLETED` `DISAPPROVE` | 1 | 0 | 1 | `CHALLENGE_DEDUCT` −1 | `LIFE_DEBITED` |
| 4. Segunda reserva e intento fallado | igual que 2 y 3 | 0 | 0 | 2 | `CHALLENGE_DEDUCT` −1 | `LIFE_DEBITED` |
| 5. Reserva sin vidas | `POST .../challenge-reservations` | 0 | 0 | 2 | — | 409 `INSUFFICIENT_LIVES`, sin hold |
| 6. Recuperación | `CHALLENGE_COMPLETED` `LIVES` `APPROVED` | 1 | 0 | 2 | `CHALLENGE_RECOVERY_CREDIT` +1 | `LIFE_CREDITED` |
| 7. Compra de 5 vidas | `LIFE_PURCHASE_CONFIRMED` de Mercado | 3 | 0 | 2 | `LIFE_PURCHASE_CREDIT` +2 (truncado al máximo) | `LIFE_CREDITED` |
| 8. Historial y conciliación | `GET .../me/lives-movements` del alumno | 3 | 0 | 2 | — | — |

En el paso 8 el historial del alumno tiene exactamente los cinco movimientos (un `INITIAL_CREDIT`, dos `CHALLENGE_DEDUCT`, un `CHALLENGE_RECOVERY_CREDIT` y un `LIFE_PURCHASE_CREDIT`), y la conciliación de la cuenta da `CONSISTENT`: el ledger reconstruye las 3 vidas y las 2 pérdidas. El saldo de monedas sigue en 0: ningún paso de vidas toca monedas.

Lo que el recorrido deja fijado:
- La reserva separa la vida (`reservedLives`) y recién la resolución fallada la descuenta y la asienta (`CLAUDE.md`, "Holds").
- Un crédito nunca baja `totalLivesLost`.
- La compra asienta el delta real (+2), no la cantidad comprada (5).
- La recuperación no reserva nada: entra sin hold.

## Casos del plan detallado

| Caso | Test | Qué verifica |
|---|---|---|
| C.26 | `aRedeliveredRecoveryGivesBackOnlyOneLife` | La misma recuperación (mismo `eventId`) entregada dos veces devuelve una sola vida y deja un solo asiento. |
| C.27 | `twoRecoveriesAtTheSameTimeFromZeroGiveBackOnlyOneLife` | Dos recuperaciones a la vez, desde 0 vidas, con `eventId` distintos: una sola vida y un solo asiento. La otra falla con `InvalidRecoveryStateException` (fallo técnico), y su fila de idempotencia se revierte. La conciliación da `CONSISTENT`. |
| I.88 | `aPurchaseAndARecoveryAtTheSameTimeKeepTheZeroLivesRuleAndTheMaximum` | Una compra de 5 y una recuperación a la vez, desde 0 vidas. Si gana la recuperación, acredita 1 y la compra +2. Si gana la compra, acredita 3 y la recuperación se rechaza sin acreditar. El test acepta los dos órdenes, pero no fuerza ninguno: cada corrida prueba solo el que le toque, así que es una prueba probabilística, no la de los dos órdenes en cada corrida. En cualquiera: 3 vidas (el máximo), 2 pérdidas y conciliación `CONSISTENT`. |
| G.65 | `aDeactivatedAccountKeepsItsLivesHistory` | Una cuenta dada de baja con el `unenroll` real conserva vidas, pérdidas y todos sus movimientos: el ADMIN sigue viendo el historial completo. |
| I.83 | `initializationRegistersNoIdempotency`, `challengeDeductRegistersNoIdempotency` | El alta y el débito de vidas no registran idempotencia propia: `processed_events` no cambia. La registra quien consume el mensaje (el alta de Persona 1, la liquidación de Persona 7). |
| D.40 (fallo real) | `outboxFailureRollsBackThePurchaseAndTheRedeliveryCreditsOnce` | Si el outbox falla al escribir `LIFE_CREDITED`, se revierten las vidas, el asiento y la idempotencia, y la excepción se propaga para que el transporte reintente. La reentrega del mismo mensaje acredita una sola vez. |

## Hallazgos

**C.27 e I.88 pasan.** El riesgo era la carrera que anota `CLAUDE.md` ("Inicio de desafío", pendientes): `lockById` hace una lectura común antes del `FOR UPDATE`, y la liquidación de `ChallengeResolutionServiceImpl` no fija el aislamiento. En 4 corridas seguidas de estos dos tests (2026-10-06), la segunda recuperación siempre vio la vida que acreditó la primera y nunca hubo doble crédito.

Que pasen no prueba que la carrera no exista: dos hilos que arrancan a la vez no fuerzan un intercalado dentro de la base. El pendiente de `CLAUDE.md` sigue abierto. Si algún día alguno de estos dos tests falla de forma intermitente, es esa carrera, no un test inestable.

## No cubierto

- **HU84 T04, el ciclo en la mesh con el Motor real:** es una prueba manual en la plataforma.
- **Un broker de Kafka real:** los eventos entran por el despacho común, como los entrega el listener, sin pasar por Kafka.
- **La baja real cuando hay holds de monedas:** G.65 da de baja una cuenta sin holds de monedas.

## Cómo correrlo

`./mvnw verify` corre todo. Para correr solo estas clases (necesita Docker, por Testcontainers):

```
./mvnw -Dtest='LivesCycleEndToEndMySqlIntegrationTest,LivesOutboxAtomicityMySqlIntegrationTest,LivesLedgerWriteIntegrationTest' test
```
