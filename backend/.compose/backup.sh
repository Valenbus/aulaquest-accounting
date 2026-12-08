#!/bin/bash
# Backup de la base de Accounting del compose de desarrollo (plan de resiliencia, 6.10).
# Saca un dump consistente sin frenar escrituras (--single-transaction, InnoDB) e
# incluye los triggers de auditoria, sin los cuales la copia no sirve. Usa la
# contrasenia de root del propio contenedor: nunca pasa por la linea de comandos
# del host. Guarda en .compose/backups/ (ignorado por git) y conserva los
# ultimos BACKUP_KEEP dumps (7 por defecto).
#
# Uso, parado en tpi-accounting/:  bash .compose/backup.sh
# Prod: este script es para dev. En un MySQL administrado el backup lo configura
# quien lo administra (ver docs/runbooks/backup-restore.md).
set -euo pipefail

CONTAINER="${MYSQL_CONTAINER:-accounting-mysql}"
DATABASE="${MYSQL_DATABASE:-accounting}"
KEEP="${BACKUP_KEEP:-7}"
DIR="$(cd "$(dirname "$0")" && pwd)/backups"
FILE="$DIR/${DATABASE}-$(date -u +%Y%m%dT%H%M%SZ).sql.gz"

if ! [[ "$KEEP" =~ ^[1-9][0-9]*$ ]]; then
  echo "BACKUP_KEEP tiene que ser un entero positivo (vale '$KEEP')" >&2
  exit 1
fi
if ! docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null | grep -q true; then
  echo "El contenedor $CONTAINER no esta corriendo: cd .compose && docker compose up -d" >&2
  exit 1
fi

mkdir -p "$DIR"
# Se escribe primero en un .partial: un dump cortado a la mitad nunca queda
# con el nombre de un backup valido.
docker exec "$CONTAINER" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot \
    --single-transaction --routines --triggers --events --set-gtid-purged=OFF \
    --databases "$1"' sh "$DATABASE" | gzip > "$FILE.partial"
mv "$FILE.partial" "$FILE"
echo "Backup listo: $FILE ($(du -h "$FILE" | cut -f1))"

# Retencion: borra solo backups de esta base, del mas viejo al mas nuevo.
ls -1t "$DIR"/"${DATABASE}"-*.sql.gz 2>/dev/null | tail -n +"$((KEEP + 1))" | while read -r old; do
  rm -f -- "$old"
  echo "Retencion: borrado $old"
done
