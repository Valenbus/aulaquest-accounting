# Runbook: chequeo de los ledgers antes de desplegar la inmutabilidad en la base

Qué correr en una base ya migrada (la de la instancia oficial, la de la mesh o una local con datos)
**antes** de desplegar la versión que trae `V20261117184244__ledgers_db_immutability.sql`.

> **Regla de oro:** nunca se corrige un asiento con un `UPDATE` ni un `DELETE` a mano. Los ledgers
> son inmutables, y después de esta migración la base tampoco lo deja. Un asiento roto se informa y
> lo resuelve el equipo con una decisión explícita.

## Por qué hace falta

La migración agrega dos `CHECK` a `coins_ledgers`. MySQL los valida contra **todas las filas que ya
existen**:

- `chk_coins_ledgers_amount_sign`: ningún asiento vale 0, los créditos son positivos, los débitos
  negativos y `COINS_REVERSAL` va en cualquiera de los dos sentidos.
- `chk_coins_ledgers_reversion_link`: `reversion_of_id` está si y solo si el asiento es
  `COINS_REVERSAL`.

Si una fila ya guardada viola alguno, por ejemplo un asiento cargado a mano en una prueba, el
`ALTER TABLE` falla, Flyway frena y **el servicio no arranca**.

Los triggers `BEFORE INSERT`, que exigen que una reversión apunte a un asiento de su misma cuenta,
solo miran las filas nuevas. Una reversión ya guardada que apunta a otra cuenta no hace fallar la
migración, pero es un dato roto y conviene saberlo.

La aplicación siempre respetó estas reglas (`CoinsLedgerEntryEntity`, `LivesLedgerEntryEntity`), así
que en una base que solo escribió el servicio las cuatro consultas devuelven 0 filas.

## Cuándo desplegar: el `ALTER` frena las escrituras de monedas

Agregar un `CHECK` no se hace en línea: MySQL reconstruye `coins_ledgers` y valida cada fila, y
mientras dura **ningún asiento de monedas se puede escribir**: cofres, liquidaciones, compras y
ajustes manuales esperan el lock de metadatos de la tabla hasta que termine el `ALTER`. No es el
lock de InnoDB, así que `innodb_lock_wait_timeout` no los corta; si la espera pasa el timeout del
cliente (el pool de conexiones de la app), fallan. Tarda según el tamaño de la tabla:

```sql
SELECT COUNT(*) FROM coins_ledgers;
```

