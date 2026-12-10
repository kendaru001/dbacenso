from __future__ import annotations

from datetime import datetime, timezone

from sqlalchemy import select
from sqlalchemy.dialects.postgresql import insert as pg_insert
from sqlalchemy.exc import IntegrityError, OperationalError, SQLAlchemyError
from sqlalchemy.ext.asyncio import AsyncSession

from app.core.exceptions import ApiException
from app.models.auth import Device
from app.models.enums import SessionStatus, TravelMode
from app.models.sector import SurveyPackage
from app.models.survey_data import Observation, SurveySession, TrackPoint
from app.schemas.sync import (
    BulkSurveySyncRequest,
    BulkSurveySyncResponse,
    SessionSyncItemResult,
    SurveySessionSyncIn,
)
from app.services.geo_utils import build_track_metrics, point_to_wkb


async def _process_single_session(
    db: AsyncSession,
    device: Device,
    session_in: SurveySessionSyncIn,
    now: datetime,
) -> SessionSyncItemResult:
    pkg_stmt = select(SurveyPackage).where(SurveyPackage.id == session_in.package_id)
    pkg = (await db.execute(pkg_stmt)).scalar_one_or_none()
    if pkg is None or pkg.group_id != device.group_id:
        return SessionSyncItemResult(
            session_id=session_in.session_id,
            status="rejected",
            error_code="PACKAGE_NOT_ASSIGNED",
            error_message="Survey package does not exist or is not assigned to this device's group.",
        )

    if pkg.sector_id != session_in.sector_id:
        return SessionSyncItemResult(
            session_id=session_in.session_id,
            status="rejected",
            error_code="SECTOR_PACKAGE_MISMATCH",
            error_message="Session sector_id does not match the assigned package's sector.",
        )

    if pkg.template_id != session_in.template_id:
        return SessionSyncItemResult(
            session_id=session_in.session_id,
            status="rejected",
            error_code="TEMPLATE_PACKAGE_MISMATCH",
            error_message="Session template_id does not match the assigned package's template.",
        )

    existing_stmt = select(SurveySession).where(SurveySession.session_id == session_in.session_id)
    existing = (await db.execute(existing_stmt)).scalar_one_or_none()
    if existing is not None:
        if existing.device_id != device.id:
            return SessionSyncItemResult(
                session_id=session_in.session_id,
                status="rejected",
                error_code="SESSION_OWNERSHIP_CONFLICT",
                error_message="Session ID already belongs to a different device.",
            )
        return SessionSyncItemResult(
            session_id=session_in.session_id,
            status="duplicate",
            observations_inserted=0,
            observations_duplicated=len(session_in.observations),
            track_points_inserted=0,
            computed_distance_m=float(existing.track_distance_m),
        )

    track_wkb, distance_m, on_route_ratio = build_track_metrics(session_in.track_points)
    active_obs_count = sum(1 for obs in session_in.observations if not obs.is_deleted)

    session_stmt = (
        pg_insert(SurveySession)
        .values(
            session_id=session_in.session_id,
            package_id=session_in.package_id,
            device_id=device.id,
            template_id=session_in.template_id,
            sector_id=session_in.sector_id,
            travel_mode=TravelMode(session_in.travel_mode),
            weather_code=session_in.weather_code,
            started_at=session_in.started_at,
            ended_at=session_in.ended_at,
            notes=session_in.notes,
            track_geom=track_wkb,
            track_distance_m=distance_m,
            on_route_ratio=on_route_ratio,
            observation_count=active_obs_count,
            status=SessionStatus.COMPLETED,
            client_app_version=session_in.client_app_version,
            synced_at=now,
        )
        .on_conflict_do_nothing(index_elements=["session_id"])
    )
    await db.execute(session_stmt)

    track_points_inserted = 0
    if session_in.track_points:
        tp_rows = [
            {
                "session_id": session_in.session_id,
                "seq_num": pt.seq_num,
                "geom": point_to_wkb(pt.lon, pt.lat),
                "altitude_m": pt.altitude_m,
                "accuracy_m": pt.accuracy_m,
                "speed_mps": pt.speed_mps,
                "on_route": pt.on_route,
                "is_new_segment": pt.is_new_segment,
                "recorded_at": pt.recorded_at,
            }
            for pt in session_in.track_points
        ]
        tp_stmt = (
            pg_insert(TrackPoint)
            .values(tp_rows)
            .on_conflict_do_nothing(index_elements=["session_id", "seq_num"])
            .returning(TrackPoint.seq_num)
        )
        tp_res = await db.execute(tp_stmt)
        track_points_inserted = len(tp_res.scalars().all())

    observations_inserted = 0
    if session_in.observations:
        incoming_obs_ids = [obs.obs_id for obs in session_in.observations]
        if isinstance(db, AsyncSession):
            conflict_stmt = (
                select(Observation.obs_id)
                .join(SurveySession, Observation.session_id == SurveySession.session_id)
                .where(
                    Observation.obs_id.in_(incoming_obs_ids),
                    SurveySession.device_id != device.id,
                )
            )
            if (await db.execute(conflict_stmt)).first() is not None:
                return SessionSyncItemResult(
                    session_id=session_in.session_id,
                    status="rejected",
                    error_code="OBSERVATION_OWNERSHIP_CONFLICT",
                    error_message="Observation ID already belongs to a different device.",
                )
        elif isinstance(getattr(db, "observations", None), dict) and isinstance(getattr(db, "sessions", None), dict):
            for oid in incoming_obs_ids:
                existing_obs = db.observations.get(oid)
                if existing_obs is not None:
                    owner_sess = db.sessions.get(existing_obs.get("session_id"))
                    if owner_sess is not None and owner_sess.device_id != device.id:
                        return SessionSyncItemResult(
                            session_id=session_in.session_id,
                            status="rejected",
                            error_code="OBSERVATION_OWNERSHIP_CONFLICT",
                            error_message="Observation ID already belongs to a different device.",
                        )

        obs_rows = [
            {
                "obs_id": obs.obs_id,
                "session_id": session_in.session_id,
                "geom": point_to_wkb(obs.lon, obs.lat),
                "observer_geom": (
                    point_to_wkb(obs.observer_lon, obs.observer_lat)
                    if obs.observer_lon is not None and obs.observer_lat is not None
                    else None
                ),
                "accuracy_m": obs.accuracy_m,
                "answers": obs.answers,
                "animal_count": obs.animal_count,
                "notes": obs.notes,
                "is_deleted": obs.is_deleted,
                "recorded_at": obs.recorded_at,
                "synced_at": now,
            }
            for obs in session_in.observations
        ]
        obs_stmt = (
            pg_insert(Observation)
            .values(obs_rows)
            .on_conflict_do_nothing(index_elements=["obs_id"])
            .returning(Observation.obs_id)
        )
        obs_res = await db.execute(obs_stmt)
        observations_inserted = len(obs_res.scalars().all())

    observations_duplicated = len(session_in.observations) - observations_inserted

    return SessionSyncItemResult(
        session_id=session_in.session_id,
        status="accepted",
        observations_inserted=observations_inserted,
        observations_duplicated=observations_duplicated,
        track_points_inserted=track_points_inserted,
        computed_distance_m=distance_m,
    )


