import Dexie, { type EntityTable } from "dexie";
import type {
  DeviceCredentialsRecord,
  FieldObservationRecord,
  FieldPackageRecord,
  FieldSessionRecord,
  FieldTrackPointRecord,
} from "../types";

export class DbaCensoFieldDb extends Dexie {
  deviceCredentials!: EntityTable<DeviceCredentialsRecord, "id">;
  packages!: EntityTable<FieldPackageRecord, "id">;
  sessions!: EntityTable<FieldSessionRecord, "sessionId">;
  observations!: EntityTable<FieldObservationRecord, "obsId">;
  trackPoints!: EntityTable<FieldTrackPointRecord, "id">;

  constructor() {
    super("dbacenso_campo_offline_db");
    this.version(1).stores({
      deviceCredentials: "id",
      packages: "id, templateId, sectorId",
      sessions: "sessionId, packageId, sectorId, syncState, startedAtIso",
      observations: "obsId, sessionId, isDeleted, recordedAtIso",
      trackPoints: "++id, &[sessionId+seqNum], sessionId",
    });
  }
}

export const fieldDb = new DbaCensoFieldDb();

export async function getPrimaryCredentials(): Promise<DeviceCredentialsRecord | null> {
  return (await fieldDb.deviceCredentials.get("primary")) ?? null;
}

export async function getPendingSyncCount(): Promise<number> {
  return fieldDb.sessions.where("syncState").anyOf(["PENDING_SYNC", "FAILED"]).count();
}
