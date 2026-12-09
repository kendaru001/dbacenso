#!/bin/sh
set -eu

echo "[dbacenso] Ejecutando migraciones Alembic..."
python -m alembic upgrade head

if [ "${AUTO_BOOTSTRAP:-true}" = "true" ]; then
    echo "[dbacenso] Verificando datos semilla iniciales (campaña/plantilla/mapa)..."
    python scripts/bootstrap_production_db.py
fi

echo "[dbacenso] Iniciando API FastAPI..."
exec uvicorn app.main:app \
    --host 0.0.0.0 \
    --port 8000 \
    --workers "${API_WORKERS:-2}" \
    --proxy-headers \
    --forwarded-allow-ips="${FORWARDED_ALLOW_IPS:-127.0.0.1,172.16.0.0/12,10.0.0.0/8}"
