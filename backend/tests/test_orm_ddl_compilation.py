from __future__ import annotations

from sqlalchemy.dialects import postgresql
from sqlalchemy.schema import CreateIndex, CreateTable

from app.db.base import Base
import app.models  # noqa: F401  # Ensures all models are registered on Base.metadata


def test_all_orm_tables_compile_to_postgresql_postgis_ddl() -> None:
    dialect = postgresql.dialect()
    compiled_tables: dict[str, str] = {}
    compiled_indexes: list[str] = []

    for table in Base.metadata.sorted_tables:
        ddl = str(CreateTable(table).compile(dialect=dialect))
        compiled_tables[table.name] = ddl
        for idx in table.indexes:
            compiled_indexes.append(str(CreateIndex(idx).compile(dialect=dialect)))

    expected_tables = {
        "campaigns",
        "field_groups",
        "invitation_tokens",
        "devices",
        "survey_templates",
        "map_bundles",
        "sectors",
        "survey_packages",
        "survey_sessions",
        "track_points",
        "observations",
    }
    assert expected_tables.issubset(compiled_tables.keys())

    sectors_ddl = compiled_tables["sectors"]
    assert "zone_type" in sectors_ddl
    assert "locality" in sectors_ddl
    assert "geometry(GEOMETRY,4326)" in sectors_ddl

    sessions_ddl = compiled_tables["survey_sessions"]
    assert "geometry(LINESTRING,4326)" in sessions_ddl

    obs_ddl = compiled_tables["observations"]
    assert "JSONB" in obs_ddl
    assert "GENERATED ALWAYS AS" in obs_ddl
    assert "geometry(POINT,4326)" in obs_ddl

    joined_indexes = "\n".join(compiled_indexes).lower()
    assert "using gist" in joined_indexes
    assert "using gin" in joined_indexes
    assert "jsonb_path_ops" in joined_indexes
