# Migración de Flyway que falló a la mitad

Qué hacer cuando el servicio no arranca porque una migración falló (#529, DB-03 y DB-04). Vale para cualquier
migración. La de inmutabilidad de los ledgers tiene además su propio runbook, con sus consultas:
`docs/runbooks/ledgers-precheck-inmutabilidad.md`.

## Por qué "flyway repair y volver a correr" no alcanza

MySQL no puede deshacer un DDL: cada `ALTER TABLE`, `DROP TRIGGER` o `CREATE TRIGGER` se confirma solo, apenas
termina. Una migración que falla en la tercera sentencia deja aplicadas las dos primeras.

Una migración que agrega una columna a una tabla auditada tiene que recrear sus triggers, porque los triggers de
auditoría nombran cada columna. Casi todas lo hacen en este orden: `ALTER TABLE` (la tabla y su `_audit`), `DROP
TRIGGER` y `CREATE TRIGGER`. Algunas, como las dos de organización, borran los triggers antes del `ALTER`. En
cualquier orden, si falla el `CREATE TRIGGER` (el caso típico: falta `log_bin_trust_function_creators`, ver abajo):

- la columna ya existe;
- los triggers viejos ya se borraron y los nuevos no se crearon, así que **la tabla queda sin auditoría**;
- Flyway anota la migración como fallida y el servicio no arranca.

Un `flyway repair` borra esa anotación, y al arrancar Flyway vuelve a correr la migración **entera, desde la primera
sentencia**. El `ALTER TABLE` falla con `Duplicate column name` y se vuelve al punto de partida. Por eso, antes del
`repair`, hay que dejar la base como estaba antes de la migración.

Varias migraciones viejas dicen en su comentario "flyway repair y volver a correr". Ese paso solo funciona después de
deshacer lo que la migración alcanzó a aplicar, como explica este runbook. Las migraciones mergeadas no se editan, así
que el comentario queda como está.

## Antes de tocar nada

1. **Servicio detenido.** Con una sola instancia en la mesh alcanza con no levantarlo. Mientras una tabla auditada no
   tenga triggers, lo que se escriba ahí no deja historial.
2. **Backup de la base como está ahora** (`docs/runbooks/backup-restore.md`). Los pasos de abajo borran columnas e
   índices que la migración agregó.
3. **El error exacto**, del log del servicio: qué sentencia falló y con qué código de MySQL.
4. **Qué migración falló:**

   ```sql
   SELECT installed_rank, version, description, script, success, installed_on
   FROM flyway_schema_history
   WHERE success = 0;
   ```

## Ver qué alcanzó a aplicar

Abrir el `.sql` de esa versión (`src/main/resources/db/migration/`) y compararlo, sentencia por sentencia, con la base:

```sql
-- Columnas, índices y CHECK de la tabla (y de su _audit)
SHOW CREATE TABLE <tabla>;
SHOW CREATE TABLE <tabla>_audit;

-- Triggers que existen hoy sobre esa tabla
SHOW TRIGGERS WHERE `Table` = '<tabla>';
```

Las sentencias que ya se ven en la base se aplicaron. La primera que no se ve es la que falló.

## Deshacer lo aplicado

En orden inverso al de la migración, deshacer solo lo que se aplicó:

| Lo que hizo la migración | Cómo se deshace |
|---|---|
| `ADD COLUMN x` | `ALTER TABLE <tabla> DROP COLUMN x` |
| `ADD KEY` / `ADD UNIQUE KEY k` | `ALTER TABLE <tabla> DROP INDEX k` |
| `ADD CONSTRAINT c CHECK (...)` | `ALTER TABLE <tabla> DROP CHECK c` |
| `DROP TRIGGER t` (y su `CREATE` no llegó) | Recrear `t` como estaba **antes** de la migración (abajo) |
| `CREATE TRIGGER t` (ya creado con la versión nueva) | `DROP TRIGGER t`, y después recrearlo como estaba antes |

**Cómo encontrar la versión anterior de un trigger:** es el último `CREATE TRIGGER <nombre>` en una migración de
versión **menor** que la que falló:

```bash
git grep -n "CREATE TRIGGER <nombre>" -- src/main/resources/db/migration/
```

Copiar ese bloque completo y correrlo tal cual, con el mismo `DELIMITER`.

**Frenar y avisar al equipo, sin seguir solo, si la migración:**

- borró una columna o una tabla (`DROP COLUMN`, `DROP TABLE`): lo borrado solo vuelve desde el backup;
- cambió datos (`UPDATE`, `INSERT ... SELECT`): hay que decidir qué filas quedaron cambiadas;
- toca `coins_ledgers` o `lives_ledgers`: seguir `ledgers-precheck-inmutabilidad.md`;
- es una de las dos migraciones que solo corren sobre una base vacía (abajo).

## Recién entonces, `repair` y arranque

1. Confirmar que la base quedó como antes de la migración: lo que muestra `SHOW CREATE TABLE` y `SHOW TRIGGERS`
   coincide con el estado de la versión anterior.
2. `flyway repair` contra esa base. El proyecto no trae la CLI de Flyway: se usa la CLI o su imagen de Docker,
   apuntando a la base. En este caso lo que hace es borrar de `flyway_schema_history` la fila con `success = 0`.
3. Arrancar el servicio. Flyway vuelve a correr la migración entera, ahora desde un estado limpio.
4. Comprobar que la migración quedó con `success = 1` en `flyway_schema_history` y que la tabla tiene todos sus
   triggers (`SHOW TRIGGERS`), con la versión nueva.

## Las dos migraciones que solo corren sobre una base vacía

`V20261024030000__student_accounts_organization.sql` y `V20261024030100__messaging_and_audit_organization.sql` se
editaron después de mergeadas y agregan `organization_id` `NOT NULL` sin valor por defecto. Su precondición es que
toda base se recree desde un volumen vacío antes de aplicarlas (está en el encabezado de cada una y en `CLAUDE.md`,
"Comandos"). Si fallan:

- **No se reparan.** El encabezado lo dice: una base que ya aplicó una versión anterior no pasa la validación de
  checksum y hay que recrearla.
- Sobre una base con datos, la primera deja `organization_id = ''` en todas las cuentas y la segunda puede quedar a
  medio aplicar (borra triggers y falla en un `CHECK`). La salida es recrear la base desde vacío, nunca completarla a
  mano.

## Prevenir: `log_bin_trust_function_creators` persistente

La falla más común al recrear triggers es `You do not have the SUPER privilege and binary logging is enabled` (error
1419). Con el binlog prendido, MySQL exige `SUPER` o `log_bin_trust_function_creators = 1` para crear triggers
(`CLAUDE.md`, "Requisito para MySQL de producción").

Un `SET GLOBAL log_bin_trust_function_creators = 1` **se pierde cuando MySQL se reinicia**, y la próxima migración que
recree un trigger falla a la mitad. Hay que dejarlo persistente:

- **MySQL propio:** `SET PERSIST log_bin_trust_function_creators = 1;` (sobrevive al reinicio), o la opción
  `--log-bin-trust-function-creators=1` al arrancar el servidor, como hacen `.compose/docker-compose.yml` y
  `.tpi/platform/db/mysql.yml`.
- **MySQL administrado** (RDS, Cloud SQL): no deja usar `SET PERSIST`. Se pide en la configuración de parámetros del
  servidor a quien lo administre.

Para comprobarlo después de cada reinicio:

```sql
SELECT @@GLOBAL.log_bin_trust_function_creators;   -- tiene que dar 1
```

## Prevenir: sentencias largas y el `socketTimeout`

Flyway corre con el pool del servicio, y `MysqlConnectionConfig` le pone `socketTimeout=60000` a toda conexión
(#529, DB-04: inferido, no medido). Un `ALTER TABLE` que reconstruye una tabla grande (las `_audit`, los ledgers)
puede tardar más de 60 s: el driver corta la conexión, Flyway anota la falla y el servidor puede terminar el DDL igual.
Se cae en el mismo estado de este runbook.

Mientras eso no cambie:

- Antes de desplegar una migración que toca una tabla grande, mirar su tamaño
  (`SELECT TABLE_ROWS, DATA_LENGTH + INDEX_LENGTH FROM information_schema.TABLES WHERE TABLE_NAME = '<tabla>'`).
- Las migraciones nuevas declaran `ALGORITHM` en esas tablas (skill `migraciones-flyway`), así un cambio que obligaría
  a copiar la tabla falla enseguida en vez de tardar sin avisar.
- Si el log muestra un corte por timeout durante una migración, revisar con `SHOW PROCESSLIST` si el `ALTER` sigue
  corriendo en el servidor, y esperar a que termine antes de seguir con los pasos de arriba.