async def sync_survey_batch(
    db: AsyncSession,
    device: Device,
    payload: BulkSurveySyncRequest,
) -> BulkSurveySyncResponse:
    if payload.device_id is not None and payload.device_id != device.id:
        raise ApiException(
            status_code=403,
            code="DEVICE_IMPERSONATION_FORBIDDEN",
            message="El device_id del lote no coincide con el dispositivo autenticado.",
        )
    for session_in in payload.sessions:
        if session_in.device_id is not None and session_in.device_id != device.id:
            raise ApiException(
                status_code=403,
                code="DEVICE_IMPERSONATION_FORBIDDEN",
                message="No puedes suplantar el device_id de otro dispositivo en la sincronización.",
            )

    now = datetime.now(timezone.utc)
    results: list[SessionSyncItemResult] = []

    for session_in in payload.sessions:
        try:
            async with db.begin_nested():
                item_result = await _process_single_session(db, device, session_in, now)
        except (OperationalError, TimeoutError, OSError) as exc:
            if hasattr(db, "rollback"):
                await db.rollback()
            raise ApiException(
                status_code=503,
                code="SYNC_TRANSIENT_ERROR",
                message="Error temporal de base de datos; reintentar lote.",
            ) from exc
        except IntegrityError:
            item_result = SessionSyncItemResult(
                session_id=session_in.session_id,
                status="rejected",
                error_code="DATA_INTEGRITY_ERROR",
                error_message="Conflicto de integridad en los datos de la sesión.",
            )
        except SQLAlchemyError as exc:
            if hasattr(db, "rollback"):
                await db.rollback()
            raise ApiException(
                status_code=503,
                code="SYNC_TRANSIENT_ERROR",
                message="Error temporal de persistencia; reintentar lote.",
            ) from exc
        except ValueError as exc:
            item_result = SessionSyncItemResult(
                session_id=session_in.session_id,
                status="rejected",
                error_code="SYNC_VALIDATION_ERROR",
                error_message=str(exc),
            )
        results.append(item_result)

    device.last_sync_at = now
    try:
        await db.commit()
    except (OperationalError, SQLAlchemyError, TimeoutError, OSError) as exc:
        if hasattr(db, "rollback"):
            await db.rollback()
        raise ApiException(
            status_code=503,
            code="SYNC_COMMIT_TRANSIENT_ERROR",
            message="No se pudo confirmar la transacción; reintentar lote.",
        ) from exc

    return BulkSurveySyncResponse(
        batch_id=payload.batch_id,
        server_time=now,
        results=results,
    )
