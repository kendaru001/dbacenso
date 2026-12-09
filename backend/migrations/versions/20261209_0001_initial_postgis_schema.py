"""Initial PostgreSQL + PostGIS schema for dbacenso.

Revision ID: 20261209_0001
Revises:
Create Date: 2026-12-09 09:40:00
"""
from __future__ import annotations

from pathlib import Path

from alembic import op

revision = "20261209_0001"
down_revision = None
branch_labels = None
depends_on = None


def _split_sql_statements(raw_sql: str) -> list[str]:
    cleaned_lines = [
        line for line in raw_sql.splitlines() if not line.lstrip().startswith("--")
    ]
    joined = "\n".join(cleaned_lines)
    return [stmt.strip() for stmt in joined.split(";") if stmt.strip()]


def upgrade() -> None:
    schema_path = Path(__file__).resolve().parents[2] / "sql" / "schema_postgis.sql"
    raw_sql = schema_path.read_text(encoding="utf-8")
    for stmt in _split_sql_statements(raw_sql):
        op.execute(stmt)


def downgrade() -> None:
    op.execute("DROP VIEW IF EXISTS v_sector_density_metrics")
    for table_name in (
        "observations",
        "track_points",
        "survey_sessions",
        "survey_packages",
        "sectors",
        "map_bundles",
        "survey_templates",
        "devices",
        "invitation_tokens",
        "field_groups",
        "campaigns",
    ):
        op.execute(f"DROP TABLE IF EXISTS {table_name} CASCADE")
    for enum_name in (
        "zone_type",
        "travel_mode",
        "session_status",
        "package_status",
        "device_status",
    ):
        op.execute(f"DROP TYPE IF EXISTS {enum_name}")
