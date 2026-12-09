import { useState } from "react";
import { Lock, PawPrint } from "lucide-react";
import { gisApi } from "../../api/client";
import type { AdminUser } from "../../types/gis";

interface LoginViewProps {
  sessionExpired?: boolean;
  onSuccess: (user: AdminUser) => void;
}

export function LoginView({ sessionExpired = false, onSuccess }: LoginViewProps) {
  const [username, setUsername] = useState("admin");
  const [password, setPassword] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setSubmitting(true);
    setError(null);
    try {
      const res = await gisApi.login(username.trim(), password);
      onSuccess({
        username: res.username,
        role: res.role,
        auth_method: "jwt",
      });
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo iniciar sesión.");
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div
      className="app-shell"
      style={{
        alignItems: "center",
        justifyContent: "center",
        padding: 20,
        background: "linear-gradient(155deg, #561324 0%, #b3282d 48%, #f7f5f4 48.1%)",
      }}
    >
      <form
        className="panel"
        onSubmit={(e) => void handleSubmit(e)}
        style={{
          width: "100%",
          maxWidth: 420,
          padding: 26,
          display: "flex",
          flexDirection: "column",
          gap: 14,
          borderTop: "4px solid var(--gold)",
          boxShadow: "0 14px 36px rgba(86, 19, 36, 0.28)",
        }}
      >
        <div style={{ display: "flex", alignItems: "center", gap: 12 }}>
          <div
            style={{
              width: 44,
              height: 44,
              borderRadius: 10,
              background: "var(--primary-dark)",
              color: "var(--gold)",
              display: "flex",
              alignItems: "center",
              justifyContent: "center",
            }}
          >
            <PawPrint size={24} />
          </div>
          <div>
            <h1 style={{ margin: 0, fontSize: "1.18rem", fontWeight: 800 }}>DBA Censo · Altamira</h1>
            <p style={{ margin: "2px 0 0", fontSize: "0.82rem", color: "var(--muted)" }}>
              Centro de Mando Territorial
            </p>
          </div>
        </div>

        {sessionExpired && !error && (
          <div className="error-banner">
            Tu sesión JWT expiró o fue revocada. Inicia sesión nuevamente.
          </div>
        )}

        {error && <div className="error-banner">{error}</div>}

        <div className="field">
          <label>Usuario de coordinador</label>
          <input
            required
            autoComplete="username"
            value={username}
            onChange={(e) => setUsername(e.target.value)}
          />
        </div>

        <div className="field">
          <label>Contraseña</label>
          <input
            required
            type="password"
            autoComplete="current-password"
            placeholder="••••••••••••"
            value={password}
            onChange={(e) => setPassword(e.target.value)}
          />
        </div>

        <button type="submit" className="btn btn-primary" disabled={submitting} style={{ height: 42 }}>
          <Lock size={15} /> {submitting ? "Validando..." : "Ingresar al Centro de Mando"}
        </button>

        {import.meta.env.DEV && (
          <div style={{ fontSize: "0.76rem", color: "var(--muted)", textAlign: "center" }}>
            Entorno local dev: usuario <code>admin</code> · clave configurada en <code>.env</code>
          </div>
        )}
      </form>
    </div>
  );
}
