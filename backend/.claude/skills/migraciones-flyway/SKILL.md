---
name: migraciones-flyway
description: Define cuándo se aplican las migraciones de Flyway en Accounting (arranque automático del servicio, no un paso separado de CI/CD) y qué hacer si hay que corregir una migración versionada que ya se mergeó a develop o main. Usar antes de crear una migración nueva (V<yyyyMMddHHmmss>__desc.sql), antes de editar una ya existente, o al decidir el pipeline de despliegue.
---

# migraciones-flyway

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (secciones "Comandos" y "Normas de la cátedra — Base de datos").
- Para el contenido SQL de una migración (nombres, tipos, columnas obligatorias), usar `migracion-mysql`. Este skill es sobre el *ciclo de vida* de las migraciones, no sobre su contenido.

## Decisión de equipo (2026-09-23): migración automática al bootear

Flyway corre automáticamente cuando arranca el servicio (comportamiento por defecto de Spring Boot), tanto en dev como en la imagen que publica `build-and-push.yml`. No hay, ni se agrega, un paso separado de migración en el pipeline de CI/CD.

**Por qué:**
- El proyecto no despliega varias instancias del mismo servicio en paralelo: `build-and-push.yml` solo compila y publica la imagen a GHCR, no hay job de deploy con réplicas. El riesgo que justifica separar la migración (dos instancias arrancando juntas y compitiendo por migrar) no aplica hoy.
- Flyway ya resuelve ese caso igual, con su propio lock: si dos instancias arrancan a la vez, una migra y la otra espera.
- Un paso de CI/CD separado agrega configuración (credenciales de MySQL en el pipeline, orden migrar-antes-de-desplegar) sin beneficio real a esta escala.

**Cuándo reabrir esta decisión:** si el proyecto pasa a correr con más de una instancia real en simultáneo (rolling deploy, load balancer), reevaluar moviendo la migración a un paso explícito del pipeline y aplicando expand/contract para cambios sin downtime.

## Migraciones versionadas: nunca se edita una ya mergeada

- **Versionadas (`V<yyyyMMddHHmmss>__desc.sql`; `V1` a `V12` son del esquema viejo):** se aplican una única vez, en orden, y quedan con checksum. Si alguien edita una ya aplicada, Flyway lo detecta como error (rompe la integridad del historial) — es la misma filosofía que ya tienen para `coins_ledgers`: nunca se "corrige" un paso ya aplicado, se agrega uno nuevo.
- Corregir un error en una migración ya mergeada a `develop`/`main` = escribir una migración nueva (con timestamp nuevo, ver abajo) que hace el `ALTER`/`DROP`/`CREATE` necesario para llegar al estado correcto.
- Antes de decidir si conviene editar o agregar una migración nueva, confirmar con `git log -- <archivo>` si ya se mergeó a `develop`/`main` (ver `no-pisar-trabajo`).
- `spring.flyway.out-of-order=true` está activo **solo en dev** (`application-dev.properties`): tolera que una migración con número menor se aplique después de una mayor, para cuando el MySQL local de alguien ya tiene aplicada una migración de otra rama en un orden distinto al de `develop` — hoy no hay forma de saber en qué estado está cada base local del equipo, así que tocar esto en dev podría cortar el arranque de cualquiera sin aviso (se evaluó sacarlo también de dev y se descartó por este motivo, ver la sección 7 de `docs/handoffs/2026-09-26-migration-harness.md`). **En prod es `false`** (2026-09-26, harness de migraciones): ahí el orden tiene que ser estrictamente creciente, y lo verifica `.github/scripts/check-migrations.sh` (regla S3), siempre que se corra — corrido por el hook de pre-push de quien lo tenga activado (`git config core.hooksPath .githooks`, opcional por persona) y, siempre, por el subagente `revisor` antes de aprobar cualquier PR que toque `src/main/resources/db/migration/` (ver "Antes de commitear una migración"). No hay job de CI para esto: se decidió no sumarlo a `verify.yml` para no competir con la cuota de GitHub Actions que cuida el equipo de infraestructura (ver la sección 0.4, D6, de `docs/handoffs/2026-09-26-migration-harness.md`). Si igual llega una migración desordenada a prod, Flyway falla al arrancar, sin tocar datos.
- **Decisión de equipo (2026-09-24): numeración por timestamp a partir de `V12`.** Revisar a mano qué número usa cada rama sin mergear (como se hizo para llegar a `V12`) no elimina la carrera, solo la detecta si a uno se le ocurre chequear. El corte no es una fecha de creación del archivo, es un número de versión: **`V1` a `V12` son correctas tal como están** (secuenciales, en el rango ya reservado), sea cual sea el orden en que terminen de mergearse — incluye `V11` (`coins_ledgers_history_index`, rama `feature/coins-ledger`), creada antes de esta decisión pero todavía sin mergear al 2026-09-24: no hace falta renombrarla, cae dentro del rango ya cerrado. Toda migración nueva **después de `V12`** se nombra `V<yyyyMMddHHmmss>__desc.sql` (por ejemplo `V20260924153000__add_campo.sql`) en vez de seguir con `V13`, `V14`... Dos personas casi nunca crean una migración en el mismo segundo, así que el número queda único sin coordinar nada. **No se renumeran migraciones ya mergeadas** (todo el rango `V1`...`V12`): Flyway compara los números como enteros, así que un timestamp (mucho más grande) siempre ordena después de cualquier `Vn` viejo sin necesitar `out-of-order` para esa transición puntual. `out-of-order` sigue activo en dev igual, como red de seguridad para el resto de los casos (por ejemplo, dos migraciones con timestamp creadas en ramas que se mergean en un orden distinto al de sus timestamps); en prod no hace falta, ver el punto anterior.

