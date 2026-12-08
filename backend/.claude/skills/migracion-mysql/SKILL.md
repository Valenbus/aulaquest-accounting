---
name: migracion-mysql
description: Escribe el script SQL (MySQL 8.x) de las tablas de Accounting con snake_case, PK id CHAR(36) (UUID) en las tablas de negocio y BIGINT AUTO_INCREMENT solo en outbox_events, FK <tabla>_id con índice y RESTRICT, columnas de auditoría CHAR(36), baja lógica con is_active y deleted_datetime, y tabla espejo <table>_audit. No crea la clase Java (para eso está nueva-entidad). Nunca incluye UPDATE ni DELETE sobre coins_ledgers ni lives_ledgers.
---

# migracion-mysql

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (sección "Normas de la cátedra — Base de datos (MySQL 8.x)"). Si algo de este skill choca con él, gana el `CLAUDE.md`.
- Las columnas y tipos de cada tabla salen del modelo de Accounting, buscando la tabla con grep. El archivo no se lee entero. El `CLAUDE.md` lo ubica en `tpi-accounting/docs/accounting-modelo.md`; confirmar dónde está realmente, porque figura en sus pendientes.
- Si el modelo contradice al `CLAUDE.md`, se sigue el `CLAUDE.md` y se le avisa la diferencia al usuario.
- Si el tema está en "Pendientes" del `CLAUDE.md`, o la regla no está clara, preguntar.

## Antes de escribir código

1. Correr `no-pisar-trabajo`.
2. Explorar y proponer un plan. No escribir el script hasta que el plan esté aprobado.
3. La herramienta de migración ya está elegida y en uso: Flyway (`spring-boot-starter-flyway`, `flyway-mysql` y `mysql-connector-j` en `pom.xml`), con los scripts en `src/main/resources/db/migration/`. El nombre del archivo **no** es `V<n>__desc.sql` salvo para el rango ya cerrado `V1`...`V12`: toda migración nueva se llama `V<yyyyMMddHHmmss>__desc.sql` (decisión de equipo 2026-09-24). Para el ciclo de vida completo (cuándo corren, qué hacer si hay que corregir una ya mergeada, cómo modificar una tabla existente, qué correr antes de commitear), ver `migraciones-flyway` — no se duplica acá.
4. Si la tabla tiene entidad JPA, se crea con `nueva-entidad` y el mapeo tiene que coincidir con el script.

## Nomenclatura y claves

- Tablas y columnas en inglés, `snake_case`. Usar los nombres del `CLAUDE.md` y del modelo: `student_accounts`, `coins_ledgers`, `lives_ledgers`, `coin_holds` (y el equivalente de vidas), `inventory_items`, `outbox_events`, `processed_events`.
- **PK (`CLAUDE.md`):**
  - Tablas de negocio (`student_accounts`, `coins_ledgers`, `lives_ledgers`, holds, inventario): `id CHAR(36)` (UUID), no `BIGINT`.
  - Única excepción: `outbox_events`, con `id BIGINT AUTO_INCREMENT`, porque necesita orden estricto de publicación.
  - `processed_events` es una tabla técnica: su PK es directamente `event_id CHAR(36)` y no tiene columna `id` (ver `nuevo-consumer-idempotente`).
  - La normativa general de la cátedra pide `BIGINT AUTO_INCREMENT`. El `CLAUDE.md` resuelve ese choque a favor del modelo: se programa con `CHAR(36)` y hay que avisarle al profe de la discrepancia.
- FK: `<tabla>_id`, del mismo tipo que la PK a la que apunta. Ledgers, holds e inventario cuelgan de la cuenta por `account_id CHAR(36)`, que apunta a `student_accounts.id`.
- Fechas con sufijo `_date`. Fecha y hora con sufijo `_datetime`.

## Columnas obligatorias

```sql
created_datetime       DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
created_user           CHAR(36)     NOT NULL,
last_updated_datetime  DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
last_updated_user      CHAR(36)     NOT NULL,
is_active              BOOLEAN      NOT NULL DEFAULT TRUE
```

