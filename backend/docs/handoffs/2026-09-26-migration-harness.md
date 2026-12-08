# Handoff — Harness de migraciones (Flyway + MySQL)

- **Fecha:** 2026-09-26
- **Pide:** Aylén García Maestri
- **Implementa:** autor/a de la PR #13 (`migraciones-flyway`)
- **Rama:** `feature/migration-harness` (ya creada desde `develop`, este archivo es su primer commit)
- **PR destino:** `develop`

> Este documento está pensado para que **no tengas que tomar decisiones de diseño**. Todo lo que dice "se hace así" ya está decidido y acordado. Si algo no se puede cumplir tal cual, **no lo resuelvas por tu cuenta: devolvé el handoff** (sección 0). Es parte del trabajo, no un fracaso.

---

## 0. Cuándo y cómo devolver el handoff

### 0.1 Devolvelo y frená, sin seguir implementando esa parte, si pasa cualquiera de estas cosas

| # | Situación | Ejemplo |
|---|---|---|
| D1 | `SchemaConformanceTest` marca, sobre `develop` sin cambios, una violación que **no** está en la sección 6 | `R10:coin_holds.idx_algo` |
| D2 | Una clave de la sección 6 **no** aparece como violación (el inventario estaba mal) | `exceptionsAreStillNeeded` falla sobre `develop` limpio |
| D3 | Un criterio de aceptación (4.4 o 5.5) no se puede cumplir con lo que dice el spec | El caso de la FK sin `RESTRICT` no dispara R10 |
| D4 | Para cumplir el spec hay que tocar un archivo que no está en la sección 11 | Hay que modificar `AbstractMySqlIntegrationTest` |
| D5 | Checkstyle o PMD obligan a apartarse de la forma pedida | Una regla prohíbe el `Map` de excepciones como constante |
| D6 | Un comando, una propiedad o una herramienta no existe o se comporta distinto de lo descrito | `bats` no se instala con `apt-get` en el runner |
| D7 | Mientras trabajás, se mergea a `develop` una migración nueva que cambia el inventario de la sección 6 | Alguien agrega `deleted_datetime` a `coin_holds` |
| D8 | Una pieza supera el **doble** de las líneas estimadas en la sección 11 | El test pasa de 1000 líneas |

Si algo **no** está en esta lista pero te obliga a elegir entre dos opciones que el documento no resuelve, también es devolución. Ante la duda, devolvé.

**Qué sí podés resolver sin devolver:** nombres de métodos privados o variables, la organización interna de las clases de test, el texto exacto de los mensajes de error (respetando el formato de clave `R<nn>:…` y el prefijo `[S<n>]`) y errores de tipeo del propio documento.

### 0.2 Cómo se devuelve

1. Commiteá lo que tengas hasta ese momento en la rama (aunque esté incompleto) con el prefijo `wip:` y pusheá.
2. Escribile a Aylén (comentario en el PR, o mensaje directo si todavía no abriste PR) con este formato:

```
DEVOLUCIÓN HANDOFF migration-harness — D<n>
Tarea: <número de la sección 9>
Qué pasó: <1-3 líneas>
Evidencia: <salida del comando o del test, copiada tal cual>
Opciones que veo: <si tenés alguna; no hace falta>
Estado de la rama: <último commit>
```

3. Mientras esperás la respuesta, podés seguir con **otra** tarea de la sección 9 que no dependa de la bloqueada. La bloqueada no se toca.
4. La respuesta vuelve como un cambio a este documento (commit `docs(db): handoff — resuelve D<n>`). **El documento es siempre la fuente de verdad**: no se implementa nada acordado solo por chat.

### 0.3 Devolución final (siempre, al terminar)

Cuando termines, aunque no haya habido ninguna devolución, cerrás el handoff con un comentario en el PR:

```
HANDOFF migration-harness — TERMINADO
Checklist de la sección 9: <copiar con las casillas marcadas>
Líneas reales vs estimadas (sección 11): <tabla corta>
Desvíos del spec: <ninguno | lista, cada uno con su D<n> resuelta>
Cosas que viste y no tocaste: <para el follow-up>
```

### 0.4 Devoluciones resueltas

**D6 — `verify.yml` ya no corre en los PR a `develop` (2026-10-01).** Desde el 2026-09-30, por la cuota de Actions, `verify.yml` solo corre en los PR hacia `main` y `release/**` (ver `CLAUDE.md`, "Comandos"). Un job `migrations` en ese workflow no se ejecutaría nunca en los PR que agregan migraciones, que van a `develop`. Se resolvió así:

- **No hay job `migrations`** y `verify.yml` no se toca. La sección 4.3 queda descartada.
- `check-migrations.sh` se corre **en local**, con Git Bash: a mano, o automático con el hook opcional `.githooks/pre-push` (`git config core.hooksPath .githooks`).
- Siempre que el diff toca `src/main/resources/db/migration/`, antes de aprobar, el **`revisor`** corre `check-migrations.sh` y confirma en el informe de `probador-integracion` que `SchemaConformanceTest` pasó. El `revisor` no corre tests: `./mvnw verify` lo corren la persona y `probador-integracion`.
- Como el `revisor` corre antes de commitear, el script revisa también lo **staged y lo untracked**, no solo lo commiteado: compara el working tree contra el `merge-base` con la base (ver 4.1).
- **Consecuencia:** ningún chequeo automático bloquea el merge. Las reglas se cumplen si alguien corre los chequeos (el hook, el `revisor` o a mano). Esto cambia el objetivo de la sección 1 y la sección 10.

