# dbacenso — Plataforma Offline-First de Censo y Monitoreo DBA (Altamira, Tamaulipas)

Plataforma geoespacial (**Clean-Room Design**) para el censo y monitoreo en campo de fauna urbana y rural (**perros y gatos en vía pública**) en el municipio de **Altamira, Tamaulipas (INEGI 28003)**. Diseñada para operar **100 % sin internet** en recorridos de campo, validar trayectos GPS en tiempo real mediante **JTS Topology Suite** sobre cartografía vectorial offline `.pmtiles`, sincronizar de forma idempotente y comprimir lotes hacia **PostgreSQL 16 + PostGIS**, y analizar densidad territorial desde un **Panel Web GIS**.

---

## Arquitectura del Monorepo

```text
dbacenso/
├── docker-compose.yml                  # Stack completo: PostGIS 16 + FastAPI + Nginx/React
├── .env.example                        # Variables de entorno (DB, RBAC/JWT, CORS, Altamira)
├── docs/
│   ├── ARCHITECTURE.md                 # Diagramas, modelo de datos, AST, JTS y seguridad
│   ├── DEPLOYMENT.md                   # Guía de despliegue en producción, Alembic y Xiaomi/MIUI
│   └── FIELD_QA_CHECKLIST.md           # Simulacro de estrés offline de 30 min / 50+ registros
├── backend/                            # Python 3.12+ · FastAPI · Pydantic v2 · SQLAlchemy 2.0
│   ├── pyproject.toml
│   ├── alembic.ini                     # Configuración de migraciones Alembic
│   ├── migrations/                     # Entorno y migración inicial PostGIS (SRID 4326)
│   ├── sql/schema_postgis.sql          # DDL completo: tablas, GIST, GIN, vista densidad
│   ├── static/maps/                    # Cartografía offline (altamira_28003.pmtiles)
│   ├── app/
│   │   ├── core/                       # Config, excepciones, GZIP, auth móvil + RBAC admin JWT
│   │   ├── models/                     # SQLAlchemy 2.0 + GeoAlchemy2
│   │   ├── schemas/                    # Contratos JSON estrictos
│   │   ├── services/                   # Lógica de negocio, PostGIS/Shapely y exportadores Excel/GeoJSON
│   │   ├── api/v1/                     # Endpoints auth, packages, sync, maps y admin
│   │   ├── main.py                     # App FastAPI de producción
│   │   └── dev_server.py               # Servidor dev en memoria con datos seed de Altamira
│   └── tests/                          # Suite pytest (contratos, seguridad, sync, exports, Alembic)
├── android-app/                        # Kotlin 2.0 · Compose M3 · Room · JTS · MapLibre Native 11
│   ├── gradle/libs.versions.toml
│   └── app/src/main/kotlin/org/dbacenso/field/
│       ├── domain/                     # Motor AST de reglas, máquina 1-toque, GeoDistance, JTS RouteValidator
│       ├── data/                       # Room SQLite, Keystore AES-256-GCM, GZIP OkHttp, WorkManager, PMTiles/MBTiles
│       ├── service/                    # LocationTrackingService (Foreground + recuperación START_STICKY)
│       └── ui/                         # Registro (+ escáner QR), Paquetes, Mapa Offline y Captura Rápida
└── web-dashboard/                      # React 18 · TypeScript · Vite · MapLibre GL JS · PMTiles
    ├── Dockerfile & nginx.conf
    └── src/features/                   # Login JWT, Mapa/Heatmap, Gestión Colonias, Brigadistas/QR
```

---

## Puesta en Marcha Rápida (Desarrollo Local sin Docker)

### 1. Levantar Backend API (modo seed Altamira en memoria)
```powershell
cd backend
$env:PYTHONPATH = "."
python -m uvicorn app.dev_server:dev_app --host 127.0.0.1 --port 8000
```
- **API Docs / Swagger:** `http://127.0.0.1:8000/docs`
- **Token piloto para app Android:** `A7K9M2` (`censo://reg?token=A7K9M2`)
- **Mapa offline incluido:** `GET /api/v1/maps/altamira_28003.pmtiles`

### 2. Levantar Panel Web GIS
```powershell
cd web-dashboard
npm install   # (en Windows PowerShell usar npm.cmd install)
npm run dev   # (o npm.cmd run dev -- --port 5173)
```
- **Panel Web GIS:** `http://127.0.0.1:5173/`
- **Credenciales dev por defecto:** usuario `admin`, contraseña definida en `ADMIN_PASSWORD` (`altamira_admin_2026` en entorno de desarrollo).

### 3. Despliegue Completo con Docker (PostgreSQL 16 + PostGIS + API + Web)
```bash
cp .env.example .env
# Configurar ADMIN_PASSWORD_HASH, ADMIN_JWT_SECRET y POSTGRES_PASSWORD antes de exponer en red
docker compose up -d --build
```

---

## Generación de Cartografía `.pmtiles` Offline de Altamira

El área operativa está delimitada exclusivamente a **Altamira, Tamaulipas**:
- Bounding box: `[-98.45, 22.30, -97.80, 22.95]` (centro `22.3958, -97.9369`)
- Archivo esperado en backend: `backend/static/maps/altamira_28003.pmtiles`

```bash
pmtiles extract https://build.protomaps.com/<FECHA>.pmtiles backend/static/maps/altamira_28003.pmtiles \
  --bbox=-98.45,22.30,-97.80,22.95 --minzoom=9 --maxzoom=15
```

---

## Verificación y Pruebas Automatizadas

- **Backend (18 pruebas `pytest`):**
  ```powershell
  cd backend
  pytest tests -v
  ```
- **Migraciones Alembic (SQL offline):**
  ```powershell
  cd backend
  python -m alembic upgrade head --sql
  ```
- **Android (pruebas unitarias JUnit + APK debug, requiere JDK 17/21):**
  ```powershell
  cd android-app
  .\gradlew.bat testDebugUnitTest assembleDebug --no-daemon
  ```
- **Web Dashboard (TypeScript + Vite build):**
  ```powershell
  cd web-dashboard
  npm.cmd run build
  ```

---

## Documentación Detallada

- [Arquitectura del Sistema y Contratos](docs/ARCHITECTURE.md)
- [Guía de Despliegue y Operación](docs/DEPLOYMENT.md)
- [Checklist QA de Campo Offline (Fase 4.2)](docs/FIELD_QA_CHECKLIST.md)