- Van en todas las tablas de negocio, ledgers incluidos. `created_user` y `last_updated_user` son `CHAR(36)`, el mismo tipo que `X-User-Id`.
- Tablas técnicas (`outbox_events`, `processed_events`): llevan también todos estos campos. Lo resolvió el usuario el 2026-09-21; el `CLAUDE.md` todavía lista la tabla de idempotencia en sus pendientes.
- El modelo escribe `DEFAULT CURRENT_DATETIME(6)` en algunas tablas. Eso no existe en MySQL: se usa `CURRENT_TIMESTAMP(6)`.
- **Pendiente del `CLAUDE.md`:** qué valor fijo se guarda en `created_user` y `last_updated_user` cuando no hay ninguna persona detrás (consumers, jobs). Preguntar.

## Baja lógica

- Baja lógica real, no solo `is_active`. `deleted_datetime DATETIME(6) NULL` es **opcional** (`CLAUDE.md`): va en las tablas cuyos registros se dan de baja lógica. Si está, `SchemaConformanceTest` (R05) exige ese tipo y que acepte `NULL`. En `student_accounts` va además `deletion_reason` (`STUDENT_UNENROLLED` o `COURSE_ARCHIVED`, según el modelo).
- Nunca DELETE. La única excepción documentada es el job diario que borra de `outbox_events` las filas publicadas hace más de N días: es la única tabla del servicio con borrado físico.

## Tabla `<table>_audit`

- Cada tabla de negocio lleva su tabla espejo `<table>_audit`, con los mismos campos más `version`, creada en el mismo script. Los ledgers también llevan la suya.
- `version` es `BIGINT AUTO_INCREMENT` y es la **PK del espejo** (no hay otra columna de PK en `<table>_audit`).
- El espejo se carga con **triggers**, no desde la capa de aplicación: `AFTER INSERT` siempre, y además `AFTER UPDATE` salvo en las tablas append-only (`coins_ledgers`, `lives_ledgers`, `outbox_events`, `processed_events`), que solo llevan el de `INSERT` (`V10__create_audit_triggers.sql`). Los ledgers llevan además, en la tabla base, tres triggers de `V20261117184244__ledgers_db_immutability.sql`: `BEFORE INSERT`, que solo rechaza una reversión que apunta a un asiento de otra cuenta (el resto de los inserts pasa); `BEFORE UPDATE`, que rechaza siempre; y `BEFORE DELETE`, que rechaza salvo la limpieza de los tests (`@accounting_ledger_cleanup = 1`, ver `LedgerCleanup`). Por eso una migración de datos con `UPDATE` o `DELETE` sobre un ledger falla. Estos triggers no se tocan al recrear el de la espejo. En `coins_ledgers`, un tipo de movimiento nuevo se suma también a `chk_coins_ledgers_amount_sign`. Cada trigger inserta el registro completo, columna por columna (sin `SELECT *`) — si una migración le agrega una columna a la tabla base, el trigger hay que recrearlo a mano en la misma tarea (ver `migraciones-flyway`, "Modificar una tabla existente").
- Las tablas técnicas (`outbox_events`, `processed_events`) **sí** llevan espejo `_audit` (`V9__create_audit_tables.sql`), igual que el resto.

## Integridad e índices

- Toda FK con índice propio y `ON UPDATE RESTRICT ON DELETE RESTRICT`, salvo casos explícitos.
- Índices por FK y por campos de búsqueda.
- `student_accounts`: `UNIQUE (student_id, course_cohort_id)`, que es la restricción "única por alumno + curso" del `CLAUDE.md`. La PK es el `id` propio, no ese par.
- Holds: un solo hold `PENDING` por cuenta + orden (`account_id` + `order_id`), garantizado con una restricción única **en la base**, no solo en código. MySQL no tiene índices parciales; el modelo propone una columna generada más un índice único. Definir el mecanismo en el plan.
- Ledgers: la columna `reversion_of_id` apunta al asiento original, y hay un índice compuesto `(account_id, created_datetime)` para el historial paginado por fecha descendente. El modelo lo escribe `created_at`, pero la norma de nombres pide `created_datetime`.
- `outbox_events`: índice `(published_at, id)` para que el relay lea las filas pendientes en orden.
- Accounting es dueño exclusivo de su base: ni tablas ni FK hacia bases de otros servicios.