## Modificar una tabla existente (a diferencia de crear una nueva)

`nueva-entidad` y `migracion-mysql` cubren tablas nuevas. Para modificar una ya existente (el caso más común a futuro, por ejemplo agregar una columna), son **cuatro cambios que van juntos, en el mismo commit**:

1. El `ALTER TABLE` en una migración nueva (`V<yyyyMMddHHmmss>__desc.sql`).
2. El campo en la entidad JPA correspondiente. Con `spring.jpa.hibernate.ddl-auto=validate` (ver `application-dev.properties`/`application-prod.properties`), el servicio no arranca si la entidad y la tabla no coinciden — así que un desfasaje se nota enseguida. `./mvnw verify` también lo detecta: los tests de MySQL (`AbstractMySqlIntegrationTest`, con Testcontainers) corren Flyway completo y validan las entidades. Los tests que usan H2 no corren Flyway, así que solos no alcanzan.
3. La misma columna en la tabla espejo `<tabla>_audit`.
4. Borrar y volver a crear el trigger de auditoría de esa tabla: `V10__create_audit_triggers.sql` lista las columnas una por una (no hace `SELECT *`), así que un campo nuevo no aparece solo. Si se olvida este paso no falla nada en producción, pero `SchemaConformanceTest` (reglas R08/R09, `src/test/java/.../support/schema/`) lo detecta: falla si falta el paso 3 (la columna en `<tabla>_audit`) o el 4 (el trigger recreado).

**Cambios compatibles (no requieren downtime ni coordinación especial):** agregar una columna `NULL` o con `DEFAULT` no rompe filas existentes ni el código viejo. **Cambios que sí lo requieren:** renombrar o borrar una columna en uso. Ahí aplica expand/contract (agregar la nueva, migrar datos, recién en una migración posterior borrar la vieja) — no es algo exclusivo de un escenario con varias instancias corriendo, sirve igual con una sola instancia si el objetivo es no romper un despliegue a mitad de camino.

## Que una falla a la mitad se pueda deshacer (auditoría #529, 2026-11-19)

MySQL no deshace un DDL: una migración que falla en la tercera sentencia deja aplicadas las dos primeras, y `flyway repair` con reintento vuelve a correrla desde la primera (`Duplicate column name`). Cómo se recupera: `docs/runbooks/migracion-fallida.md`. Para que eso sea corto, una migración nueva:

