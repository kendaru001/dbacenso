-- =============================================================================
-- dbacenso · Esquema PostgreSQL 16 + PostGIS (SRID 4326)
-- Plataforma de Censo y Monitoreo en Campo de DBA Urbano y Rural
-- Archivo: backend/sql/schema_postgis.sql
-- =============================================================================

CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

-- -----------------------------------------------------------------------------
-- Tipos enumerados
-- -----------------------------------------------------------------------------
CREATE TYPE device_status AS ENUM ('active', 'revoked');
CREATE TYPE package_status AS ENUM ('draft', 'active', 'revoked', 'archived');
CREATE TYPE session_status AS ENUM ('completed', 'verified', 'rejected');
CREATE TYPE travel_mode AS ENUM ('walking', 'bicycle', 'vehicle');
CREATE TYPE zone_type AS ENUM ('urban', 'rural', 'periurban');

-- Función utilitaria para mantener updated_at automáticamente
CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = NOW();
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- -----------------------------------------------------------------------------
-- 1. Campañas y Grupos de Brigadistas
-- -----------------------------------------------------------------------------
CREATE TABLE campaigns (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    code            VARCHAR(40)  NOT NULL UNIQUE,
    name            VARCHAR(160) NOT NULL,
    municipality    VARCHAR(160) NOT NULL,
    description     TEXT,
    starts_at       TIMESTAMPTZ  NOT NULL,
    ends_at         TIMESTAMPTZ,
    is_active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_campaigns_dates CHECK (ends_at IS NULL OR ends_at > starts_at)
);

CREATE TRIGGER trg_campaigns_updated_at
BEFORE UPDATE ON campaigns
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE field_groups (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    campaign_id     UUID         NOT NULL REFERENCES campaigns(id) ON DELETE CASCADE,
    name            VARCHAR(120) NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_field_groups_campaign_name UNIQUE (campaign_id, name)
);

-- -----------------------------------------------------------------------------
-- 2. Autenticación de Brigadistas (Tokens 1-uso + Dispositivos Bearer 40-char)
-- -----------------------------------------------------------------------------
CREATE TABLE invitation_tokens (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    campaign_id      UUID         NOT NULL REFERENCES campaigns(id) ON DELETE CASCADE,
    group_id         UUID         NOT NULL REFERENCES field_groups(id) ON DELETE CASCADE,
    token_code       CHAR(6)      NOT NULL UNIQUE,
    label            VARCHAR(120),
    max_uses         SMALLINT     NOT NULL DEFAULT 1,
    used_count       SMALLINT     NOT NULL DEFAULT 0,
    expires_at       TIMESTAMPTZ  NOT NULL,
    revoked_at       TIMESTAMPTZ,
    created_by       VARCHAR(120) NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_invitation_token_format CHECK (token_code ~ '^[A-Z0-9]{6}$'),
    CONSTRAINT chk_invitation_uses CHECK (max_uses >= 1 AND used_count >= 0 AND used_count <= max_uses)
);

CREATE INDEX idx_invitation_tokens_active
    ON invitation_tokens (token_code)
    WHERE revoked_at IS NULL;

