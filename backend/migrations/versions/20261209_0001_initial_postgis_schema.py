"""Initial PostgreSQL + PostGIS schema for dbacenso.

Revision ID: 20261209_0001
Revises:
Create Date: 2026-12-09 09:40:00
"""
from __future__ import annotations

import re
from pathlib import Path

from alembic import op

revision = "20261209_0001"
down_revision = None
branch_labels = None
depends_on = None

_DOLLAR_TAG_RE = re.compile(r"\$[A-Za-z0-9_]*\$")


def _split_sql_statements(raw_sql: str) -> list[str]:
    """Divide SQL respetando comentarios --, cadenas '...' y bloques $$ ... $$ de PL/pgSQL."""
    statements: list[str] = []
    buf: list[str] = []
    i = 0
    n = len(raw_sql)
    in_single_quote = False
    dollar_tag: str | None = None

    while i < n:
        ch = raw_sql[i]

        if dollar_tag is not None:
            if raw_sql.startswith(dollar_tag, i):
                buf.append(dollar_tag)
                i += len(dollar_tag)
                dollar_tag = None
                continue
            buf.append(ch)
            i += 1
            continue

        if in_single_quote:
            buf.append(ch)
            if ch == "'":
                if i + 1 < n and raw_sql[i + 1] == "'":
                    buf.append("'")
                    i += 2
                    continue
                in_single_quote = False
            i += 1
            continue

        if ch == "-" and i + 1 < n and raw_sql[i + 1] == "-":
            while i < n and raw_sql[i] != "\n":
                i += 1
            continue

        if ch == "'":
            in_single_quote = True
            buf.append(ch)
            i += 1
            continue

        if ch == "$":
            match = _DOLLAR_TAG_RE.match(raw_sql, i)
            if match:
                dollar_tag = match.group(0)
                buf.append(dollar_tag)
                i += len(dollar_tag)
                continue

        if ch == ";":
            stmt = "".join(buf).strip()
            if stmt:
                statements.append(stmt)
            buf.clear()
            i += 1
            continue

        buf.append(ch)
        i += 1

    tail = "".join(buf).strip()
    if tail:
        statements.append(tail)
    return statements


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
