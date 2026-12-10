import { useState } from "react";
import { CheckCircle2, KeyRound, MapPin, PawPrint, Wifi } from "lucide-react";
import { refreshFieldPackagesFromServer, registerBrigadistaDevice } from "../services/campoApi";
import type { OfflineMapCacheStatus } from "../services/pmtilesOfflineStore";
import type { DeviceCredentialsRecord } from "../types";

interface CampoRegistrationViewProps {
  initialToken: string;
  onRegistered: (creds: DeviceCredentialsRecord) => void;
}

export function CampoRegistrationView({
  initialToken,
  onRegistered,
}: CampoRegistrationViewProps) {
  const [token, setToken] = useState(() =>
    initialToken.replace(/[^A-Za-z0-9]/g, "").toUpperCase().slice(0, 6),
  );
  const [brigadistaName, setBrigadistaName] = useState("");
  const [busy, setBusy] = useState(false);
  const [statusStep, setStatusStep] = useState<string | null>(null);
  const [mapProgress, setMapProgress] = useState<OfflineMapCacheStatus | null>(null);
  const [error, setError] = useState<string | null>(null);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      setStatusStep("Vinculando dispositivo de campo...");
      const creds = await registerBrigadistaDevice(token, brigadistaName);

      setStatusStep("Descargando sectores, plantilla y mapa offline (3.31 MB)...");
      await refreshFieldPackagesFromServer((st) => {
        setMapProgress(st);
      });

      onRegistered(creds);
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo completar el registro.");
    } finally {
      setBusy(false);
      setStatusStep(null);
    }
  };

  return (
    <div className="campo-shell">
      <header className="campo-topbar">
        <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
          <div className="brand-icon">
            <PawPrint size={20} />
          </div>
          <div>
            <h1>DBA Censo · Altamira Campo</h1>
            <p>PWA Offline-First para iOS / Android</p>
          </div>
        </div>
        <span className="campo-pill campo-pill-neutral">
          <Wifi size={13} /> {navigator.onLine ? "En línea" : "Sin red"}
        </span>
      </header>

      <main className="campo-body">
        <form className="campo-card" onSubmit={(e) => void handleSubmit(e)}>
          <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
            <KeyRound size={20} color="#6d1a2e" />
            <h2 style={{ margin: 0, fontSize: "1.08rem" }}>Vinculación de Brigadista</h2>
          </div>

          <p style={{ margin: 0, fontSize: "0.86rem", color: "#4b4547", lineHeight: 1.45 }}>
            Ingresa el código de 6 caracteres emitido por coordinación para descargar las colonias de
            Altamira y el mapa vectorial offline antes de salir a caminar.
          </p>

          {initialToken && (
            <div
              style={{
                background: "#d4f2e5",
                color: "#005a3b",
                border: "1.5px solid #00875a",
                borderRadius: 10,
                padding: "8px 12px",
                fontSize: "0.82rem",
                fontWeight: 700,
                display: "flex",
                alignItems: "center",
                gap: 8,
              }}
            >
              <CheckCircle2 size={16} />
              Código detectado desde enlace/QR: <strong>{initialToken}</strong>
            </div>
          )}

          <div>
            <label
              htmlFor="campo-token-input"
              style={{ display: "block", fontSize: "0.82rem", fontWeight: 700, marginBottom: 6 }}
            >
              Código de invitación (6 caracteres)
            </label>
            <input
              id="campo-token-input"
              className="campo-input"
              required
              maxLength={6}
              autoCapitalize="characters"
              autoCorrect="off"
              placeholder="EJ. A7K9M2"
              value={token}
              onChange={(e) =>
                setToken(e.target.value.replace(/[^A-Za-z0-9]/g, "").toUpperCase().slice(0, 6))
              }
              style={{ letterSpacing: "0.2em", textTransform: "uppercase", textAlign: "center" }}
            />
          </div>

          <div>
            <label
              htmlFor="campo-name-input"
              style={{ display: "block", fontSize: "0.82rem", fontWeight: 700, marginBottom: 6 }}
            >
              Nombre del brigadista / voluntario
            </label>
            <input
              id="campo-name-input"
              className="campo-input"
              required
              minLength={2}
              placeholder="Ej. María Guadalupe Pérez"
              value={brigadistaName}
              onChange={(e) => setBrigadistaName(e.target.value)}
            />
          </div>

          {error && (
            <div
              style={{
                background: "#ffe5e3",
                color: "#9b111e",
                border: "1.5px solid #de350b",
                borderRadius: 10,
                padding: "10px 12px",
                fontSize: "0.84rem",
                fontWeight: 700,
              }}
            >
              {error}
            </div>
          )}

          {statusStep && (
            <div
              style={{
                background: "#f0ecea",
                borderRadius: 10,
                padding: "10px 12px",
                fontSize: "0.82rem",
                fontWeight: 700,
              }}
            >
              <div>{statusStep}</div>
              {mapProgress?.downloading && (
                <div style={{ marginTop: 6, color: "#6d1a2e" }}>
                  Mapa Altamira (.pmtiles): {mapProgress.progressPct}%
                </div>
              )}
            </div>
          )}

          <button type="submit" className="campo-btn-giant campo-btn-primary" disabled={busy}>
            <MapPin size={20} />
            {busy ? "Preparando entorno offline..." : "Vincular y Descargar Datos"}
          </button>
        </form>
      </main>
    </div>
  );
}
