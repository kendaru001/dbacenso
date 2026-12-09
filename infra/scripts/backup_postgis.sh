#!/bin/sh
set -eu

BACKUP_DIR="${BACKUP_DIR:-/var/backups/dbacenso}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"
CONTAINER_NAME="${PG_CONTAINER:-dbacenso-postgis}"
PG_USER="${POSTGRES_USER:-dbacenso}"
PG_DB="${POSTGRES_DB:-dbacenso}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"

mkdir -p "$BACKUP_DIR"
OUT_FILE="$BACKUP_DIR/dbacenso_${STAMP}.dump"

echo "[backup] Generando respaldo PostGIS: $OUT_FILE"
docker exec "$CONTAINER_NAME" pg_dump -U "$PG_USER" -d "$PG_DB" -Fc > "$OUT_FILE"
sha256sum "$OUT_FILE" > "${OUT_FILE}.sha256"

echo "[backup] Limpiando respaldos mayores a ${RETENTION_DAYS} dias..."
find "$BACKUP_DIR" -type f -name "dbacenso_*.dump*" -mtime +"$RETENTION_DAYS" -delete

echo "[backup] Respaldo completado: $(ls -lh "$OUT_FILE")"
