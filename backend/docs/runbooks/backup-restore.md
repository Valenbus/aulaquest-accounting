# Backup y restauración de la base de Accounting

Plan de resiliencia, 6.10. La base MySQL es la única fuente de verdad del servicio: el ledger responde "¿por qué el alumno tiene exactamente esto?". Kafka y el outbox no se respaldan: Kafka es transporte y el outbox publicado se borra a los 7 días por diseño.

> Un backup que nunca se restauró no es un backup. La parte importante de este documento es la **prueba mensual**.

## Qué hay en el repo (desarrollo)

| Script | Qué hace |
|---|---|
| `.compose/backup.sh` | `mysqldump` consistente (`--single-transaction`) de la base `accounting` del contenedor `accounting-mysql`, con triggers, rutinas y eventos. Guarda en `.compose/backups/` (ignorado por git) y conserva los últimos 7 (`BACKUP_KEEP`). |
| `.compose/restore.sh <archivo>` | Carga el backup en una base **aparte**, `accounting_restore_check`, y muestra cuántas migraciones, triggers y cuentas trae. Para pisar la base real hay que pedirlo con `--into accounting` y confirmarlo escribiendo el nombre. |

Los dos se corren parados en `tpi-accounting/`, con Git Bash, y con el compose levantado (`cd .compose && docker compose up -d`). Usan la contraseña de root del propio contenedor: nunca pasa por la línea de comandos del host.

```bash
bash .compose/backup.sh
bash .compose/restore.sh .compose/backups/accounting-<fecha>.sql.gz
```

Variables opcionales: `MYSQL_CONTAINER` (por defecto `accounting-mysql`), `MYSQL_DATABASE` (por defecto `accounting`) y `BACKUP_KEEP` (por defecto 7).

## Producción

Estos scripts son para desarrollo. En un MySQL administrado (RDS, Cloud SQL, el MySQL de `tpi-system-compose`), el backup lo configura quien administra la plataforma. Hay que pedirle:

- Backup diario automático, con retención mínima de 7 diarios y 4 semanales, guardado fuera del volumen de la base.
- Que el backup incluya los triggers (la tabla `<tabla>_audit` se llena por trigger). Con `mysqldump`: `--single-transaction --routines --triggers`.
- Que el servidor de restauración tenga `log_bin_trust_function_creators=1` o que el usuario tenga `SUPER`: sin eso los triggers no se recrean (ver `CLAUDE.md`, "Comandos"). Que sea persistente, no un `SET GLOBAL` que se pierde al reiniciar (`docs/runbooks/migracion-fallida.md`).
- Que en el servidor de restauración exista el usuario que figura como `DEFINER` de los triggers, o que quien restaura tenga permiso para crearlos con otro `DEFINER` (sección siguiente).
- El binlog en `ROW` (o `MIXED`), que también pide la retención de auditoría (`CLAUDE.md`, "Comandos").
- El RPO acordado (cuántos datos se pueden perder) y el RTO (cuánto se tarda en volver).

## Triggers y `DEFINER`