Como referencia, 3,2 millones de filas tardaron unos 30 s en un MySQL 8.0 local (medido en la
review de la PR #549); pocos miles son segundos. Con más, desplegar fuera de los horarios de uso. Los
triggers se crean al instante y no frenan nada.

## Prechequeo del servidor: permiso para crear triggers

La migración crea seis triggers. Con el binary log prendido, MySQL solo lo deja si el usuario de la
app tiene `SUPER` o si el servidor tiene `log_bin_trust_function_creators` activada (es el mismo
requisito de `V10__create_audit_triggers.sql`).

```sql
SELECT @@log_bin, @@log_bin_trust_function_creators;
```

| Resultado | Qué hacer |
|---|---|
| `log_bin = 0` | Nada: sin binlog no hace falta el permiso |
| `log_bin = 1` y `log_bin_trust_function_creators = 1` | Nada |
| `log_bin = 1` y `log_bin_trust_function_creators = 0` | **No desplegar** hasta que quien administra el MySQL active la variable o le dé `SUPER` al usuario de la app. Si no, los `CHECK` se aplican y la migración falla en el primer trigger (ver "Si la migración ya falló", caso B) |

## Consultas

Con un usuario de solo lectura, sobre la base de Accounting. Las cuatro tienen que devolver 0 filas.
La 4 lee `flyway_schema_history`: si el usuario de solo lectura no la ve, correrla con uno que sí, o
pedírsela a quien administra la base.

```sql
-- 1. Asientos de monedas que harian fallar chk_coins_ledgers_amount_sign o chk_coins_ledgers_reversion_link
--    Tercera copia de la lista de signos (con la migracion y el H2) y ningun test la cubre:
--    un tipo de movimiento nuevo se suma tambien aca.
SELECT id, account_id, movement_type, amount, reversion_of_id, created_datetime
FROM coins_ledgers
WHERE NOT ((movement_type IN ('CHALLENGE_CREDIT', 'CHALLENGE_BONUS_CREDIT', 'CHALLENGE_ADJUSTMENT_CREDIT', 'CHEST_REWARD_CREDIT',
                              'CHEST_COIN_PRIZE_CREDIT', 'MANUAL_GRANT_CREDIT', 'CASINO_PAYOUT_CREDIT') AND amount > 0)
        OR (movement_type IN ('DIRECT_PURCHASE_DEBIT', 'AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT',
                              'COLLECTIVE_PURCHASE_DEBIT', 'COLLECTIVE_FORFEIT_DEBIT',
                              'CHALLENGE_ADJUSTMENT_DEBIT', 'MANUAL_GRANT_DEBIT', 'CASINO_BUY_IN_DEBIT') AND amount < 0)
        OR (movement_type = 'COINS_REVERSAL' AND amount <> 0))
   OR (movement_type = 'COINS_REVERSAL') <> (reversion_of_id IS NOT NULL);

-- 2. Reversiones de monedas ya guardadas que apuntan a un asiento de otra cuenta
SELECT r.id, r.account_id, o.id AS original_id, o.account_id AS original_account_id
FROM coins_ledgers r
JOIN coins_ledgers o ON o.id = r.reversion_of_id
WHERE o.account_id <> r.account_id;

-- 3. Lo mismo en vidas
SELECT r.id, r.account_id, o.id AS original_id, o.account_id AS original_account_id
FROM lives_ledgers r
JOIN lives_ledgers o ON o.id = r.reversion_of_id
WHERE o.account_id <> r.account_id;

-- 4. Que la migracion todavia no corrio en esta base (si ya corrio, el chequeo llega tarde)
SELECT version, success FROM flyway_schema_history WHERE version = '20261117184244';
```

## Qué hacer con el resultado

| Resultado | Qué significa | Qué hacer |
|---|---|---|
| 1, 2 y 3 vacías, 4 vacía | La base está limpia y la migración no corrió | Desplegar |
| La 1 devuelve filas | La migración va a fallar y el servicio no va a arrancar | **No desplegar.** Avisar al equipo con los ids. Es una base de pruebas con asientos cargados a mano: decidir si se recrea la base o si se espera. Nunca borrar ni editar las filas para que pase |
| La 2 o la 3 devuelven filas | La migración pasa, pero hay reversiones rotas de antes | Desplegar está bien. Informar al equipo con los ids: el historial de vidas las filtra por cuenta, pero las consultas de monedas que siguen el enlace de reversión no (`JpaCoinsLedgerRepository`, `JpaCourseEconomyRepository`), y la conciliación y la reversión de un intento también las pueden leer |
| La 4 devuelve una fila con `success = 0` | La migración ya se intentó y falló | Mirar el log del arranque: es la consulta 1 (caso A) o el permiso de los triggers (caso B). Seguir "Si la migración ya falló" |
| La 4 devuelve una fila con `success = 1` | La migración ya corrió | Las 1 a 3 ya no se pueden violar con filas nuevas; si devuelven algo, es de antes y se trata igual que arriba |

## Si la migración ya falló en el arranque

Como MySQL no hace transaccional el DDL, Flyway deja la migración anotada con `success = 0` en
`flyway_schema_history` (consulta 4) y lo que alcanzó a correr queda aplicado. Mientras esa fila
esté, **ninguna versión del servicio arranca**, tampoco la anterior: Flyway frena ante una migración
fallida. Para ver qué quedó:

```sql
SELECT CONSTRAINT_NAME FROM information_schema.TABLE_CONSTRAINTS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'coins_ledgers'
  AND CONSTRAINT_NAME IN ('chk_coins_ledgers_amount_sign', 'chk_coins_ledgers_reversion_link');
SHOW TRIGGERS WHERE `Table` IN ('coins_ledgers', 'lives_ledgers');
```

### Caso A: falló el `ALTER TABLE` de los `CHECK`

El log dice `Check constraint 'chk_coins_ledgers_...' is violated`.

1. El `ALTER TABLE` es la primera sentencia y, si falla, no deja nada: la primera consulta de arriba
   no devuelve ningún `CHECK` y no hay ningún `trg_*_ledgers_b*`.
2. Correr la consulta 1 para ver las filas.
3. Avisar al equipo con los ids. Salir de ese estado pide una decisión explícita: qué hacer con las
   filas que violan la regla (nunca editarlas ni borrarlas a mano) y recién entonces `flyway repair`,
   que borra la fila fallida para que la migración se vuelva a intentar.

### Caso B: los `CHECK` se aplicaron y falló un `CREATE TRIGGER`

El log habla de `SUPER` o de `log_bin_trust_function_creators` (`You do not have the SUPER privilege
and binary logging is enabled`).

Este caso existe porque la migración crea los `CHECK` antes que los triggers. Con el orden inverso
no haría falta el paso 3, pero la migración ya está en `develop` y no se edita: este es el único
paso manual que queda, y el prechequeo del servidor lo evita.

1. Los dos `CHECK` quedaron creados, y puede haber algún trigger. Un `flyway repair` con reintento
   así falla con `Duplicate check constraint name`: hay que sacar los `CHECK` antes. Los triggers no
   molestan, porque la migración los borra con `DROP TRIGGER IF EXISTS` antes de crearlos.
2. Resolver el permiso (prechequeo del servidor, arriba).
3. Con el servicio detenido, sacar los dos `CHECK` (no toca ninguna fila):

   ```sql
   ALTER TABLE coins_ledgers
       DROP CHECK chk_coins_ledgers_amount_sign,
       DROP CHECK chk_coins_ledgers_reversion_link;
   ```

4. `flyway repair` y arrancar el servicio: la migración se vuelve a aplicar entera.
