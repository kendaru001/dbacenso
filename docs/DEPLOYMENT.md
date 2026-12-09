# Guía de Despliegue y Operación (`dbacenso`)

## 1. Requisitos de Producción
- Servidor Linux con Docker Engine y Docker Compose v2.
- Registro DNS (`A` / `AAAA`) apuntando al servidor público para el dominio HTTPS (ej. `censo.altamira.gob.mx`) con puertos `80` y `443` abiertos en el firewall (mantener `5432` y `8000` cerrados al exterior).
- Cartografía offline generada en `backend/static/maps/altamira_28003.pmtiles` y referencia de colonias en `backend/static/maps/altamira_ageb_colonias.json`.

---

## 2. Preparación Automática de Secretos Productivos (Fase 1)

Genera el archivo `.env.production` endurecido (con `APP_ENV=production`, `ADMIN_ALLOW_DEV_BYPASS=false`, `ADMIN_JWT_SECRET` aleatorio, `POSTGRES_PASSWORD` aleatorio y `ADMIN_PASSWORD_HASH` PBKDF2-HMAC-SHA256):

```bash
python backend/scripts/generate_prod_env.py \
  --domain censo.altamira.gob.mx \
  --admin-username admin \
  --output .env
```

> Guarda en tu gestor de contraseñas la clave mostrada en pantalla al finalizar el comando y **nunca** subas `.env` ni `.env.production` a Git.

---

## 3. Despliegue Endurecido con HTTPS Automático (Docker Compose + Caddy)

```bash
docker compose --env-file .env -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

Qué hace automáticamente este stack:
1. **`postgres` (`postgis/postgis:16-3.4`):** habilita `postgis` y `pgcrypto` con `00_enable_postgis.sql` (sin exponer puerto público).
2. **`api` (`backend/Dockerfile`):** corre como usuario no-root (`dbacenso`), ejecuta `alembic upgrade head`, siembra campaña/brigada/plantilla/mapa base con `bootstrap_production_db.py`, arranca Uvicorn multi-worker tras proxy confiable y expone healthcheck `/health/ready`.
3. **`web` (Nginx endurecido):** sirve React + MapLibre con cabeceras `CSP`, `HSTS`, `X-Frame-Options: DENY`, `nosniff` y `limit_req` de protección en `/api/v1/auth/register` y `/api/v1/admin/auth/login`.
4. **`caddy` (`caddy:2-alpine`):** gestiona certificados TLS Let's Encrypt automáticos para `$DOMAIN` y enruta `/api/*`, `/health*` hacia `api:8000` y `/` hacia `web:80`.

### Inicializar Token de Brigada + 194 Sectores Oficiales de Altamira (INEGI 28003)

```bash
docker compose --env-file .env exec api python scripts/bootstrap_production_db.py \
  --create-initial-token \
  --import-inegi
```

---

## 4. Respaldos y Restauración PostGIS

Configura respaldo diario vía `cron` (retención de 14 días + verificación SHA-256):

```bash
chmod +x infra/scripts/backup_postgis.sh infra/scripts/restore_postgis.sh
# Ejemplo crontab diario a las 02:30 UTC:
# 30 2 * * * cd /opt/dbacenso && BACKUP_DIR=/var/backups/dbacenso ./infra/scripts/backup_postgis.sh >> /var/log/dbacenso_backup.log 2>&1
```

Para restaurar un respaldo específico:

```bash
./infra/scripts/restore_postgis.sh /var/backups/dbacenso/dbacenso_YYYYMMDDTHHMMSSZ.dump
```

---

## 5. Despliegue Local de Desarrollo (Sin HTTPS externo)

```bash
cp .env.example .env
docker compose up -d --build
```

El Panel Web GIS quedará en `http://localhost:8080` y la API en `http://localhost:8000` (`/health/ready`).

---

## 5.1. Despliegue Separado en Nube (Frontend en Vercel + Backend PostGIS en Railway/Render/VPS)

Si deseas alojar el Panel Web GIS en **Vercel** conectado a GitHub:

1. **Backend + PostgreSQL/PostGIS (Railway / Render / VPS Docker):**
   - Crea un servicio de base de datos PostgreSQL con extensión **PostGIS** (`postgis/postgis:16-3.4`).
   - Despliega la carpeta `backend/` usando `backend/Dockerfile` (`static/` ya va embebido y escucha automáticamente en `${PORT:-8000}`).
   - Configura `APP_ENV=production`, `ADMIN_ALLOW_DEV_BYPASS=false`, `AUTO_BOOTSTRAP_INEGI=true` y en `CORS_ORIGINS` incluye la URL de Vercel (ej. `["https://dbacenso.vercel.app"]`).
2. **Frontend Web GIS en Vercel (`web-dashboard/`):**
   - En Vercel selecciona `kendaru001/dbacenso` con **Root Directory = `web-dashboard`** (ya incluye `web-dashboard/vercel.json`).
   - Configura la variable de entorno **`VITE_API_BASE_URL`** con la URL HTTPS del backend (sin `/` final).
   - Pulsa **Deploy**.

---

## 6. Configuración Android (`debug` vs `release`) y Recomendaciones Xiaomi / MIUI

- **`debug` (`android-app/app/build.gradle.kts`):** apunta por defecto a `http://127.0.0.1:8000` para pruebas vía `adb reverse tcp:8000 tcp:8000`.
- **`release`:** apunta por defecto a `https://api.dbacenso.altamira.gob.mx` (o el dominio municipal configurado) y bloquea HTTP sin TLS hacia dominios externos mediante `network_security_config.xml`.
- En equipos Xiaomi (ej. Redmi 14C): activar **Ubicación → Permitir todo el tiempo**, **Ahorro de batería → Sin restricciones**, y pulsar **Actualizar** con Wi-Fi antes de salir a campo para descargar `altamira_28003.pmtiles`.