## Saldos y lo que NO va en el esquema

- Columnas persistidas en `student_accounts`: `total_balance`, `reserved_balance`, `current_lives`, `reserved_lives` y `total_lives_lost`. Las reservas se persisten por decisión del usuario (igual que en `nueva-entidad`), y su valor tiene que coincidir siempre con la suma de los holds `PENDING`.
- `total_balance` puede quedar negativo por reversiones: no lleva `CHECK >= 0`. `reserved_balance`, `reserved_lives`, `current_lives` y `total_lives_lost` nunca son negativos: se refuerzan con `CHECK (... >= 0)`. MySQL los aplica desde la versión 8.0.16.
- La regla "`reserved_balance` nunca supera a `total_balance`" es un error crítico que se loguea y se corta en la aplicación (ver `nuevo-asiento-ledger`), no un `CHECK`.
- Derivados calculables (3FN): no existe la columna `available_balance`, que se calcula como `total_balance - reserved_balance`.
- Ningún UPDATE ni DELETE sobre los ledgers en scripts de datos.

## Plantilla (forma, no contenido)

```sql
CREATE TABLE student_accounts (
    id                     CHAR(36)        NOT NULL PRIMARY KEY,
    student_id             CHAR(36)        NOT NULL,
    course_cohort_id       CHAR(36)        NOT NULL,
    total_balance          DECIMAL(12,2)   NOT NULL DEFAULT 0,
    reserved_balance       DECIMAL(12,2)   NOT NULL DEFAULT 0,
    current_lives          INT             NOT NULL,
    reserved_lives         INT             NOT NULL DEFAULT 0,
    total_lives_lost       INT             NOT NULL DEFAULT 0,
    version                BIGINT          NOT NULL DEFAULT 0,
    deletion_reason        ENUM('STUDENT_UNENROLLED', 'COURSE_ARCHIVED') NULL,
    deleted_datetime       DATETIME(6)     NULL,
    created_datetime       DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user           CHAR(36)        NOT NULL,
    last_updated_datetime  DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user      CHAR(36)        NOT NULL,
    is_active              BOOLEAN         NOT NULL DEFAULT TRUE,
    CONSTRAINT uq_student_accounts_student_course UNIQUE (student_id, course_cohort_id),
    CONSTRAINT chk_student_accounts_reserved_balance_nonneg CHECK (reserved_balance >= 0),
    CONSTRAINT chk_student_accounts_reserved_lives_nonneg CHECK (reserved_lives >= 0),
    CONSTRAINT chk_student_accounts_current_lives_nonneg CHECK (current_lives >= 0),
    CONSTRAINT chk_student_accounts_total_lives_lost_nonneg CHECK (total_lives_lost >= 0),
    INDEX idx_student_accounts_course_cohort_id (course_cohort_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

Las columnas reales (por ejemplo `enrollment_id`) salen del modelo. La plantilla muestra la forma: tipos, auditoría, baja lógica y restricciones.

## Verificación

- El script tiene que correr sobre MySQL 8.x, no solo sobre H2.
- Correr los tests con `./mvnw verify`, con el wrapper y parado en `tpi-accounting/` (sección "Comandos" del `CLAUDE.md`). La tarea termina con los tests pasando.
- `./mvnw verify` incluye `SchemaConformanceTest` (harness de migraciones, 2026-09-26), que valida esta misma skill contra el esquema real después de correr Flyway: nombres de tabla/columna, columnas obligatorias, el espejo `_audit`, los triggers completos y los prefijos de constraints (`chk_`, no `ck_`). Si falla por algo que no tocaste en esta tarea, no lo agregues a `SchemaExceptions` — ver `migraciones-flyway`.

## Al terminar

Explicar en lenguaje simple qué tablas se crean, qué restricciones tienen y qué quedó pendiente.