**D4 — archivos fuera de la sección 11**, consecuencia de D6: se agregan `.githooks/pre-push` y `.claude/agents/revisor.md`, y no se toca `.github/workflows/verify.yml`. La sección 11 queda actualizada.

**D5 — ShellCheck SC2016 (nivel *info*)** en la línea de `ledger_regex`: avisa que las comillas invertidas dentro de comillas simples no se expanden. Es intencional (son las comillas de identificador de MySQL que la regex tiene que aceptar), así que es un falso positivo. No se agrega `# shellcheck disable`. ShellCheck tampoco corre en ninguna CI (ver D6). **Actualización (revisión de la PR #74):** S4 pasó a un programa de perl dentro de un heredoc con comillas (`<< 'PERL'`), así que esa línea ya no existe y SC2016 no debería volver a aparecer.

**R05 contra `CLAUDE.md` (revisión de la PR #74, 2026-10-05).** `CLAUDE.md` ("Normas de la cátedra — Base de datos") dice que `deleted_datetime` es **opcional**: va en las tablas cuyos registros se dan de baja lógica. R05 lo exigía en toda tabla de negocio, y el motivo de `R05:coins_ledgers` citaba mal a `CLAUDE.md`. Se resolvió a favor de `CLAUDE.md`: R05 solo verifica que, **si** la tabla tiene `deleted_datetime`, sea `datetime(6)` y acepte `NULL`. Las cinco claves `R05:*` de la sección 6 dejan de ser violaciones y salen de `SchemaExceptions` (quedan 8), y los ítems 2 y 3 del follow-up de la sección 10 se descartan.

---

## 1. Por qué

La PR #13 dejó buenas reglas escritas (timestamp como versión, nunca editar una migración mergeada, los 4 pasos para modificar una tabla), pero **todas dependen de que alguien se acuerde**. Una skill solo ayuda a quien usa Claude y la activa; nadie queda obligado. Además:

- `spring.flyway.out-of-order=true` está activo **en prod**: permite que dos entornos apliquen las mismas migraciones en órdenes distintos → el esquema deja de ser determinístico.
- El paso 4 de "modificar una tabla" (recrear el trigger de auditoría) **falla en silencio** si se olvida.
- Nada impide que un PR edite o borre una migración ya mergeada; Flyway lo detecta recién al arrancar contra una base que ya la tenía.
- Dos tablas nuevas (`life_parameters`, `cohort_archive_jobs`) ya salieron con `ck_` en vez de `chk_`, porque la plantilla de la skill `migracion-mysql` enseña `ck_`. Es la prueba de que la guía sola no alcanza.

~~**Objetivo:** que las reglas de migraciones las haga cumplir la CI, no la memoria. Si un PR rompe una regla, el check queda en rojo y no se puede mergear.~~

**Objetivo (cambiado por D6, ver 0.4):** que las reglas de migraciones no dependan de la memoria, sino de un script y un test. Como la CI no corre en los PR a `develop`, se ejecutan en local (a mano, hook `pre-push`, `revisor` y `probador-integracion`), no como un check que bloquee el merge.

## 2. Qué se construye (resumen)

| # | Pieza | Qué atrapa | Dónde corre |
|---|---|---|---|
| A | Script `check-migrations.sh` | Nombre del archivo, migración mergeada editada/borrada, versión menor que la última de `develop`, UPDATE/DELETE sobre ledgers | Local con Git Bash: a mano, hook `pre-push` y `revisor` (D6; sin job de CI) |
| B | Test `SchemaConformanceTest` | Reglas de la normativa sobre el **esquema resultante** (MySQL real, después de correr Flyway): columnas obligatorias, `_audit` espejo, triggers completos, FK `RESTRICT`, nombres de constraints | `./mvnw verify` (Testcontainers, igual que los tests de MySQL que ya existen) |
| C | Config de Flyway en prod | Orden no determinístico en prod | `application-prod.properties` |
| D | Skills + `CLAUDE.md` alineados | Que la guía enseñe lo mismo que exigen los chequeos | `.claude/skills/`, `CLAUDE.md` |

**Principio de las reglas:** el harness solo verifica reglas que **ya están escritas** en `CLAUDE.md` o en las skills. No inventa ninguna nueva. Las reglas de la sección 5 son la lista cerrada.

## 3. Fuera de alcance (no hacer)

- No migrar a Liquibase ni agregar Atlas.
- No renumerar ni editar ninguna migración existente (`V1`…`V12`, `V2026…`).
- **No corregir los incumplimientos que ya existen en el esquema** (sección 6). Van a una lista de excepciones; los corrige Aylén en un follow-up.
- No tocar entidades JPA ni código de negocio.
- No agregar un MySQL como `services:` en el workflow: los tests de MySQL usan Testcontainers dentro de `./mvnw verify` (ver `AbstractMySqlIntegrationTest`). En la CI eso corre solo en los PR a `main` y `release/**` (D6).
- No mover Flyway a un paso separado del pipeline (la decisión de la PR #13 sigue vigente).
- No configurar branch protection (lo hace Aylén, sección 10).
- No usar Playwright, Cypress ni herramientas de E2E de navegador: Accounting no tiene interfaz (ver sección 3.1).

### 3.1 Herramientas de prueba

| Herramienta | Para qué | Estado |
|---|---|---|
| **JUnit 5 + AssertJ** | `SchemaConformanceTest` | Ya están (`spring-boot-starter-test`) |
| **Testcontainers (MySQL 8.0)** | MySQL real para el test de esquema | Ya está, vía `AbstractMySqlIntegrationTest` |
| **bats-core** | Automatizar los criterios 4.4 del script como tests que quedan en el repo | **Se agrega** (4.5) |
| **ShellCheck** | Lint del script bash: comillas, `set -e`, errores comunes de portabilidad | **Se agrega** (4.5). Viene preinstalado en `ubuntu-latest` |
| Playwright / Cypress / Selenium | E2E de navegador | **No aplica**: no hay UI; la entrada es HTTP por el Gateway |
| REST Assured / MockMvc | Tests de endpoints HTTP | No aplica a esta tarea (no hay endpoints nuevos). MockMvc ya se usa en el repo |
| Flyway CLI, Atlas, sqlfluff | Lint o ejecución de SQL por fuera de la app | No se agregan: lo cubren el script y el test sobre MySQL real |

Por qué los criterios 5.5 (del test Java) quedan **manuales**: automatizarlos requiere aplicar migraciones "rotas" en un segundo esquema del contenedor. Eso obliga a tocar `AbstractMySqlIntegrationTest`, que está fuera de alcance. Queda como posible mejora del follow-up.

---

## 4. Pieza A — `check-migrations.sh`

### 4.1 Ubicación y uso

- Archivo: `.github/scripts/check-migrations.sh` (bash, `set -euo pipefail`).
- Argumentos: la ref base contra la que se compara y, opcional, una `<ref>` a revisar (`check-migrations.sh <ref-base> [<ref>]`). Sin `<ref>` revisa el working tree (ver abajo). Con `<ref>` revisa solo lo commiteado en esa ref, y S4 lee el contenido de esa ref: lo usa el hook `pre-push`, una vez por cada ref que se pushea (las lee del stdin que le pasa git), en lugar del `HEAD` local. Ejemplos:
  - ~~CI: `bash .github/scripts/check-migrations.sh "origin/${{ github.base_ref }}"`~~ (descartado por D6)
  - Local (Git Bash): `git fetch origin && bash .github/scripts/check-migrations.sh origin/develop`
- Se para solo en la raíz del repo (`git rev-parse --show-toplevel`) y usa rutas relativas a ella: se puede correr desde cualquier subdirectorio, y los tests de bats lo corren dentro de un repo temporal.
- Si la ref base no existe (por ejemplo, falta `git fetch`), sale con `exit 2`. Si falla cualquier comando de git, el script se corta: nunca sale con `exit 0` por un error.
- Directorio que revisa: `src/main/resources/db/migration/`.
- Obtiene los cambios con `git diff --name-status --no-renames $(git merge-base <base> HEAD) -- src/main/resources/db/migration/`, más los archivos untracked de ese directorio (`git ls-files --others --exclude-standard`), que cuentan como agregados. Contra el `merge-base` y no contra la base: lo que la base agregó después no es un cambio de la rama. Contra el working tree y no contra `HEAD`: así sirve antes de commitear (D6).
- Junta **todas** las violaciones y las imprime al final (una por línea, con el prefijo del chequeo, por ejemplo `[S2] V3__create_lives_ledgers.sql: una migración mergeada no se modifica`). Sale con `exit 1` si hubo alguna y `exit 0` si no hubo ninguna. No corta en la primera.

### 4.2 Chequeos

| Id | Regla | Aplica a | Cómo |
|---|---|---|---|
| S1 | Nombre `^V[0-9]{14}__[a-z0-9]+(_[a-z0-9]+)*\.sql$` | Archivos **agregados** (`A`) | Regex. Las migraciones viejas (`V1`…`V12`) no se revisan porque ya existen en la base. |
| S2 | Una migración que existe en la base no se modifica ni se borra | Estados `M` y `D` | Cualquier `M` o `D` bajo el directorio es una violación. |
| S3 | La versión nueva es mayor que la máxima de la base | Archivos agregados | Versión = número entre `V` y `__`. Máxima de la base = `git ls-tree --name-only <base> -- <dir>` → extraer números → máximo, comparado **como entero** (bash maneja 14 dígitos). Hoy la máxima es `20260925122321`. |
| S4 | Nada de `UPDATE`, `DELETE` ni `TRUNCATE` sobre `coins_ledgers` o `lives_ledgers` | Archivos agregados (también los que fallan S1: S1 no corta S3 ni S4) | **Reemplazado en la revisión de la PR #74:** un programa de perl sobre el archivo entero, que saca los comentarios (`--`, `#`, `/* */`), junta las líneas y pasa a minúsculas antes de buscar. Así detecta el schema adelante (`accounting.coins_ledgers`), la tabla en otra línea y el `DELETE alias FROM`, y no da falso positivo en un comentario. La versión original era: `grep -inE '\b(update|delete[[:space:]]+from|truncate([[:space:]]+table)?)[[:space:]]+`?(coins_ledgers|lives_ledgers)`?\b'`. Ojo: `AFTER UPDATE ON coins_ledgers` (un trigger) **no** tiene que matchear, y con esa regex no matchea porque entre `UPDATE` y el nombre está `ON`. |

> **Con D6** no hay check de CI que vuelva a correr S3 al actualizar la rama: lo corre el hook `pre-push` o el `revisor` después de traer `develop`. El razonamiento de abajo sigue valiendo, pero depende de que alguien lo corra.

**Por qué S3 + branch protection resuelve la carrera:** con "Require branches to be up to date before merging" (sección 9), si otra PR con una migración más nueva se mergea primero, tu rama queda desactualizada. Al actualizarla, S3 vuelve a correr y te obliga a renombrar tu migración con un timestamp nuevo antes de mergear. Así el orden en `develop` es siempre creciente y `out-of-order` deja de hacer falta en prod.

### 4.3 Job en `verify.yml` — DESCARTADO (D6)

> **No se implementa.** `verify.yml` no corre en los PR a `develop` (ver 0.4). Queda el texto original como registro.

Agregar este job **al lado** del job `test` existente (no tocar `test`):

```yaml
  migrations:
    runs-on: ubuntu-latest
    permissions:
      contents: read
    steps:
      - uses: actions/checkout@v4
        with:
          fetch-depth: 0
      - name: Lint the migration check script
        run: shellcheck .github/scripts/check-migrations.sh
      - name: Install bats
        run: sudo apt-get update && sudo apt-get install -y bats
      - name: Test the migration check script
        run: bats .github/scripts/test/check-migrations.bats
      - name: Check migration files
        run: bash .github/scripts/check-migrations.sh "origin/${{ github.base_ref }}"
```

`fetch-depth: 0` es obligatorio: sin historial, `git diff base...HEAD` falla. El orden importa: primero se prueba el script y después se usa.

### 4.4 Criterios de aceptación (A)

Cada caso es un `@test` en `.github/scripts/test/check-migrations.bats` (ver 4.5). Tiene que dar el resultado indicado:

1. Rama sin cambios en migraciones → `exit 0`.
2. Agregar `V20260926100000__add_example.sql` válido → `exit 0`.
3. Agregar `V13__add_example.sql` → falla `[S1]`.
4. Agregar `V20260926100000__AddExample.sql` → falla `[S1]`.
5. Modificar un comentario en `V1__create_student_accounts.sql` → falla `[S2]`.
6. Agregar `V20260101000000__old.sql` (menor que `20260925122321`) → falla `[S3]`.
7. Agregar una migración con `UPDATE coins_ledgers SET ...` → falla `[S4]`.
8. Agregar una migración con `CREATE TRIGGER x AFTER UPDATE ON coins_ledgers ...` → **no** falla S4.
9. Los casos 3, 5 y 7 juntos → el script lista las tres violaciones, no solo la primera.

Agregados por D6 y por la revisión de la PR #74:

10. Una migración inválida **untracked** (sin `git add`) → falla `[S1]`.
11. Una migración inválida **staged** → falla `[S1]`; una con `UPDATE coins_ledgers` staged → falla `[S4]`.
12. Editar sin commitear una migración de la base → falla `[S2]`.
13. Ref base inexistente → `exit 2` (no `0`).
14. Correrlo desde un subdirectorio → detecta igual (`[S1]`).
15. La base agregó una migración después de que salió la rama → **no** cuenta como borrada (`exit 0`).
16. `UPDATE accounting.coins_ledgers`, `DELETE FROM` con la tabla en otra línea, `DELETE cl FROM coins_ledgers cl` y ``TRUNCATE TABLE `lives_ledgers` `` → cuatro `[S4]`.
17. Un `UPDATE`/`DELETE`/`TRUNCATE` sobre un ledger dentro de un comentario, y un trigger `AFTER DELETE ON lives_ledgers` que lee de `coins_ledgers` → **no** falla S4.
18. `V13__bad.sql` con `UPDATE coins_ledgers` → falla `[S1]`, `[S3]` y `[S4]` (S1 no corta).
19. Con `<ref>`: revisa esa ref, no el working tree (un archivo untracked no aparece).
20. Con `<ref>`: S4 lee lo commiteado, aunque el working tree tenga otra versión del archivo.
21. El hook `pre-push` revisa la ref que se pushea, no el `HEAD` local.

### 4.5 Tests del script (bats + ShellCheck)

- Archivo: `.github/scripts/test/check-migrations.bats`. Un `@test` por caso de 4.4 (21 tests).
- **No usa el repo real.** `setup()` crea un repo git descartable en `$BATS_TEST_TMPDIR`: `git init`, una rama `base` con `V1__create_example.sql` y `V20260925122321__example.sql` commiteados, y una rama de trabajo creada desde `base`. Cada test agrega, modifica o borra archivos en la rama de trabajo, commitea y corre `run bash "$SCRIPT" base`.
  - Los commits del repo temporal usan `git -c user.name=test -c user.email=test@example.com commit …`, para no depender de la configuración de quien corre el test.
  - `$SCRIPT` es la ruta absoluta al script, calculada desde `$BATS_TEST_DIRNAME`.
- Cada test verifica `$status` (0 o 1) y que `$output` contenga el prefijo esperado (`[S1]`…`[S4]`). El caso 8 verifica además que `$output` **no** contenga `[S4]`.
- `shellcheck` tiene que pasar sin warnings y sin `# shellcheck disable`. Si una regla no se puede cumplir, es devolución D5 (ver 0.4: SC2016).
- En local (con D6, es el único lugar donde corren): `npm install -g bats` y `shellcheck` desde el gestor de paquetes que uses. Con Git Bash en Windows, bats corre.

---

## 5. Pieza B — `SchemaConformanceTest`

### 5.1 Ubicación y forma

- Paquete: `ar.edu.utn.frc.tup.p4.support.schema` (en `src/test/java`).
- Clases:
  - `SchemaConformanceTest`: `extends AbstractMySqlIntegrationTest`. **No modificar** `AbstractMySqlIntegrationTest`: ya levanta MySQL 8, corre Flyway completo y valida las entidades con `ddl-auto=validate`.
  - `SchemaExceptions`: la lista de excepciones (sección 6), como constante.
- Acceso a datos: `JdbcTemplate` inyectado, solo lecturas sobre `INFORMATION_SCHEMA` filtradas por `TABLE_SCHEMA = DATABASE()`. El test no escribe datos.
- **Un `@Test` por regla** (R01…R10), con nombre descriptivo. Cada test junta todas las violaciones de su regla y falla con **un solo** mensaje que las lista todas (por ejemplo, con `assertThat(violations).isEmpty()` de AssertJ, que imprime la lista). No usar un assert por fila.
- Cada violación se identifica con una clave estable `R<nn>:<tabla>[.<columna u objeto>]`, por ejemplo `R04:coin_holds` o `R06:coin_holds.expires_at`. Esa misma clave se usa en la lista de excepciones.

### 5.2 Conjuntos de tablas

Se calculan desde `INFORMATION_SCHEMA.TABLES` (`TABLE_TYPE = 'BASE TABLE'`), ignorando siempre `flyway_schema_history`:

- **Tablas de auditoría:** nombre que termina en `_audit`.
- **Tablas base:** todas las demás.
- **Tablas técnicas** (constante en el test): `outbox_events`, `processed_events`.
- **Tablas de negocio:** tablas base que no son técnicas.
- **Solo trigger de INSERT** (constante en el test): `coins_ledgers`, `lives_ledgers` (append-only, `V10`), `outbox_events` (`V12`) y `processed_events` (estado actual de `V10`).

### 5.3 Reglas

| Regla | Aplica a | Qué verifica | Fuente de `INFORMATION_SCHEMA` |
|---|---|---|---|
| R01 | Todas | Nombre de tabla y de columna `^[a-z][a-z0-9_]*$` | `TABLES`, `COLUMNS` |
| R02 | Todas | `ENGINE = 'InnoDB'` y `TABLE_COLLATION` empieza con `utf8mb4` | `TABLES` |
| R03 | Base | La PK es una sola columna `id` con `COLUMN_TYPE = 'char(36)'` | `KEY_COLUMN_USAGE` (`CONSTRAINT_NAME = 'PRIMARY'`), `COLUMNS` |
| R04 | Base | Existen, con este tipo exacto y `IS_NULLABLE = 'NO'`: `created_datetime datetime(6)`, `created_user char(36)`, `last_updated_datetime datetime(6)`, `last_updated_user char(36)`, `is_active tinyint(1)` | `COLUMNS` |
| R05 | Negocio | ~~Existe `deleted_datetime`~~ (ver 0.4): **si** la tabla tiene `deleted_datetime`, es de tipo `datetime(6)` con `IS_NULLABLE = 'YES'`. Es opcional según `CLAUDE.md` | `COLUMNS` |
| R06 | Base | Toda columna `DATA_TYPE` `datetime`/`timestamp` termina en `_datetime`; toda `date` termina en `_date` | `COLUMNS` |
| R07 | Base / auditoría | Toda tabla base `t` tiene su `t_audit`, y toda `x_audit` corresponde a una tabla base `x` (sin huérfanas) | `TABLES` |
| R08 | Pares `t` / `t_audit` | Las columnas de `t_audit` son las de `t` más `version`, con el mismo `COLUMN_TYPE` cada una (no se compara nulabilidad ni defaults). `version` es `bigint`, `auto_increment` y la única columna de la PK. | `COLUMNS`, `KEY_COLUMN_USAGE` |
| R09 | Base | Existe `trg_<t>_ai` (`AFTER INSERT`). Existe `trg_<t>_au` (`AFTER UPDATE`) si `t` **no** es de solo INSERT, y **no** existe si lo es. Cada trigger inserta en `<t>_audit` y su `ACTION_STATEMENT` contiene `NEW.<col>` para **cada** columna de `t` (sin distinguir mayúsculas). **Esta es la regla que atrapa el paso 4 olvidado.** | `TRIGGERS`, `COLUMNS` |
| R10 | Todas | FK: el nombre empieza con `fk_<t>_`, `UPDATE_RULE = 'RESTRICT'`, `DELETE_RULE = 'RESTRICT'` y la columna termina en `_id`. UNIQUE: nombre `uq_<t>_…`. Índice no único: `idx_<t>_…`, o el mismo nombre que una FK de `t` (MySQL lo crea solo). CHECK: `chk_<t>_…`. | `REFERENTIAL_CONSTRAINTS`, `KEY_COLUMN_USAGE`, `TABLE_CONSTRAINTS`, `STATISTICS` |

Notas:
- R10 fija el prefijo `chk_` porque es el que usan V1–V8 en más de 20 constraints. `ck_` es el error de la plantilla de la skill (se corrige en la pieza D).
- Un CHECK sin nombre explícito, que MySQL llama `<t>_chk_1`, falla R10. Es a propósito.
- Para el índice funcional `uq_lives_ledgers_initial_credit`, `STATISTICS.COLUMN_NAME` viene `NULL`: solo se valida el nombre.

### 5.4 Excepciones

`SchemaExceptions` es un `Map<String, String>` de **clave → motivo** (las claves de la sección 6). Mecánica:

1. Una violación cuya clave está en el mapa **no** hace fallar el test.
2. **Excepción obsoleta:** si una clave del mapa **ya no aparece** como violación (alguien corrigió la deuda), el test falla con `Excepción obsoleta: <clave>, sacala de SchemaExceptions`. Así la lista solo se achica y nunca queda basura. Implementarlo como un `@Test` más (`exceptionsAreStillNeeded`), que recalcula las violaciones de todas las reglas.
3. Agregar una clave nueva al mapa es una decisión que se justifica en la descripción del PR. Esta tarea **no** agrega ninguna fuera de las de la sección 6.

### 5.5 Criterios de aceptación (B)

1. Sobre `develop` tal como está, con las excepciones de la sección 6 → `./mvnw verify` pasa.
2. **Si aparece una violación que no está en la sección 6: no la agregues al mapa.** Avisale a Aylén con la clave y el mensaje. El inventario se armó leyendo los SQL, y el test es la verdad.
3. Probá en una rama descartable (sin commitear) que cada una de estas migraciones hace fallar la regla indicada:
   - `ALTER TABLE coin_holds ADD COLUMN note VARCHAR(20) NULL;` sin tocar `coin_holds_audit` → falla R08 y R09.
   - Lo anterior + la columna en `coin_holds_audit`, pero sin recrear los triggers → falla R09 (solo R09).
   - Una tabla nueva sin `created_user` → falla R04.
   - Una FK sin `ON DELETE RESTRICT` explícito → falla R10 (MySQL la informa como `NO ACTION`).
   - `CONSTRAINT ck_x CHECK (...)` en una tabla nueva → falla R10.
4. Sacar temporalmente del mapa `R06:coin_holds.expires_at` → el test falla. Agregar temporalmente una clave inventada `R05:no_existe` → falla `exceptionsAreStillNeeded`. (Originalmente era `R05:coin_holds`, que ya no es violación: ver 0.4.)

---

## 6. Inventario de excepciones (estado de `develop` al 2026-09-26)

Relevado leyendo `V1`…`V20260925122321`. Cargalas **tal cual** en `SchemaExceptions`, con este motivo:

> **Revisión de la PR #74 (ver 0.4):** las cinco claves `R05:*` salen del mapa porque `deleted_datetime` es opcional. Quedan 8 claves.

| Clave | Tipo | Motivo (texto del mapa) |
|---|---|---|
| `R03:outbox_events` | Permanente | PK BIGINT AUTO_INCREMENT por orden estricto de publicación (CLAUDE.md) |
| `R03:processed_events` | Permanente | Tabla técnica de idempotencia: PK event_id (registerIfAbsent) |
| `R05:coins_ledgers` | A decidir | Append-only, nunca se borra; CLAUDE.md pide deleted_datetime igual. Decisión pendiente (follow-up) |
| `R05:lives_ledgers` | A decidir | Ídem coins_ledgers |
| `R05:inventory_items` | Deuda | Falta deleted_datetime (follow-up) |
| `R05:coin_holds` | Deuda | Falta deleted_datetime (follow-up) |
| `R05:life_holds` | Deuda | Falta deleted_datetime (follow-up) |
| `R06:coin_holds.expires_at` | Deuda | Sufijo _at en lugar de _datetime (follow-up) |
| `R06:life_holds.expires_at` | Deuda | Ídem |
| `R06:outbox_events.published_at` | Deuda | Ídem |
| `R06:processed_events.processed_at` | Deuda | Ídem |
| `R10:life_parameters.ck_life_parameters` | Deuda | Prefijo ck_ en lugar de chk_life_parameters_ (follow-up) |
| `R10:cohort_archive_jobs.ck_cohort_archive_fields` | Deuda | Prefijo ck_ en lugar de chk_cohort_archive_jobs_ (follow-up) |

`outbox_events` y `processed_events` no aparecen en R05 porque son técnicas (R05 aplica solo a las de negocio).

---

## 7. Pieza C — Flyway en prod

En `src/main/resources/application-prod.properties`, el bloque de `out-of-order` (las 4 líneas: los 3 comentarios y la propiedad) quedó así. El texto original del handoff decía que la CI lo garantizaba; con D6 y la revisión de la PR #74 dice que S3 se verifica si se corre:

```properties
# En prod el orden de las migraciones es estricto. check-migrations.sh (regla S3,
# ver skill migraciones-flyway) verifica que toda migracion nueva tenga version
# mayor que la ultima de develop, si se corre: lo hacen el hook de pre-push
# (opcional) y el revisor. No hay CI que lo haga cumplir en los PR a develop.
# Si una llega desordenada, Flyway falla al arrancar, sin tocar datos.
spring.flyway.out-of-order=false
# Nunca permitir que Flyway borre el esquema en prod (ya es el default; queda explicito).
spring.flyway.clean-disabled=true
```

`application-dev.properties` **no se toca**: en dev, `out-of-order=true` sigue sirviendo para bases locales que ya aplicaron migraciones de otra rama.

Aceptación: `./mvnw verify` pasa. No hay prod desplegado todavía, así que el cambio no afecta ninguna base existente.

## 8. Pieza D — Skills y `CLAUDE.md`

Solo cambios de texto. Que la guía diga lo mismo que exigen los chequeos (con D6, locales: no hay CI en los PR a `develop`):

**`.claude/skills/migraciones-flyway/SKILL.md`**
- Sacar la mención de que `out-of-order=true` está activo en prod. Reemplazarla por: "solo en dev; en prod es `false`, y el orden lo verifica el chequeo S3 de `check-migrations.sh` (hook `pre-push` y `revisor`), siempre que se corra".
- En "Modificar una tabla existente", mantener los 4 pasos y agregar al final: "`SchemaConformanceTest` (R08/R09) falla si falta el paso 3 o el 4".
- Agregar una sección **"Antes de commitear una migración"**: `bash .github/scripts/check-migrations.sh origin/develop` (con Git Bash, después de `git fetch origin`) y `./mvnw verify`.
- Agregar: "Si `SchemaConformanceTest` falla por algo existente que no es tuyo, no lo agregues a `SchemaExceptions` sin justificarlo en el PR".

**`.claude/skills/migracion-mysql/SKILL.md`**
- Paso 3: cambiar `V<n>__desc.sql` por `V<yyyyMMddHHmmss>__desc.sql` (remitir a `migraciones-flyway`).
- Plantilla: reemplazar los cuatro `ck_student_accounts_…` por `chk_student_accounts_…_nonneg`, igual que `V1`.
- Sección `_audit`: reemplazar los dos "preguntar" por lo que ya está implementado: el espejo se carga con triggers `AFTER INSERT`/`AFTER UPDATE` (`V10`), `version BIGINT AUTO_INCREMENT` es la PK y las tablas técnicas **sí** llevan `_audit` (`V9`).
- En "Verificación", agregar: `SchemaConformanceTest` corre dentro de `./mvnw verify` y valida esta skill contra el esquema real.

**`CLAUDE.md`**, sección "Comandos": agregar un ítem (texto final, con D6):
> - **Chequeo de migraciones (harness 2026-09-26, no corre en `verify.yml` por la cuota de Actions):** `bash .github/scripts/check-migrations.sh origin/develop`, con Git Bash, después de `git fetch origin`. Opcionalmente automático por persona con `git config core.hooksPath .githooks` (hook de `pre-push`). Las reglas de esquema las verifica `SchemaConformanceTest` dentro de `./mvnw verify`. Siempre que el diff toca `src/main/resources/db/migration/`, antes de aprobar, el `revisor` corre `check-migrations.sh` y confirma en el informe de `probador-integracion` que `SchemaConformanceTest` pasó (el `revisor` no corre tests).

---

## 9. Plan de ejecución

Un commit por tarea, en este orden, en `feature/migration-harness`. Mensajes en formato Conventional Commits (como el resto del repo). La columna "Commit" tiene los commits reales (con D6, los mensajes cambiaron respecto del plan).

| # | Tarea | Commit |
|---|---|---|
| 0 | *(hecho)* Este handoff | `docs(db): handoff del harness de migraciones` |
| 1 | Pieza A: script + tests bats (4.5) + hook `pre-push` (D6: sin job en `verify.yml`) | `c65aaa6 chore(db): add local migration check script, tests and pre-push hook` |
| 2 | Pieza B: `SchemaConformanceTest` + `SchemaExceptions`. Probar los criterios 5.5 | `3c173cc test(db): enforce schema conventions on the migrated MySQL schema` |
| 3 | Pieza C: prod properties | `1f71325 fix(db): strict migration order in prod` |
| 4 | Pieza D: skills + `CLAUDE.md`, y el paso en `revisor.md` (D4) | `69171ec docs(db): align migration skills with the local harness checks` y `71dfa46 docs(db): make the revisor explicitly run the migration checks` |
| — | Revisión de la PR #74 (2w2-urbinamatias): ver 0.4 | `5aa5f25`, `4a135ec`, `34a6bbf`, `05e9438`, `a305259` y el de este cambio |
| 5 | Antes del PR: correr el subagente `probador-integracion` y después `revisor`; usar la skill `controlador-rama-destino` antes del push | — |
| 6 | PR a `develop`. En la descripción: qué atrapa cada pieza, la tabla de la sección 6, la salida de los criterios 5.5 y la de bats (4.4); con D6 no hay job que la muestre | — |
| 7 | Devolución final del handoff (0.3) | — |

**Definición de terminado:**
- [ ] `./mvnw verify` pasa en local. ~~Y en la CI (job `test`)~~: no corre en los PR a `develop` (D6).
- [ ] ~~El job `migrations` aparece en el PR y pasa~~ (D6). En su lugar: bats con los 21 tests en verde y `check-migrations.sh origin/develop` en `exit 0`, con la salida pegada en el PR.
- [ ] Los criterios 5.5 se probaron a mano y la salida está pegada en el PR.
- [ ] `SchemaExceptions` tiene exactamente las claves de la sección 6: 8, sin las `R05:*` (ver 0.4).
- [ ] No se modificó ninguna migración existente ni ninguna entidad.
- [ ] Solo se tocaron los archivos de la sección 11 (actualizada por D4).
- [ ] Se publicó la devolución final (0.3).

## 10. Después del merge (no es parte de esta tarea)

**Aylén — branch protection de `develop` (y `main`):**
- Require a pull request before merging.
- Require status checks: `check-pr-naming-convention`. **No** marcar `test` ni `migrations` en `develop`: `migrations` no existe y `test` no corre en los PR a `develop` (D6). Si se marcan, ningún PR a `develop` se puede mergear. `test` sí se puede pedir en `main`.
- **Require branches to be up to date before merging.** Con D6 no alcanza para cerrar la carrera de S3: después de actualizar la rama, alguien tiene que volver a correr el chequeo (hook `pre-push` o `revisor`).

**Aylén — follow-up de deuda** (vacía la lista de la sección 6, una PR por grupo):
1. `ck_` → `chk_` en `life_parameters` y `cohort_archive_jobs` (`DROP CHECK` + `ADD CONSTRAINT`, sin impacto en código).
2. ~~`deleted_datetime` en `inventory_items`, `coin_holds` y `life_holds`~~: descartado, es opcional (ver 0.4).
3. ~~Decidir con el equipo `R05` en los ledgers~~: resuelto, es opcional (ver 0.4).
4. Renombrar las columnas `_at` → `_datetime` con expand/contract (toca el relay del outbox y los holds: es la más cara, va última).

Cada ítem, al corregirse, hace fallar `exceptionsAreStillNeeded` hasta que se saque su clave. Así se ve el avance.

---

## 11. Archivos y tamaño estimado

Es la lista cerrada de archivos que toca esta tarea (ver D4). Las líneas son una estimación de las **agregadas**, incluidos comentarios y Javadoc al estilo del repo. Sirve para dimensionar la revisión y para el disparador D8 (más del doble).

| Pieza | Archivo | Tipo | Líneas estimadas |
|---|---|---|---|
| A | `.github/scripts/check-migrations.sh` | nuevo | 90 – 130 |
| A | `.github/scripts/test/check-migrations.bats` | nuevo | 130 – 180 |
| A | ~~`.github/workflows/verify.yml`~~ | no se toca (D6) | 0 |
| A | `.githooks/pre-push` (D4) | nuevo | ~20 |
| B | `src/test/java/.../support/schema/SchemaConformanceTest.java` | nuevo | 300 – 420 |
| B | `src/test/java/.../support/schema/SchemaExceptions.java` | nuevo | 40 – 60 |
| B | *(opcional)* `src/test/java/.../support/schema/SchemaSnapshot.java`: carga `INFORMATION_SCHEMA` una sola vez para todas las reglas | nuevo | 80 – 120 |
| C | `src/main/resources/application-prod.properties` | modificado | ±6 |
| D | `.claude/skills/migraciones-flyway/SKILL.md` | modificado | ±15 |
| D | `.claude/skills/migracion-mysql/SKILL.md` | modificado | ±15 |
| D | `CLAUDE.md` | modificado | +2 |
| D | `.claude/agents/revisor.md` (D4) | modificado | ~+16 |
| **Total** | | | **≈ 700 – 950** |

Distribución: alrededor del 85 % es código de verificación (script, tests bats y test Java). Lo que corre en producción es solo el cambio de C (6 líneas de configuración). La pieza más grande y la que más conviene revisar con atención es `SchemaConformanceTest`, porque sus consultas definen qué significa "cumplir la normativa".

`SchemaSnapshot` es la única decisión de forma que queda abierta, y es tuya: si el test pasa de ~400 líneas, conviene extraerla. Si no, no.
