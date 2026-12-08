# Persona 3 — Entrega B: ledger de vidas (persistencia y lectura)

## Alcance

La Entrega B implementa la persistencia del ledger de vidas: entidad, migración de refuerzo, repositorio de inserción y lectura, protección de inmutabilidad y pruebas contra MySQL real. No incluye todavía escritores de negocio (`recordEntry`, outbox, créditos, débito), endpoints, reversiones ni conciliación: esas partes son las Entregas C a F.

## Archivos propios

| Archivo | Qué es |
|---|---|
| `db/migration/V20260925122321__lives_ledgers_integrity.sql` | Índice de historial con desempate, unicidad de `INITIAL_CREDIT` y tres `CHECK` (signo por tipo, crédito inicial desde cero, enlace de reversión). Sin triggers. Los triggers llegaron después, en `V20261117184244__ledgers_db_immutability.sql`. |
| `entity/lives/LifeMovementType.java` | Los cinco tipos de movimiento de vidas. |
| `entity/lives/LivesLedgerEntryEntity.java` | Entidad `@Immutable` de `lives_ledgers`, con fábricas validadas por tipo. |
| `dtos/lives/LivesLedgerEntryView.java` | Fila del historial con `reversedByEntryId` ya resuelto y `createdDatetime` en UTC. |
| `exceptions/lives/InvalidLivesLedgerEntryException.java` | Asiento incompatible con su tipo (signo, cantidad, referencia, auditoría). |
| `repositories/lives/LivesLedgerRepository.java` | Puerto de persistencia: solo `insert` y lecturas. |
| `repositories/lives/JpaLivesLedgerRepository.java` | Implementación JPA. |
| `test/.../support/AbstractMySqlIntegrationTest.java` | Base genérica de tests con MySQL 8 (Testcontainers) y Flyway. |
| `test/.../lives/LivesLedgerEntryEntityTest.java` | Reglas de las fábricas (unitario). |
| `test/.../lives/LivesLedgerPersistenceIntegrationTest.java` | Grupo A del plan contra MySQL 8. |

No se modificó ningún archivo de código existente. V3 y V10 no se editan. Fuera del código, se editó `CLAUDE.md`: `deleted_datetime` pasa de obligatorio a opcional.

## Migración y protecciones de base

V3 ya tenía: PK `CHAR(36)`, FK a `student_accounts` y FK de reversión con `RESTRICT`, `UNIQUE(reversion_of_id)`, `CHECK lives_after >= 0` y el `CHECK` de actor de reversión. La migración nueva agrega:

