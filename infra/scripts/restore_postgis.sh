#!/bin/sh
set -eu

if [ "$#" -lt 1 ]; then
    echo "Uso: $0 /ruta/al/respaldo.dump" >&2
    exit 1
fi

DUMP_FILE="$1"
CONTAINER_NAME="${PG_CONTAINER:-dbacenso-postgis}"
PG_USER="${POSTGRES_USER:-dbacenso}"
PG_DB="${POSTGRES_DB:-dbacenso}"

if [ ! -f "$DUMP_FILE" ]; then
    echo "Archivo no encontrado: $DUMP_FILE" >&2
    exit 1
fi

if [ -f "${DUMP_FILE}.sha256" ]; then
    echo "[restore] Verificando checksum SHA-256..."
    sha256sum -c "${DUMP_FILE}.sha256"
fi

echo "ADVERTENCIA: Esto sobrescribira las tablas en ${PG_DB} dentro de ${CONTAINER_NAME}."
printf "Escribe SI para continuar: "
read -r CONFIRM
if [ "$CONFIRM" != "SI" ]; then
    echo "Operacion cancelada."
    exit 1
fi

cat "$DUMP_FILE" | docker exec -i "$CONTAINER_NAME" pg_restore -U "$PG_USER" -d "$PG_DB" --clean --if-exists --no-owner
echo "[restore] Restauracion completada."
