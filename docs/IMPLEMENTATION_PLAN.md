# Plan de Implementación a Producción y Operación en Campo — DBA Censo Altamira (`dbacenso`)

## 0. Estado Base Verificado
- **Backend FastAPI + PostGIS:** Auth JWT HS256/RBAC *fail-closed*, *rate limiting* (API + Nginx), protección GZIP anti *zip-bomb*, topes GeoJSON anti-DoS, sanitización anti-inyección de fórmulas Excel, migraciones Alembic (`20261209_0001_initial_postgis_schema.py`) y mapa base vectorial offline `altamira_28003.pmtiles`.
- **Cartografía Oficial Altamira (`28003`):** 194 sectores oficiales del INEGI (177 AGEBs urbanas + 17 rurales con ejidos) y catálogo de 256 colonias (`backend/static/maps/altamira_ageb_colonias.json`).
- **App Android Nativa Offline-First:** Keystore AES-256-GCM, Room idempotente, captura rápida 1-toque, GPS en segundo plano con `GpsFixFilter`, auto-detección offline de colonia y adaptación automática de recorrido (`SectorAutoDetector`).
- **Panel Web GIS Centro de Mando:** React + MapLibre GL JS con mapa full-screen, heatmap, rutas verde/rojo, etiquetas de colonias, QR imprimibles, exportación QGIS (`.geojson`) y Excel (`.xlsx`), y cabeceras CSP/HSTS/XFO.

---

## Fase 1: Infraestructura Productiva, TLS y PostGIS (Completada)
1. Generación de credenciales productivas aleatorias (`ADMIN_JWT_SECRET`, `POSTGRES_PASSWORD`, `ADMIN_PASSWORD_HASH` PBKDF2, `ADMIN_API_KEY`) con `python backend/scripts/generate_prod_env.py --domain <tu-dominio>`.
2. Despliegue reproducible con Docker Compose (`docker-compose.yml` + `docker-compose.prod.yml`): PostGIS 16-3.4, API FastAPI (usuario no-root, healthcheck `/health/ready`, migración automática `alembic upgrade head` + `bootstrap_production_db.py`), Web GIS (Nginx con `limit_req` y cabeceras CSP/HSTS) y Caddy con HTTPS automático Let's Encrypt.
3. Respaldo y restauración automatizados con `infra/scripts/backup_postgis.sh` y `infra/scripts/restore_postgis.sh` (retención de 14 días + SHA-256).

---

## Fase 2: Carga Territorial Oficial de Altamira y Plantilla Activa (Completada)
1. **Snapshot territorial congelado (`100 %` offline):** `python backend/scripts/export_altamira_catalog.py` genera `backend/static/maps/altamira_28003_sectors.geojson` con los **194 sectores oficiales INEGI 28003** (**177** AGEBs urbanas con nombres exactos de `altamira_ageb_colonias.json` + **17** AGEBs rurales con ejidos, 0 errores geométricos). `import_inegi_altamira_sectors` y `bootstrap_production_db.py --import-inegi` cargan desde ese snapshot por defecto (`prefer_local_snapshot=True`, con `--refresh-live-inegi` opcional).
2. **Control operativo y exportación QGIS para Coordinación:**
   - `GET /api/v1/admin/sectors/catalog-geojson` descarga los polígonos oficiales de colonias/ejidos listos para QGIS.
   - `PATCH /api/v1/admin/sectors/bulk-config` permite ajustar masivamente `route_buffer_m`, `gps_min_interval_s`, `gps_min_distance_m` y `require_manual_pin` por zona (`urban`, `periurban`, `rural`) incrementando `package_version`.
   - `GET /api/v1/admin/template` expone el esquema congelado (`dba_urbano_rural` v1 + SHA-256) directamente en **Colonias y Exportación**.

---

## Fase 3: Firma de APK Release y Distribución (Completada)
1. **Endurecimiento de red y validaciones:** `android-app/app/src/main/res/xml/network_security_config.xml` bloquea `cleartextTrafficPermitted="false"` en `release`; las excepciones locales HTTP (`127.0.0.1`, `localhost`, `10.0.2.2`) quedan aisladas en `android-app/app/src/debug/res/xml/network_security_config.xml` y `ServerUrlValidator` exige `https://` en compilaciones `release`.
2. **Firma, R8 e ícono institucional:** `android-app/scripts/generate_release_keystore.ps1` genera el keystore RSA-4096 PKCS12 y `android-app/scripts/build_release_apk.ps1` compila `./gradlew assembleRelease` con R8 (`isMinifyEnabled = true`, `isShrinkResources = true`), verifica con `apksigner` y publica el `.apk` + `.sha256` en `android-app/release-dist/`. Ver guía en `docs/RELEASE_DISTRIBUTION.md`.
3. **Distribución por lotes QR:** **Brigadistas y QR** (`web-dashboard/src/features/brigadistas/BrigadistasView.tsx`) soporta emisión de 1 a 30 QRs por lote y vista de **Hoja Imprimible de Credenciales QR**.

---

## Fase 4: Piloto de Campo Offline y QA (Días 5–6)
1. Recorrido piloto en modo avión (30–50 registros 1-toque, pin a distancia y cruce entre dos colonias contiguas para validar auto-adaptación).
2. Verificación de persistencia tras cierre/reapertura de app y pantalla apagada por 15+ min (ver `docs/FIELD_QA_CHECKLIST.md`).
3. Validación de sincronización GZIP en PostGIS y descarga de `.geojson` en QGIS y `.xlsx` en Excel.

---

## Fase 5: Operación Continua Municipal (Semana 2+)
1. Capacitación de brigadistas (45 min).
2. Ciclo diario: actualización de paquetes con Wi-Fi → captura offline en campo → sincronización al cierre → monitoreo semanal de densidad ($\text{anim/km}^2$), cobertura de collar/TNR y focos críticos en Altamira.
