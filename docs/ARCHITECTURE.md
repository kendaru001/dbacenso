# Arquitectura Técnica de `dbacenso`

## 1. Visión General y Principios de Diseño

1. **Clean-Room Design:** Código fuente, esquemas de base de datos, estilos cartográficos y UI desarrollados íntegramente desde cero.
2. **Offline-First Estricto:** La app móvil funciona sin conectividad desde el registro de paquetes hasta la captura de rutas y avistamientos en Room; toda la lógica de validación espacial (JTS) y formularios dinámicos (AST) reside localmente en el teléfono.
3. **Idempotencia End-to-End:** Los identificadores `session_id` y `obs_id` son `UUIDv4` generados en el dispositivo. En PostgreSQL, la sincronización utiliza `INSERT ... ON CONFLICT DO NOTHING` (`session_id`, `obs_id` y `(session_id, seq_num)` en `track_points`), devolviendo conteos reales de `accepted`, `duplicate` y `rejected`.
4. **Delimitación Geográfica Altamira (INEGI 28003):** Tanto el backend (`SERVICE_AREA_*`) como el cliente Android (`AltamiraBounds`) y el Dashboard Web (`ALTAMIRA_MAX_BOUNDS`) restringen las operaciones al polígono envolvente `lat 22.30..22.95`, `lon -98.45..-97.80`.

```mermaid
flowchart LR
    subgraph Mobile["Cliente Android (Offline-First)"]
        UI["Compose M3\nMapa + Captura 1-Toque"]
        SVC["LocationTrackingService\nForeground GPS + START_STICKY"]
        JTS["RouteValidator (JTS)\nBuffer + Precision Dinámica"]
        AST["SurveyStateMachine\nAST + Cascada"]
        ROOM[("Room SQLite")]
        WM["WorkManager\nGZIP + Backoff"]
        PMT["altamira_28003.pmtiles\nMapLibre Native"]
    end

    subgraph Server["Backend FastAPI + PostGIS"]
        API["API v1\nAuth / Packages / Sync / Maps"]
        ADMIN["API Admin RBAC\nJWT HS256 / X-Admin-Key"]
        SYNC["Sync Service\n503 Transitorio vs Rejected"]
        EXP["Export Service\nGeoJSON / Excel .xlsx / QR PNG"]
        PG[("PostgreSQL 16 + PostGIS\nSRID 4326 + GIST + GIN")]
    end

    subgraph Web["Panel Web GIS (React + MapLibre GL JS)"]
        DASH["Mapa Heatmap / Colonias / QR"]
    end

    UI --> AST --> ROOM
    SVC --> JTS --> ROOM
    PMT --> UI
    ROOM --> WM -->|POST /surveys/sync GZIP| API --> SYNC --> PG
    API -->|GET /maps & /packages| ROOM
    DASH -->|Bearer JWT| ADMIN --> PG
    ADMIN --> EXP
```

---

## 2. Modelo de Datos y Seguridad

### 2.1. Persistencia Móvil (`Room v1`)
- **`SurveyTemplateEntity`:** Plantilla JSON versionada con `schemaSha256`.
- **`MapBundleEntity`:** Metadatos del paquete cartográfico offline (`.pmtiles` / `.mbtiles`), ruta local verificada por SHA-256.
- **`SurveyPackageEntity`:** Sector asignado (GeoJSON + parámetros GPS `gpsMinIntervalSec`, `gpsMinDistanceMeters`, `routeBufferMeters`, `requireManualPin`).
- **`SurveySessionEntity`:** Estados `IN_PROGRESS → PENDING_SYNC → SYNCED | REJECTED`.
- **`ObservationEntity` & `TrackPointEntity`:** Puntos de ruta (`isNewSegment` para evitar saltos tras pausas) y avistamientos con coordenada dual (`lat/lon` del animal + `observerLat/observerLon` del brigadista).
- **Credenciales Móviles:** El Bearer token de 40 caracteres se almacena cifrado mediante **Android Keystore (`AES/GCM/NoPadding`, 256 bits)** en `DeviceCredentialsStore`.

