"""Apply ST_SimplifyPreserveTopology smoothing to v_sector_density_metrics view.

Revision ID: 20261210_0002
Revises: 20261209_0001
Create Date: 2026-12-10 12:30:00
"""
from __future__ import annotations

from alembic import op

revision = "20261210_0002"
down_revision = "20261209_0001"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        """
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
        LEFT JOIN obs_metrics om     ON om.sector_id = s.id
        """
    )


def downgrade() -> None:
    op.execute(
        """
        CREATE OR REPLACE VIEW v_sector_density_metrics AS
        SELECT
            s.id                                                                                          AS sector_id,
            s.campaign_id,
            s.code                                                                                        AS sector_code,
            s.name                                                                                        AS sector_name,
            s.zone_type,
            s.locality,
            COUNT(DISTINCT ss.session_id)                                                                 AS total_sessions,
            COALESCE(SUM(ss.track_distance_m), 0) / 1000.0                                                AS total_km_surveyed,
            COALESCE(SUM(o.animal_count) FILTER (WHERE o.species_code = 'dog' AND NOT o.is_deleted), 0)   AS total_dogs,
            COALESCE(SUM(o.animal_count) FILTER (WHERE o.species_code = 'cat' AND NOT o.is_deleted), 0)   AS total_cats,
            CASE
                WHEN COALESCE(SUM(ss.track_distance_m), 0) > 0 THEN
                    ROUND(
                        (COALESCE(SUM(o.animal_count) FILTER (WHERE NOT o.is_deleted), 0)::NUMERIC
                         / (SUM(ss.track_distance_m) / 1000.0)::NUMERIC),
                        2
                    )
                ELSE 0.0
            END                                                                                           AS animals_per_km
        FROM sectors s
        LEFT JOIN survey_sessions ss ON ss.sector_id = s.id AND ss.status <> 'rejected'
        LEFT JOIN observations o     ON o.session_id = ss.session_id
        GROUP BY s.id, s.campaign_id, s.code, s.name, s.zone_type, s.locality
        """
    )
