#!/bin/bash
# Restaura un backup de .compose/backup.sh (plan de resiliencia, 6.10).
# Por defecto lo carga en una base APARTE (accounting_restore_check), para probar
# el backup sin tocar la base que usa el servicio. Pisar la base real exige
# --into accounting de forma explicita y confirmarlo.
#
# Uso, parado en tpi-accounting/:
#   bash .compose/restore.sh .compose/backups/accounting-<fecha>.sql.gz
#   bash .compose/restore.sh <archivo> --into accounting     (pisa la base real)
# Despues, verificar la copia: docs/runbooks/backup-restore.md, "Prueba mensual".
set -euo pipefail

CONTAINER="${MYSQL_CONTAINER:-accounting-mysql}"
SOURCE_DB="${MYSQL_DATABASE:-accounting}"
FILE="${1:-}"
TARGET="accounting_restore_check"

if [[ -z "$FILE" || ! -f "$FILE" ]]; then
  echo "Uso: bash .compose/restore.sh <backup.sql.gz> [--into <base>]" >&2
  exit 1
fi
if [[ "${2:-}" == "--into" ]]; then
  TARGET="${3:?Falta el nombre de la base despues de --into}"
fi
if ! [[ "$TARGET" =~ ^[A-Za-z0-9_]+$ ]]; then
  echo "Nombre de base invalido: $TARGET" >&2
  exit 1
fi
if [[ "$TARGET" != "accounting_restore_check" ]]; then
  read -r -p "Esto BORRA la base '$TARGET' y la reemplaza por el backup. Escribi '$TARGET' para seguir: " answer
  if [[ "$answer" != "$TARGET" ]]; then
    echo "Cancelado." >&2
    exit 1
  fi
fi

# El dump trae "CREATE DATABASE/USE <base original>": se reescriben esas dos
# lineas para que todo caiga en la base destino. Los triggers se recrean porque
# el compose arranca MySQL con --log-bin-trust-function-creators=1 (ver CLAUDE.md).
gunzip -c "$FILE" \
  | sed -E "s/^(CREATE DATABASE \/\*!32312 IF NOT EXISTS\*\/ )\`$SOURCE_DB\`/\1\`$TARGET\`/; s/^USE \`$SOURCE_DB\`;/USE \`$TARGET\`;/" \
  | docker exec -i "$CONTAINER" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot \
      -e "DROP DATABASE IF EXISTS \`$1\`; CREATE DATABASE \`$1\`;" \
      && MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot' sh "$TARGET"

echo "Restaurado en la base '$TARGET'."
docker exec "$CONTAINER" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot -N -e "
  SELECT CONCAT(\"Migraciones aplicadas: \", COUNT(*)) FROM \`$1\`.flyway_schema_history WHERE success = 1;
  SELECT CONCAT(\"Triggers: \", COUNT(*)) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = \"$1\";
  SELECT CONCAT(\"Cuentas: \", COUNT(*)) FROM \`$1\`.student_accounts;"' sh "$TARGET"