### 2.2. Base de Datos Espacial (`PostgreSQL 16 + PostGIS`)
- Geometrías almacenadas en `SRID 4326` con validación `ST_IsValid(...)`.
- Índices espaciales **GIST** en `sectors.geom`, `survey_sessions.track_geom`, `track_points.geom`, `observations.geom` (`WHERE is_deleted = FALSE`).
- Índice **GIN** (`jsonb_path_ops`) en `observations.answers` y columna generada almacenada `species_code`.
- Vista materializada/lógica `v_sector_density_metrics` y agregaciones métricas con proyección centrada en `22.5° N` para cálculo de $\text{km}^2$ y $\text{animales/km}^2$.

### 2.3. Seguridad Administrativa (RBAC `/api/v1/admin/*`)
- Roles jerárquicos: `viewer < coordinator < superadmin`.
- Contraseñas verificadas en tiempo constante con **PBKDF2-HMAC-SHA256** (`310,000` iteraciones).
- Tokens de sesión firmados con **JWT HS256** (`Authorization: Bearer <token>`) o clave de servicio `X-Admin-Key`.
- Modo **fail-closed**: fuera de `development`, o sin bypass explícito, cualquier endpoint `/api/v1/admin/*` sin credencial válida responde `401` o `403`.

---

## 3. Motor de Encuestas Dinámicas y Validación Geométrica

### 3.1. Evaluador AST en Kotlin (`RuleAst.kt` / `RuleEvaluator.kt`)
- Soporta expresiones booleanas sobre respuestas previas: `==`, `!=`, `in`, `&&`, `||`, `!` y paréntesis.
- **Modo 1-Toque (`auto_advance = true`):** En preguntas `single_choice`, seleccionar una tarjeta aplica feedback háptico, guarda la respuesta y avanza a la siguiente pregunta visible sin botones extra.
- **Limpieza en Cascada:** Si el brigadista retrocede mediante los chips superiores y cambia una respuesta previa (por ejemplo de `Gato` a `Perro`), `SurveyStateMachine` recalcula `visible_if` y depura todas las respuestas posteriores inválidas en punto fijo.

### 3.2. Validación Geométrica en Tiempo Real (`RouteValidator.kt`)
- Al iniciar un recorrido, la geometría GeoJSON del sector se proyecta a un plano métrico equirectangular centrado en el sector y se aplica un `buffer(routeBufferMeters)`.
- En cada fix GPS recibido por `LocationTrackingService`, JTS evalúa `bufferedMetricGeometry.isWithinDistance(point, location.accuracy)`, pintando la polilínea del recorrido en **verde** (`on_route == true`) o **rojo** (`on_route == false`).
- **Recuperación tras Process-Death:** Al declararse `START_STICKY`, si el sistema operativo cierra el proceso en segundo plano y lo reinicia con `intent == null`, `LocationTrackingService` promueve inmediatamente su notificación foreground y reanuda automáticamente la sesión `IN_PROGRESS` desde Room.

---

## 4. Resiliencia de Sincronización

- **Cliente Android (`WorkManager` + `GzipRequestInterceptor`):** Empaqueta hasta 50 sesiones por lote en JSON comprimido GZIP y drena la cola pendiente en bucle hasta 20 lotes por corrida con `NetworkType.CONNECTED` y `BackoffPolicy.EXPONENTIAL`.
- **Servidor (`GZipRequestMiddleware` + `sync_service.py`):**
  - Limita descompresión máxima a `25 MB` (`413`) para proteger contra *zip-bombs*.
  - Errores de negocio/datos inválidos por sesión (por ejemplo `PACKAGE_NOT_ASSIGNED`, `SECTOR_PACKAGE_MISMATCH`, `IntegrityError`) retornan `status: "rejected"` dentro del resumen.
  - Fallos transitorios de base de datos (`OperationalError`, timeouts de conexión) hacen `rollback()` y responden **HTTP `503`**, permitiendo que `WorkManager` reintente el mismo lote sin perder la sesión en campo.