1. **Índice de historial `(account_id, created_datetime, id)`**: reemplaza al de V3, que es su prefijo, para ordenar `created_datetime DESC, id DESC` con desempate estable.
2. **`UNIQUE` funcional de `INITIAL_CREDIT`**: `(CASE WHEN movement_type = 'INITIAL_CREDIT' THEN account_id END)`. Para cualquier otro tipo la expresión es `NULL` y los `NULL` no colisionan, así que varias compras o pérdidas de una cuenta siguen permitidas. Es la garantía real contra una doble inicialización; `existsInitialCredit` es solo una verificación previa.
3. **`CHECK chk_lives_ledgers_quantity_sign`**: el signo de `quantity` tiene que ser coherente con el tipo, aunque el asiento llegue por SQL nativo y no pase por las fábricas de la entidad:

   | `movement_type` | `quantity` permitido |
   |---|---|
   | `CHALLENGE_RECOVERY_CREDIT` | exactamente `+1` |
   | `CHALLENGE_DEDUCT` | exactamente `-1` |
   | `LIFE_PURCHASE_CREDIT` | `≥ 0` (delta aplicado; cero si la cuenta ya estaba al máximo) |
   | `INITIAL_CREDIT` | `≥ 0` (`initialLives` de PAR-12, que puede ser cero) |
   | `LIFE_REVERSAL` | sin restricción en la base: su signo es el opuesto del original y puede valer 0 (truncado en el máximo, PR #356); lo valida `LivesLedgerEntryEntity.reversal` |

4. **`CHECK chk_lives_ledgers_initial_quantity`**: en `INITIAL_CREDIT`, `quantity = lives_after`. La cuenta parte de cero, así que el cambio aplicado es igual al resultado (Entrega A).
5. **`CHECK chk_lives_ledgers_reversion_link`**: `reversion_of_id` se usa **si y solo si** el asiento es `LIFE_REVERSAL`. Un asiento común no puede presentarse como reversión, y una reversión no puede quedar sin original.

**Inmutabilidad en la aplicación y en la base.** La inmutabilidad (sin UPDATE ni DELETE) se garantiza en la aplicación: la entidad es `@Immutable` y no tiene setters, y el repositorio no expone `update`, `save` ni `delete`. Desde `V20261117184244__ledgers_db_immutability.sql` (2026-11-17) la base también lo garantiza, en los dos ledgers a la vez: triggers `BEFORE UPDATE` (rechaza siempre), `BEFORE DELETE` (rechaza salvo la variable de limpieza de los tests, ver `LedgerCleanup`) y `BEFORE INSERT` (una reversión solo apunta a un asiento de su misma cuenta). En monedas suma además los `CHECK` de signo y de vínculo de reversión. *Historia:* hasta esa migración no había triggers, a propósito, porque `coins_ledgers` tampoco los tenía y los dos ledgers tenían que quedar protegidos con el mismo criterio. **Los `CHECK` de vínculo no son equivalentes:** el de monedas (`chk_coins_ledgers_reversion_link`) exige el original en toda `COINS_REVERSAL`; el de vidas (`chk_lives_ledgers_reversion_link`) se relajó en `V20261023200100` y admite una `LIFE_REVERSAL` sin original (la reversión de una recuperación que no dejó asiento).

Las reglas de la reversión que dependen de otra fila (misma cuenta y misma referencia que el original) no se validaban en la base, porque un `CHECK` no puede leer otra fila y no se usaban triggers. **Actualización (2026-11-17):** desde `V20261117184244__ledgers_db_immutability.sql`, el trigger `BEFORE INSERT` de los dos ledgers valida en la base que la reversión sea de la misma cuenta que el original; la misma referencia y el resto de las reglas siguen en la aplicación. Quedan para la aplicación cuando se implemente la reversión (Fase 2). **Actualización (2026-10-21, PR #356):** las valida `LivesLedgerEntryEntity.reversal` (misma cuenta, nunca una reversión de una reversión, nunca más vidas que el original ni en su mismo sentido). Mientras tanto, el historial filtra por cuenta el enlace de reversión (ver "Repositorio").

**Versión de MySQL.** El índice funcional necesita MySQL 8.0.13 o superior. Los `CHECK` de V3 ya necesitan 8.0.16 para aplicarse, así que el mínimo efectivo del proyecto no cambia.

## Nombrado de migraciones (tema abierto)

La versión es el **timestamp real de creación** (`V20260925122321`), como pide el skill `migraciones-flyway`. Queda después de V3/V10 aun con la renumeración que propone la PR #18 (`V20260925110003`/`110010`). Las migraciones `12000x` de #18 no tocan `lives_ledgers`, así que el orden relativo con ellas no importa.

Hoy conviven tres criterios que no encajan entre sí:
- la PR #18 renumera V1–V10, ya mergeadas;
- la PR #14 usa una `V11` secuencial;
- esta PR y otras usan timestamps.

**Se va a corregir más adelante, todas a la vez**, con un criterio único acordado por el equipo. Hasta entonces esta PR no renumera nada ajeno.

## Reglas de la entidad

| Fábrica | `movementType` | `quantity` | Referencia |
|---|---|---|---|
| `initialCredit` | `INITIAL_CREDIT` | `initialLives` (≥ 0), igual a `livesAfter`: la cuenta parte de cero | referencia de matrícula |
| `purchaseCredit` | `LIFE_PURCHASE_CREDIT` | delta aplicado (≥ 0; **cero si la cuenta ya estaba al máximo**) | `orderId` |
| `challengeDeduct` | `CHALLENGE_DEDUCT` | siempre `-1`; `livesAfter` es el valor ya aplicado por Persona 6 | `challengeId` |

Para todos los tipos:
- `livesAfter ≥ 0`;
- referencia obligatoria de hasta 36 caracteres;
- descripción de hasta 100 caracteres;
- `created_user` obligatorio y con formato **UUID canónico**, el mismo que `X-User-Id`: se rechaza `"system"`, `"1-1-1-1-1"` o un UUID sin guiones. Para registros de sistema, la Entrega C tiene que reusar `SystemActor.SYSTEM_USER_ID` (de Persona 8, todavía provisorio según `CLAUDE.md`);
- `is_active = true` y `last_updated_user = created_user`;
- las fechas las fija la fábrica (`created = last_updated`, truncadas a microsegundos). Así no hace falta releerlas de la base después de cada `insert`.

Ejemplos de compra con `maxLives = 3`: con 2 vidas, comprar 5 registra `+1` y `livesAfter = 3`; con 3 vidas, comprar 1 registra `0` y `livesAfter = 3`. El cálculo del delta es de la Entrega D; la entidad solo exige que el delta registrado sea coherente.

**Sin fábrica, a propósito:**
- `LIFE_REVERSAL`: la reversión de vidas es Fase 2. Las columnas de actor no se mapean y quedan en `NULL`. **Actualización (PR #344 y #356):** la fábrica `reversal` existe y mapea `performed_by_actor_id` y `performed_by_actor_role` (`ADMIN` o `PROFESSOR`), obligatorias en este tipo.
- `CHALLENGE_RECOVERY_CREDIT`: la recuperación quedó diferida por decisión del equipo. El tipo existe en el enum y el `CHECK` ya admite `+1`. **Actualización (2026-10-01, Entrega G):** ya está implementada en `LifeCreditServiceImpl.applyRecoveryCredit`, que llama Persona 7 (PR #30), sobre el escritor de la Entrega C.

## Fechas y zona horaria

- La sesión MySQL está en UTC (`MysqlConnectionConfig`). La entidad usa `LocalDateTime` en hora de la JVM, y Hibernate lo convierte al instante correcto al guardar y al leer.
- Hacia afuera, el historial expone `createdDatetime` como `ZonedDateTime` **en UTC**, que es lo que espera el modelo (`"2026-09-15T14:20:00Z"`).
- Los filtros `from`/`to` reciben `ZonedDateTime` en cualquier zona y se compara el instante: una ventana en `-03:00` filtra igual que la misma en UTC.
- Un `INSERT` nativo, fuera de Hibernate, tiene que pasar la fecha como `Timestamp` del instante (como hace el fixture de los tests) o queda corrido.

## Repositorio

- **`insert(entry)`**:
  - exige una transacción de escritura activa; si no la hay, lanza `IllegalTransactionStateException`, igual que el outbox;
  - hace `flush`, así una violación de restricción aparece en el momento;
  - la violación se propaga (Spring la traduce a `DataIntegrityViolationException`) y la transacción del llamador queda para rollback. No se atrapa para seguir escribiendo en la misma transacción: es la lección de las reviews de la PR #14.
- **`findByIdAndAccountId`**: base de `getEntryForAccount`, siempre acotado a la cuenta. El modelo lo firma solo con el id del asiento; acá es más estricto por la regla de `CLAUDE.md` de acotar las lecturas de un alumno a su cuenta.
- **`existsInitialCredit`**: verificación previa para la inicialización (Entrega C).
- **`findAccountPage` / `countAccountEntries`**:
  - orden fijo `createdDatetime DESC, id DESC`, `from` inclusivo y `to` exclusivo, el mismo criterio en la página y en el conteo;
  - la reversión se une con `left join`, **acotada a la misma cuenta** y sin filtro de fechas, en una sola consulta. Si la reversión cae fuera de la ventana, el original igual muestra `reversedByEntryId`, y nunca se expone un asiento de otra cuenta;
  - tamaño máximo `JpaLivesLedgerRepository.MAX_PAGE_SIZE = 100`, el mismo que monedas e inventario. La Entrega E lo reusa en el controller.
- **Validaciones de todas las lecturas:** rechazan `accountId` nulo, página negativa, tamaño fuera de `1..100`, desplazamiento fuera de rango y ventana invertida, con `InvalidDataAccessApiUsageException`.
- **`getResultList()` en vez de `getResultStream()`:** fuera de una transacción, el EntityManager compartido se cierra antes de recorrer el stream.

## Validación contra `docs/accounting-modelo.md`

No hay contradicciones entre el código y el modelo (§2.b.b, §3, §4.a.b). Estas son las diferencias conocidas:

| Tema | Modelo | Código | Motivo |
|---|---|---|---|
| `description` | `TEXT` | `VARCHAR(100)` | Viene de V3, ya mergeada. La entidad respeta V3. |
| `deleted_datetime` | Lo lista | No existe | Ahora es opcional en `CLAUDE.md`. Además, un asiento nunca se da de baja lógica: el modelo dice que no se edita ni se elimina y que `is_active` es siempre true. |
| Reversión: quantity exactamente opuesta | Invariante | No se fuerza | El mismo modelo pide un clamp de `lives_after` en 0, que es incompatible. La reversión es Fase 2. **Resuelto (2026-10-21, PR #356):** la cantidad es el cambio efectivo, truncado en el máximo de PAR-12, no el opuesto exacto. |
| `created_datetime` | `DEFAULT CURRENT_TIMESTAMP(6)` | Lo envía la aplicación | El default de la base se mantiene. El valor enviado es el mismo instante y evita un SELECT extra por asiento. |
| `getEntryForAccount(ledgerEntryId)` | Solo el id | Id + cuenta | Más estricto, por `CLAUDE.md`. |
| Recuperación | §4.b.a dice "Fase 2"; §4.a.b.a (2026-09-23) la define completa sobre `ATTEMPT_CORRECTED` | Sin fábrica | El modelo es ambiguo. Quedó diferida por decisión del equipo; se retoma en la Entrega C/D. Hoy implementada por Persona 7 sobre `CHALLENGE_COMPLETED` (ver "Pendientes y diferidos"). |

## Pruebas

| Grupo A del plan | Dónde |
|---|---|
| A.1 enteros exactos, A.7 asiento cero | `persistsExactIntegersAndZeroEntries` |
| A.2 cantidades inválidas, A.8 signo/tipo incompatible | `LivesLedgerEntryEntityTest` (el tipo `int` ya excluye fracciones) y, en la base, `databaseRejectsQuantitySignIncompatibleWithType` y `databaseRejectsInitialCreditNotStartingFromZero` |
| A.3 FK de cuenta | `rejectsEntryWithoutAccount` |
| A.4 FK de reversión, A.5 unicidad de reversión, A.6 referencia compartida | `enforcesReversalLinkConstraints`, `tiesReversionOfIdToReversalType` (insert nativo: la reversión es Fase 2) |
| A.9 inmutabilidad | `entityChangesAreNeverWritten` (`@Immutable`: un cambio en memoria nunca llega a la base), `repositoryExposesNoMutation` |
| A.10 máximo nuevo vs. historia | No aplica en persistencia: la tabla no tiene un `CHECK` contra el máximo, así que un cambio de PAR-12 no toca asientos viejos |
| Unicidad de `INITIAL_CREDIT` | `allowsOnlyOneInitialCreditPerAccount` |
| Fechas en UTC | `exposesCreatedDatetimeInUtc`, y la ventana en `-03:00` de `filtersHistoryWindow` |
| Historial (orden, paginado, ventana, relación de reversión, cuentas separadas) | `pagesHistoryInFixedOrder`, `filtersHistoryWindow`, `keepsReversalLinkOutsideTheWindow`, `ignoresReversalsFromOtherAccounts`, `rejectsInvalidReads` |

**Base de tests.** Los tests de integración extienden `support/AbstractMySqlIntegrationTest`, una base genérica (MySQL 8 con Testcontainers y Flyway sobre `db/migration`) con la misma configuración que `messaging/AbstractMessagingIntegrationTest` de Persona 8, que no se modificó. Persona 8 puede pasar sus tests a la base genérica cuando quiera. La cuenta del fixture se inserta con SQL solo en el test, porque el módulo de cuentas no está en `develop`.

**Limpieza.** El contenedor MySQL es compartido. Después de cada test se borran los asientos (primero las reversiones, por la FK a sí misma) y las cuentas que creó ese test, así no quedan datos que bloqueen la limpieza de otras clases (la FK `RESTRICT` impide borrar una cuenta con asientos). Ese `DELETE` es exclusivo del fixture: la aplicación nunca borra asientos.

Comando: `./mvnw verify` (requiere Docker para Testcontainers).

**Resultado (2026-09-25):** `./mvnw clean verify` → `BUILD SUCCESS`: 80 tests, 0 fallos (20 de `LivesLedgerEntryEntityTest`, 19 de `LivesLedgerPersistenceIntegrationTest` contra MySQL 8, más los existentes); 0 violaciones de Checkstyle y PMD. MySQL aceptó el `CHECK` sobre `reversion_of_id` aunque la columna tenga FK `RESTRICT`.

**Hace falta `clean`** si antes compilaste esta rama: la migración se renombró (antes `V20260925200000`) y Maven no borra de `target/classes` el archivo con el nombre viejo. Si quedan los dos, Flyway falla con "Duplicate check constraint name". Si además aplicaste la versión vieja en un MySQL local de dev, hay que recrear esa base (`docker compose down -v` en `.compose/`), porque Flyway va a encontrar una migración aplicada que ya no existe.

## Avisos para otros módulos (no se tocan desde acá)

1. **Persona 1: la PR #18 renombra migraciones ya mergeadas.** Renombra V1–V10 a `V20260925110001..10` y borra `V12__drop_outbox_events_update_trigger.sql` (lo reemplaza por `V20260925120003`). En una base ya migrada con `develop`, Flyway detecta migraciones aplicadas que ya no existen, y las versiones nuevas intentan crear otra vez tablas que ya existen. Ver "Nombrado de migraciones".
2. **Persona 2: orden de la V11 de la PR #14.** Si entra #18, `V11__coins_ledgers_history_index.sql` queda ordenada antes que `V20260925110002` (la que crea `coins_ledgers`). En una base vacía, el `ALTER` corre antes de que exista la tabla. Ver "Nombrado de migraciones".
3. **Criterio común de inmutabilidad en la base.** Si el equipo quiere triggers anti-UPDATE/DELETE, tienen que ir en `coins_ledgers` y `lives_ledgers` a la vez. **Hecho (2026-11-17)** en los dos, en `V20261117184244__ledgers_db_immutability.sql`.

## Pendientes y diferidos

- **Reversión de vidas:** Fase 2 (ver `CLAUDE.md`). No hay servicio ni fábrica. Cuando exista, la aplicación valida que la reversión sea de la misma cuenta y tenga la misma referencia que el original. **Actualización (2026-10-01):** `ATTEMPT_CANCELED`, hoy `CHALLENGE_ABORTED`, ya no forma parte de este caso. Desde el contrato con Motor del 2026-09-27 es una liberación de hold, porque el intento anulado nunca se liquidó. **Actualización (2026-10-21, PR #356):** la reversión de vidas ya existe: es parte de la reversión de un intento ya liquidado (`CHALLENGE_REVERSED` de Motor), ver `persona-3-entrega-f.md`, "Reversión de vidas", y `docs/accounting-modelo.md`, 4.b.b.f.
- **Recuperación de vida:** diferida (ver la ambigüedad del modelo en "Validación contra el modelo"). **Actualización (2026-10-01):** implementada en `LifeCreditServiceImpl.applyRecoveryCredit` (PR #30). Entra por `CHALLENGE_COMPLETED` con `challenge_type = LIVES`, que coordina Persona 7.
- **`source_reference_id CHAR(36)`:** Persona 1 trata los identificadores externos como strings opacos. Falta confirmar que `enrollmentId`, `orderId` y `challengeId` nunca superan 36 caracteres; hoy la entidad rechaza lo que no entra.
- **Usuario de sistema:** la Entrega C reusa `SystemActor.SYSTEM_USER_ID`, que sigue provisorio en `CLAUDE.md`.
- **Consultas de suma para conciliación:** Entrega F.