CREATE TABLE devices (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    campaign_id          UUID          NOT NULL REFERENCES campaigns(id) ON DELETE RESTRICT,
    group_id             UUID          NOT NULL REFERENCES field_groups(id) ON DELETE RESTRICT,
    invitation_token_id  UUID          REFERENCES invitation_tokens(id) ON DELETE SET NULL,
    brigadista_name      VARCHAR(120)  NOT NULL,
    -- SHA-256 hex del Bearer token criptográfico de 40 caracteres (nunca en texto plano)
    token_hash           CHAR(64)      NOT NULL UNIQUE,
    token_prefix         CHAR(8)       NOT NULL,
    device_model         VARCHAR(120)  NOT NULL,
    os_name              VARCHAR(32)   NOT NULL DEFAULT 'Android',
    os_version           VARCHAR(32)   NOT NULL,
    app_version          VARCHAR(32)   NOT NULL,
    status               device_status NOT NULL DEFAULT 'active',
    registered_at        TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    last_sync_at         TIMESTAMPTZ,
    revoked_at           TIMESTAMPTZ,
    updated_at           TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_devices_group_status ON devices (group_id, status);
CREATE INDEX idx_devices_campaign ON devices (campaign_id);

CREATE TRIGGER trg_devices_updated_at
BEFORE UPDATE ON devices
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- -----------------------------------------------------------------------------
-- 3. Plantillas de Encuestas Versionadas (JSON + AST condicional)
-- -----------------------------------------------------------------------------
CREATE TABLE survey_templates (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    campaign_id     UUID         NOT NULL REFERENCES campaigns(id) ON DELETE CASCADE,
    slug            VARCHAR(80)  NOT NULL,
    version         INTEGER      NOT NULL,
    title           VARCHAR(160) NOT NULL,
    schema_json     JSONB        NOT NULL,
    schema_sha256   CHAR(64)     NOT NULL,
    is_active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_survey_templates_slug_ver UNIQUE (campaign_id, slug, version),
    CONSTRAINT chk_survey_templates_version CHECK (version >= 1)
);

-- -----------------------------------------------------------------------------
-- 4. Mapas Offline (.pmtiles / .mbtiles) y Sectores Urbano/Rural (SRID 4326)
-- -----------------------------------------------------------------------------
CREATE TABLE map_bundles (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    campaign_id     UUID                    NOT NULL REFERENCES campaigns(id) ON DELETE CASCADE,
    name            VARCHAR(160)            NOT NULL,
    format          VARCHAR(16)             NOT NULL,
    file_url        TEXT                    NOT NULL,
    file_size_bytes BIGINT                  NOT NULL,
    sha256          CHAR(64)                NOT NULL,
    min_zoom        SMALLINT                NOT NULL DEFAULT 10,
    max_zoom        SMALLINT                NOT NULL DEFAULT 18,
    bounds_geom     geometry(Polygon, 4326) NOT NULL,
    version         INTEGER                 NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ             NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_map_bundles_format CHECK (format IN ('pmtiles', 'mbtiles')),
    CONSTRAINT chk_map_bundles_zoom CHECK (min_zoom >= 0 AND max_zoom <= 22 AND min_zoom <= max_zoom),
    CONSTRAINT chk_map_bundles_bounds_valid CHECK (ST_IsValid(bounds_geom))
);

CREATE INDEX idx_map_bundles_bounds_gist ON map_bundles USING GIST (bounds_geom);

CREATE TABLE sectors (
    id                              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    campaign_id                     UUID                     NOT NULL REFERENCES campaigns(id) ON DELETE CASCADE,
    code                            VARCHAR(64)              NOT NULL,
    name                            VARCHAR(160)             NOT NULL,
    zone_type                       zone_type                NOT NULL DEFAULT 'urban',
    locality                        VARCHAR(160),
    -- Soporta Polygon, MultiPolygon, LineString o MultiLineString en WGS84 (SRID 4326)
    geom                            geometry(Geometry, 4326) NOT NULL,
    route_buffer_m                  REAL                     NOT NULL DEFAULT 25.0,
    gps_min_interval_s              SMALLINT                 NOT NULL DEFAULT 3,
    gps_min_distance_m              REAL                     NOT NULL DEFAULT 4.0,
    require_manual_pin              BOOLEAN                  NOT NULL DEFAULT FALSE,
    max_sighting_distance_m         REAL                     NOT NULL DEFAULT 100.0,
    created_at                      TIMESTAMPTZ              NOT NULL DEFAULT NOW(),
    updated_at                      TIMESTAMPTZ              NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_sectors_campaign_code UNIQUE (campaign_id, code),
    CONSTRAINT chk_sectors_geom_valid CHECK (ST_IsValid(geom)),
    CONSTRAINT chk_sectors_geom_type CHECK (
        ST_GeometryType(geom) IN ('ST_Polygon', 'ST_MultiPolygon', 'ST_LineString', 'ST_MultiLineString')
    ),
    CONSTRAINT chk_sectors_gps_params CHECK (
        route_buffer_m >= 0 AND gps_min_interval_s >= 1 AND gps_min_distance_m >= 0 AND max_sighting_distance_m > 0
    )
);

CREATE INDEX idx_sectors_geom_gist ON sectors USING GIST (geom);
CREATE INDEX idx_sectors_campaign_zone ON sectors (campaign_id, zone_type);

CREATE TRIGGER trg_sectors_updated_at
BEFORE UPDATE ON sectors
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- -----------------------------------------------------------------------------
-- 5. Paquetes de Censo Asignados a Grupos
-- -----------------------------------------------------------------------------
CREATE TABLE survey_packages (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    campaign_id         UUID           NOT NULL REFERENCES campaigns(id) ON DELETE CASCADE,
    group_id            UUID           NOT NULL REFERENCES field_groups(id) ON DELETE CASCADE,
    sector_id           UUID           NOT NULL REFERENCES sectors(id) ON DELETE RESTRICT,
    template_id         UUID           NOT NULL REFERENCES survey_templates(id) ON DELETE RESTRICT,
    map_bundle_id       UUID           REFERENCES map_bundles(id) ON DELETE SET NULL,
    name                VARCHAR(160)   NOT NULL,
    can_repeat          BOOLEAN        NOT NULL DEFAULT TRUE,
    status              package_status NOT NULL DEFAULT 'active',
    available_from      TIMESTAMPTZ    NOT NULL,
    available_until     TIMESTAMPTZ,
    package_version     INTEGER        NOT NULL DEFAULT 1,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_packages_window CHECK (available_until IS NULL OR available_until > available_from)
);

CREATE INDEX idx_survey_packages_group_status ON survey_packages (group_id, status, updated_at DESC);

CREATE TRIGGER trg_survey_packages_updated_at
BEFORE UPDATE ON survey_packages
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- -----------------------------------------------------------------------------
-- 6. Datos Capturados en Campo: Sesiones, Tracks y Avistamientos (Idempotentes)
-- -----------------------------------------------------------------------------
CREATE TABLE survey_sessions (
    -- UUIDv4 generado en el cliente Android (clave de idempotencia)
    session_id          UUID PRIMARY KEY,
    package_id          UUID                         NOT NULL REFERENCES survey_packages(id) ON DELETE RESTRICT,
    device_id           UUID                         NOT NULL REFERENCES devices(id) ON DELETE RESTRICT,
    template_id         UUID                         NOT NULL REFERENCES survey_templates(id) ON DELETE RESTRICT,
    sector_id           UUID                         NOT NULL REFERENCES sectors(id) ON DELETE RESTRICT,
    travel_mode         travel_mode                  NOT NULL DEFAULT 'walking',
    weather_code        VARCHAR(32),
    started_at          TIMESTAMPTZ                  NOT NULL,
    ended_at            TIMESTAMPTZ                  NOT NULL,
    notes               TEXT,
    -- LineString reconstruido en backend a partir de los track_points ordenados (NULL si < 2 puntos)
    track_geom          geometry(LineString, 4326),
    track_distance_m    DOUBLE PRECISION             NOT NULL DEFAULT 0.0,
    on_route_ratio      REAL                         NOT NULL DEFAULT 0.0,
    observation_count   INTEGER                      NOT NULL DEFAULT 0,
    status              session_status               NOT NULL DEFAULT 'completed',
    client_app_version  VARCHAR(32)                  NOT NULL,
    synced_at           TIMESTAMPTZ                  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_sessions_times CHECK (ended_at >= started_at),
    CONSTRAINT chk_sessions_on_route_ratio CHECK (on_route_ratio >= 0.0 AND on_route_ratio <= 1.0),
    CONSTRAINT chk_sessions_track_valid CHECK (track_geom IS NULL OR ST_IsValid(track_geom))
);

CREATE INDEX idx_survey_sessions_track_gist ON survey_sessions USING GIST (track_geom);
CREATE INDEX idx_survey_sessions_package_started ON survey_sessions (package_id, started_at DESC);
CREATE INDEX idx_survey_sessions_device_synced ON survey_sessions (device_id, synced_at DESC);
CREATE INDEX idx_survey_sessions_sector ON survey_sessions (sector_id);

CREATE TABLE track_points (
    id                  BIGSERIAL PRIMARY KEY,
    session_id          UUID                  NOT NULL REFERENCES survey_sessions(session_id) ON DELETE CASCADE,
    seq_num             INTEGER               NOT NULL,
    geom                geometry(Point, 4326) NOT NULL,
    altitude_m          DOUBLE PRECISION,
    accuracy_m          REAL                  NOT NULL,
    speed_mps           REAL,
    on_route            BOOLEAN               NOT NULL,
    is_new_segment      BOOLEAN               NOT NULL DEFAULT FALSE,
    recorded_at         TIMESTAMPTZ           NOT NULL,
    -- Evita duplicación de puntos ante reintentos de red
    CONSTRAINT uq_track_points_session_seq UNIQUE (session_id, seq_num),
    CONSTRAINT chk_track_points_accuracy CHECK (accuracy_m >= 0.0)
);

CREATE INDEX idx_track_points_geom_gist ON track_points USING GIST (geom);
CREATE INDEX idx_track_points_session_time ON track_points (session_id, recorded_at);

CREATE TABLE observations (
    -- UUIDv4 generado en el cliente Android (clave de idempotencia)
    obs_id              UUID PRIMARY KEY,
    session_id          UUID                  NOT NULL REFERENCES survey_sessions(session_id) ON DELETE CASCADE,
    -- Ubicación del animal avistado (o del observador si require_manual_pin = false)
    geom                geometry(Point, 4326) NOT NULL,
    -- Ubicación GPS real del brigadista al momento de la captura
    observer_geom       geometry(Point, 4326),
    accuracy_m          REAL,
    -- Respuestas tipadas del motor JSON (e.g. {"species": "dog", "sex_repro": "female_lactating"})
    answers             JSONB                 NOT NULL,
    -- Campo generado para indexar rápido especie en heatmaps
    species_code        VARCHAR(32) GENERATED ALWAYS AS (answers ->> 'species') STORED,
    animal_count        SMALLINT              NOT NULL DEFAULT 1,
    notes               TEXT,
    is_deleted          BOOLEAN               NOT NULL DEFAULT FALSE,
    recorded_at         TIMESTAMPTZ           NOT NULL,
    synced_at           TIMESTAMPTZ           NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_observations_count CHECK (animal_count >= 1 AND animal_count <= 500)
);

CREATE INDEX idx_observations_geom_gist ON observations USING GIST (geom) WHERE is_deleted = FALSE;
CREATE INDEX idx_observations_answers_gin ON observations USING GIN (answers jsonb_path_ops) WHERE is_deleted = FALSE;
CREATE INDEX idx_observations_species_time ON observations (species_code, recorded_at DESC) WHERE is_deleted = FALSE;
CREATE INDEX idx_observations_session ON observations (session_id);

-- -----------------------------------------------------------------------------
-- 7. Vista analítica espacial (Densidad urbano/rural por km recorrido y sector)
-- -----------------------------------------------------------------------------
CREATE OR REPLACE VIEW v_sector_density_metrics AS
WITH session_metrics AS (
    SELECT
        ss.sector_id,
        COUNT(ss.session_id) AS total_sessions,
        COALESCE(
            SUM(
                CASE
                    WHEN ss.track_geom IS NOT NULL
                        THEN ST_Length(ST_SimplifyPreserveTopology(ss.track_geom, 0.00003)::geography) / 1000.0
                    ELSE ss.track_distance_m / 1000.0
                END
            ),
            0.0
        ) AS total_km_surveyed
    FROM survey_sessions ss
    WHERE ss.status <> 'rejected'
    GROUP BY ss.sector_id
),
obs_metrics AS (
    SELECT
        ss.sector_id,
        COALESCE(SUM(o.animal_count) FILTER (WHERE o.species_code = 'dog' AND NOT o.is_deleted), 0) AS total_dogs,
        COALESCE(SUM(o.animal_count) FILTER (WHERE o.species_code = 'cat' AND NOT o.is_deleted), 0) AS total_cats,
        COALESCE(SUM(o.animal_count) FILTER (WHERE NOT o.is_deleted), 0) AS total_animals
    FROM survey_sessions ss
    JOIN observations o ON o.session_id = ss.session_id
    WHERE ss.status <> 'rejected'
    GROUP BY ss.sector_id
)
SELECT
    s.id                                AS sector_id,
    s.campaign_id,
    s.code                              AS sector_code,
    s.name                              AS sector_name,
    s.zone_type,
    s.locality,
    COALESCE(sm.total_sessions, 0)      AS total_sessions,
    COALESCE(sm.total_km_surveyed, 0.0) AS total_km_surveyed,
    COALESCE(om.total_dogs, 0)          AS total_dogs,
    COALESCE(om.total_cats, 0)          AS total_cats,
    CASE
        WHEN COALESCE(sm.total_km_surveyed, 0.0) > 0.0 THEN
            ROUND(
                (COALESCE(om.total_animals, 0)::NUMERIC / sm.total_km_surveyed::NUMERIC),
                2
            )
        ELSE 0.0
    END                                 AS animals_per_km
FROM sectors s
LEFT JOIN session_metrics sm ON sm.sector_id = s.id
LEFT JOIN obs_metrics om     ON om.sector_id = s.id;