Ningún `CREATE TRIGGER` de las migraciones declara `DEFINER` (#529, DB-05). MySQL entonces guarda como dueño del trigger al usuario que corrió la migración, el usuario de la app, y el trigger se ejecuta con sus permisos. `mysqldump` copia ese `DEFINER` en el backup.

**El riesgo:** si ese usuario deja de existir, todo `INSERT` o `UPDATE` sobre una tabla auditada falla con el error 1449 (`The user specified as a definer ... does not exist`). No se puede escribir nada de negocio, porque casi todas las tablas tienen trigger de auditoría. Pasa si:

- **se cambia el usuario de la app** por otro (otro nombre u otro host), en vez de cambiarle la clave;
- **se restaura en otro servidor** donde ese usuario no existe.

**Rotar credenciales:**

- Cambiar la clave del mismo usuario (`ALTER USER ... IDENTIFIED BY ...`) no afecta a los triggers.
- Si hay que pasar a otro usuario, el viejo no se borra: se bloquea con `ALTER USER ... ACCOUNT LOCK`. Un usuario bloqueado no puede conectarse, pero los triggers de los que es `DEFINER` siguen funcionando. Pasar los triggers al usuario nuevo exige recrearlos: es una migración nueva y se acuerda con el equipo.

**Restaurar en otro servidor:**

- Crear antes el usuario que figura como `DEFINER` (puede quedar bloqueado, como arriba).
- Quien restaura necesita permiso para crear triggers con un `DEFINER` que no es él: `SUPER`, `SET_USER_ID` (MySQL 8.0) o `SET_ANY_DEFINER` (desde 8.2). Si no lo tiene, la carga del backup falla en el primer trigger.

**Control:** qué `DEFINER` tienen los triggers y si ese usuario existe en el servidor (como root):

```sql
SELECT t.DEFINER, COUNT(*) AS triggers,
       EXISTS (SELECT 1 FROM mysql.user u WHERE CONCAT(u.User, '@', u.Host) = t.DEFINER) AS existe
FROM information_schema.TRIGGERS t
WHERE t.TRIGGER_SCHEMA = DATABASE()
GROUP BY t.DEFINER;
```

Lo esperado es una sola fila, la del usuario que corre las migraciones, con `existe = 1`. Un `existe = 0` es el error 1449 esperando la primera escritura.

## Prueba mensual de restauración

Una vez por mes, con el último backup:

1. **Restaurar en una base aparte:** `bash .compose/restore.sh <último backup>`. Tiene que mostrar las migraciones, los triggers y las cuentas. Después, parado en `accounting_restore_check`, correr la consulta de `DEFINER` de la sección anterior: ningún `existe = 0`.
2. **Levantar el servicio contra la copia, sin efectos hacia afuera.** La copia trae filas del outbox sin publicar y el servicio, prendido normal, las mandaría a Kafka. Por eso se levanta con los jobs y los consumidores apagados:

   ```bash
   DB_URL="jdbc:mysql://localhost:3306/accounting_restore_check?useSSL=false&allowPublicKeyRetrieval=true" \
   DB_USER=root DB_PASSWORD=root \
   mvn spring-boot:run -Dspring-boot.run.profiles=dev -Dspring-boot.run.arguments="\
   --accounting.messaging.scheduling-enabled=false --accounting.messaging.consumers-enabled=false \
   --accounting.messaging.administration-listener-enabled=false --app.accounts.lifecycle-enabled=false \
   --app.coins.reconciliation.enabled=true --app.lives.reconciliation.enabled=true"
   ```

   Que arranque ya es una verificación: Flyway valida que el esquema coincida con las migraciones y `MysqlConnectionGuard` prueba la idempotencia y la zona horaria.
3. **Conciliar contra el ledger.** Para cada cohorte, los reportes de solo lectura de monedas y vidas (ADMIN) tienen que dar cero descuadres:

   ```bash
   H='-H X-Principal-Type:user -H X-User-Id:00000000-0000-4000-8000-0000000000ad -H X-User-Roles:ADMIN'
   curl -s $H localhost:8090/api/accounting/courses/<courseId>/coins-reconciliation
   curl -s $H localhost:8090/api/accounting/courses/<courseId>/lives-reconciliation
   ```

   En dev no hay Gateway: los headers de identidad se mandan a mano. Nunca contra un servicio expuesto.
4. **Anotar** la fecha del backup (RPO real) y cuánto tardaron los pasos 1 y 2 (RTO real).
5. **Borrar la copia:** `docker exec accounting-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -e "DROP DATABASE accounting_restore_check"'`.

## Después de restaurar la base real

Si alguna vez se restaura la base que usa el servicio:

- El relay vuelve a publicar lo que estaba pendiente en el outbox. Los receptores deduplican por `eventId`, así que un reenvío no duplica nada.
- Lo que pasó entre el backup y la restauración se perdió en Accounting, pero puede seguir en Kafka. Los consumidores vuelven a leer desde el offset confirmado del grupo, que es posterior al backup: esos eventos **no** se reprocesan solos. Hay que evaluarlo caso por caso con el equipo antes de reabrir el servicio.
- Las correcciones de saldo se hacen siempre con un asiento compensatorio pedido por un ADMIN, nunca editando la base a mano.
