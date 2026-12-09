from __future__ import annotations

import unittest
from uuid import uuid4

from pydantic import ValidationError

from app.schemas import (
    BulkSurveySyncRequest,
    BulkSurveySyncResponse,
    DeviceRegisterRequest,
    DeviceRegisterResponse,
    GeoJSONPolygon,
    ObservationSyncIn,
    PackagesDownloadResponse,
    SurveySessionSyncIn,
)


class Phase1ContractsTestCase(unittest.TestCase):
    def test_device_register_normalizes_token_and_validates_40_char_bearer(self) -> None:
        req = DeviceRegisterRequest(
            invitation_token=" a7k9m2 ",
            brigadista_name="  María López ",
            device_model="Xiaomi Redmi 14C",
            os_version="14",
            app_version="1.0.0",
        )
        self.assertEqual(req.invitation_token, "A7K9M2")
        self.assertEqual(req.brigadista_name, "María López")

        with self.assertRaises(ValidationError):
            DeviceRegisterRequest(
                invitation_token="ABC12",
                brigadista_name="María López",
                device_model="Xiaomi Redmi 14C",
                os_version="14",
                app_version="1.0.0",
            )

        resp = DeviceRegisterResponse.model_validate(
            {
                "device_id": str(uuid4()),
                "device_token": "k9Qp2Vx8Lm4Rz7Nw1Yb6Tf3Hj5Dc0Sg8Ea2Wu9Mn",
                "token_type": "Bearer",
                "brigadista_name": "María López",
                "group_id": str(uuid4()),
                "group_name": "Brigada Zona Norte",
                "campaign": {
                    "id": str(uuid4()),
                    "code": "DBA-2026-UR",
                    "name": "Censo DBA Urbano y Rural 2026",
                    "municipality": "Altamira",
                },
                "registered_at": "2026-12-08T17:35:00Z",
            }
        )
        self.assertEqual(len(resp.device_token), 40)

        with self.assertRaises(ValidationError):
            DeviceRegisterResponse.model_validate(
                {
                    **resp.model_dump(mode="json"),
                    "device_token": "short_token",
                }
            )

    def test_packages_download_supports_urban_and_rural_sectors_round_trip(self) -> None:
        template_id = str(uuid4())
        bundle_id = str(uuid4())
        payload = {
            "server_time": "2026-12-08T17:36:10Z",
            "min_supported_app_version": "1.0.0",
            "campaign_name": "Censo DBA Urbano y Rural 2026",
            "group_name": "Brigada Mixta",
            "revoked_package_ids": [],
            "packages": [
                {
                    "id": str(uuid4()),
                    "name": "Sector Urbano Centro",
                    "package_version": 1,
                    "can_repeat": True,
                    "available_from": "2026-12-01T06:00:00Z",
                    "available_until": "2026-12-31T23:59:59Z",
                    "template_id": template_id,
                    "map_bundle_id": bundle_id,
                    "sector": {
                        "id": str(uuid4()),
                        "code": "URB-01",
                        "name": "Colonia Centro",
                        "zone_type": "urban",
                        "locality": "Colonia Centro",
                        "route_buffer_m": 25.0,
                        "gps_min_interval_s": 3,
                        "gps_min_distance_m": 4.0,
                        "require_manual_pin": False,
                        "max_sighting_distance_m": 100.0,
                        "geom": {
                            "type": "Polygon",
                            "coordinates": [
                                [
                                    [-97.9412, 22.3921],
                                    [-97.9350, 22.3921],
                                    [-97.9350, 22.3975],
                                    [-97.9412, 22.3975],
                                    [-97.9412, 22.3921],
                                ]
                            ],
                        },
                    },
                },
                {
                    "id": str(uuid4()),
                    "name": "Ruta Rural Ejido Santa Elena",
                    "package_version": 1,
                    "can_repeat": True,
                    "available_from": "2026-12-01T06:00:00Z",
                    "available_until": None,
                    "template_id": template_id,
                    "map_bundle_id": bundle_id,
                    "sector": {
                        "id": str(uuid4()),
                        "code": "RUR-07",
                        "name": "Camino Ejido Santa Elena",
                        "zone_type": "rural",
                        "locality": "Ejido Santa Elena",
                        "route_buffer_m": 40.0,
                        "gps_min_interval_s": 5,
                        "gps_min_distance_m": 8.0,
                        "require_manual_pin": True,
                        "max_sighting_distance_m": 150.0,
                        "geom": {
                            "type": "LineString",
                            "coordinates": [
                                [-97.9810, 22.4210],
                                [-97.9750, 22.4265],
                            ],
                        },
                    },
                },
            ],
            "templates": [
                {
                    "id": template_id,
                    "slug": "dba_urbano_rural",
                    "version": 1,
                    "title": "Avistamiento Canino / Felino",
                    "schema_sha256": "e" * 64,
                    "questions": [
                        {
                            "id": "species",
                            "order": 1,
                            "title": "Especie",
                            "type": "single_choice",
                            "auto_advance": True,
                            "visible_if": None,
                            "required_if": "true",
                            "options": [
                                {"value": "dog", "label": "Perro", "icon_key": "ic_dog"},
                                {"value": "cat", "label": "Gato", "icon_key": "ic_cat"},
                            ],
                        },
                        {
                            "id": "indicators",
                            "order": 2,
                            "title": "Indicadores",
                            "type": "multi_choice",
                            "auto_advance": False,
                            "visible_if": "species in ['dog', 'cat']",
                            "required_if": "false",
                            "options": [
                                {"value": "collar", "label": "Collar", "icon_key": "ic_collar"},
                                {"value": "ear_tip", "label": "Muesca TNR", "icon_key": "ic_ear_tip"},
                            ],
                        },
                    ],
                }
            ],
            "map_bundles": [
                {
                    "id": bundle_id,
                    "name": "Mapa Base Regional",
                    "format": "pmtiles",
                    "file_url": "https://cdn.dbacenso.local/maps/regional_v1.pmtiles",
                    "file_size_bytes": 18452100,
                    "sha256": "a" * 64,
                    "min_zoom": 10,
                    "max_zoom": 18,
                    "version": 1,
                    "bounds": {
                        "type": "Polygon",
                        "coordinates": [
                            [
                                [-98.05, 22.34],
                                [-97.86, 22.34],
                                [-97.86, 22.46],
                                [-98.05, 22.46],
                                [-98.05, 22.34],
                            ]
                        ],
                    },
                }
            ],
        }
        parsed = PackagesDownloadResponse.model_validate(payload)
        round_tripped = PackagesDownloadResponse.model_validate_json(parsed.model_dump_json())
        self.assertEqual(round_tripped.packages[0].sector.zone_type, "urban")
        self.assertEqual(round_tripped.packages[1].sector.zone_type, "rural")

    def test_geojson_validation_rejects_unclosed_ring_and_invalid_lat(self) -> None:
        with self.assertRaises(ValidationError):
            GeoJSONPolygon(
                coordinates=[
                    [
                        [-97.94, 22.39],
                        [-97.93, 22.39],
                        [-97.93, 22.40],
                        [-97.94, 22.40],
                    ]
                ]
            )

        with self.assertRaises(ValidationError):
            GeoJSONPolygon(
                coordinates=[
                    [
                        [-97.94, 95.0],
                        [-97.93, 22.39],
                        [-97.93, 22.40],
                        [-97.94, 95.0],
                    ]
                ]
            )

    def test_sync_contracts_and_invariants(self) -> None:
        session_id = str(uuid4())
        req = BulkSurveySyncRequest.model_validate(
            {
                "batch_id": str(uuid4()),
                "sent_at": "2026-12-08T18:15:00Z",
                "sessions": [
                    {
                        "session_id": session_id,
                        "package_id": str(uuid4()),
                        "template_id": str(uuid4()),
                        "sector_id": str(uuid4()),
                        "travel_mode": "walking",
                        "weather_code": "clear",
                        "started_at": "2026-12-08T17:40:00Z",
                        "ended_at": "2026-12-08T18:10:00Z",
                        "notes": "Recorrido rural sin incidentes.",
                        "client_app_version": "1.0.0",
                        "track_points": [
                            {
                                "seq_num": 0,
                                "lat": 22.39301,
                                "lon": -97.9395,
                                "altitude_m": 12.4,
                                "accuracy_m": 4.2,
                                "speed_mps": 1.1,
                                "on_route": True,
                                "is_new_segment": True,
                                "recorded_at": "2026-12-08T17:40:03Z",
                            }
                        ],
                        "observations": [
                            {
                                "obs_id": str(uuid4()),
                                "lat": 22.39318,
                                "lon": -97.93942,
                                "observer_lat": 22.39318,
                                "observer_lon": -97.93942,
                                "accuracy_m": 3.8,
                                "answers": {
                                    "species": "dog",
                                    "indicators": ["ear_tip"],
                                },
                                "animal_count": 1,
                                "is_deleted": False,
                                "recorded_at": "2026-12-08T17:41:12Z",
                            }
                        ],
                    }
                ],
            }
        )
        self.assertEqual(str(req.sessions[0].session_id), session_id)

        resp = BulkSurveySyncResponse.model_validate(
            {
                "batch_id": str(req.batch_id),
                "server_time": "2026-12-08T18:15:02Z",
                "results": [
                    {
                        "session_id": session_id,
                        "status": "accepted",
                        "observations_inserted": 1,
                        "observations_duplicated": 0,
                        "track_points_inserted": 1,
                        "computed_distance_m": 0.0,
                    }
                ],
            }
        )
        self.assertEqual(resp.results[0].status, "accepted")

        # Reject ended_at < started_at
        with self.assertRaises(ValidationError):
            SurveySessionSyncIn.model_validate(
                {
                    **req.sessions[0].model_dump(mode="json"),
                    "started_at": "2026-12-08T18:10:00Z",
                    "ended_at": "2026-12-08T17:40:00Z",
                }
            )

        # Reject partial observer coordinates
        with self.assertRaises(ValidationError):
            ObservationSyncIn.model_validate(
                {
                    "obs_id": str(uuid4()),
                    "lat": 22.39,
                    "lon": -97.93,
                    "observer_lat": 22.39,
                    "observer_lon": None,
                    "answers": {"species": "cat"},
                    "recorded_at": "2026-12-08T17:41:12Z",
                }
            )


if __name__ == "__main__":
    unittest.main()