- **Junta en un solo `ALTER TABLE` todos los cambios de cada tabla.** En MySQL 8 una sentencia DDL se aplica entera o no se aplica: menos sentencias, menos estados a medias.
- **Recrea los triggers al final, después de los `ALTER`, y los borra con `DROP TRIGGER IF EXISTS`.** Así la tabla pasa sin auditoría el menor tiempo posible, y el reintento no falla por un trigger que ya no estaba.
- **No dice en su comentario "flyway repair y volver a correr":** remite al runbook. Ese paso solo funciona después de deshacer lo aplicado.
- **Declara `ALGORITHM` en las tablas grandes** (las `_audit`, `audit_entries`, los ledgers, `outbox_events`, `processed_events`). Flyway corre con el pool del servicio, que corta una sentencia a los 60 s (`socketTimeout`, `MysqlConnectionConfig`). Con `ALGORITHM=INSTANT` (va solo, sin `LOCK`) o `ALGORITHM=INPLACE, LOCK=NONE`, un cambio que obligaría a copiar la tabla falla enseguida en vez de tardar sin avisar. Algunos cambios, como agregar un `CHECK` (revisa cada fila), no se pueden hacer así: esa migración lo dice en su comentario y en el PR, con el tamaño de la tabla en producción.
- **No depende de una base vacía.** Una columna `NOT NULL` nueva sobre una tabla con datos lleva `DEFAULT` o se llena en la misma migración (expand/contract, sección anterior). Si no hay otra forma, la precondición va en `CLAUDE.md` ("Comandos"), no solo en el comentario del SQL, y se acuerda con el equipo antes de mergear: dos migraciones ya la tienen (`V20261024030000` y `V20261024030100`, ver el runbook).

## Triggers de auditoría en tablas con cambios puramente operativos

- El criterio que ya usa `V10__create_audit_triggers.sql` para `coins_ledgers`/`lives_ledgers` (append-only por diseño de dominio → solo trigger de `INSERT`, nunca de `UPDATE`) se aplica a **cualquier** tabla donde la única modificación posible sea una transición de estado operativa, no una corrección de negocio — no es exclusivo de los ledgers.
- **Migraciones de datos sobre los ledgers:** desde `V20261117184244__ledgers_db_immutability.sql`, los triggers `BEFORE UPDATE` y `BEFORE DELETE` de `coins_ledgers` y `lives_ledgers` rechazan cualquier `UPDATE` o `DELETE`, también el de una migración: la migración falla y el servicio no arranca. Un `ALTER TABLE` no dispara triggers y sigue funcionando. Un dato a corregir en un ledger se corrige con un asiento compensatorio, nunca con una migración.
- **Un tipo de movimiento de monedas nuevo** se suma a `chk_coins_ledgers_amount_sign` en la misma migración que lo agrega al `ENUM` de `coins_ledgers`, al esquema H2 y a la consulta 1 de `docs/runbooks/ledgers-precheck-inmutabilidad.md`. `theSignCheckAgreesWithTheEntityForEveryMovementType` controla los dos primeros; la consulta del runbook no la controla ningún test. Si la migración del `ENUM` y la del `CHECK` vienen de PRs distintas, la segunda en mergearse tiene que traer `develop` y volver a correr `check-migrations.sh`: su versión tiene que quedar mayor que la última de `develop`.

## Antes de commitear una migración (harness 2026-09-26)

Dos chequeos, ninguno corre en CI: los corre la persona. Después, el `revisor` corre `check-migrations.sh` y confirma en el informe de `probador-integracion` que `SchemaConformanceTest` pasó (no corre tests):

1. `git fetch origin && bash .github/scripts/check-migrations.sh origin/develop` (Git Bash). Revisa lo commiteado, lo staged y lo que todavía no agregaste a git, así que sirve antes de commitear. Verifica nombre, que no se haya editado/borrado una migración ya mergeada, orden creciente y que no haya `UPDATE`/`DELETE`/`TRUNCATE` sobre `coins_ledgers`/`lives_ledgers`.
2. `./mvnw verify` — corre, entre otros, `SchemaConformanceTest` contra MySQL real (Testcontainers), que valida la normativa sobre el esquema resultante (columnas obligatorias, `_audit` espejo, triggers completos, nombres de constraints).

Si `SchemaConformanceTest` falla por algo que ya existía y no es tuyo, **no lo agregues a `SchemaExceptions` para que pase**: es deuda de otra tarea (ver la tabla de excepciones en `docs/handoffs/2026-09-26-migration-harness.md`, sección 6) — avisá y justificalo en el PR en vez de taparlo.

## Al terminar

Explicar en lenguaje simple qué migración se creó (nunca cuál se editó, si ya estaba mergeada) y confirmar que `./mvnw verify` sigue pasando.
