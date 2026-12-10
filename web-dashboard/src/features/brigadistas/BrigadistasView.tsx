import { useEffect, useMemo, useState } from "react";
import { Ban, Copy, Download, Printer, QrCode, Search, Smartphone, X } from "lucide-react";
import { gisApi } from "../../api/client";
import type { DeviceItem, InvitationTokenItem } from "../../types/gis";

function AuthorizedQrImage({
  url,
  code,
  className,
}: {
  url: string;
  code: string;
  className?: string;
}) {
  const [blobUrl, setBlobUrl] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    let createdUrl: string | null = null;
    void gisApi
      .fetchAuthorizedBlobUrl(url)
      .then((objUrl) => {
        createdUrl = objUrl;
        if (active) setBlobUrl(objUrl);
      })
      .catch(() => {
        if (active) setBlobUrl(null);
      });
    return () => {
      active = false;
      if (createdUrl) URL.revokeObjectURL(createdUrl);
    };
  }, [url]);

  if (!blobUrl) {
    return (
      <div
        className={className}
        style={{
          width: 172,
          height: 172,
          border: "1px solid var(--border)",
          borderRadius: 10,
          display: "flex",
          alignItems: "center",
          justifyContent: "center",
          color: "var(--muted)",
          fontSize: "0.78rem",
        }}
      >
        Cargando QR...
      </div>
    );
  }
  return <img src={blobUrl} alt={`QR ${code}`} className={className} />;
}

export function BrigadistasView() {
  const [tokens, setTokens] = useState<InvitationTokenItem[]>([]);
  const [devices, setDevices] = useState<DeviceItem[]>([]);
  const [searchQuery, setSearchQuery] = useState("");
  const [label, setLabel] = useState("");
  const [maxUses, setMaxUses] = useState(5);
  const [expiresInDays, setExpiresInDays] = useState(30);
  const [batchCount, setBatchCount] = useState(1);
  const [loading, setLoading] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const [createModalOpen, setCreateModalOpen] = useState(false);
  const [previewToken, setPreviewToken] = useState<InvitationTokenItem | null>(null);
  const [printSheetTokens, setPrintSheetTokens] = useState<InvitationTokenItem[] | null>(null);

  const loadData = async () => {
    setLoading(true);
    setError(null);
    try {
      const [toks, devs] = await Promise.all([gisApi.listTokens(), gisApi.listDevices()]);
      setTokens(toks);
      setDevices(devs);
    } catch (err) {
      setError(err instanceof Error ? err.message : "Error cargando brigadistas.");
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    void loadData();
  }, []);

  const filteredTokens = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return tokens;
    return tokens.filter(
      (t) =>
        t.token_code.toLowerCase().includes(q) ||
        (t.label ?? "").toLowerCase().includes(q),
    );
  }, [tokens, searchQuery]);

  const filteredDevices = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    if (!q) return devices;
    return devices.filter(
      (d) =>
        d.brigadista_name.toLowerCase().includes(q) ||
        d.device_model.toLowerCase().includes(q),
    );
  }, [devices, searchQuery]);

  const handleGenerate = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setNotice(null);
    setLoading(true);
    try {
      const count = Math.min(30, Math.max(1, Math.round(Number(batchCount) || 1)));
      const baseLabel = label.trim() || "Brigadista Altamira";
      const createdList: InvitationTokenItem[] = [];
      for (let i = 1; i <= count; i++) {
        const suffix = count > 1 ? ` #${String(i).padStart(2, "0")}` : "";
        const created = await gisApi.createToken({
          label: `${baseLabel}${suffix}`.slice(0, 120),
          max_uses: maxUses,
          expires_in_days: expiresInDays,
        });
        createdList.push(created);
      }

      setLabel("");
      setBatchCount(1);
      setCreateModalOpen(false);
      if (createdList.length === 1) {
        setPreviewToken(createdList[0]);
        setNotice(`Token ${createdList[0].token_code} generado con QR listo.`);
      } else {
        setPrintSheetTokens(createdList);
        setNotice(`Se emitieron ${createdList.length} códigos QR listos para impresión por brigada.`);
      }
      await loadData();
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo generar el token.");
    } finally {
      setLoading(false);
    }
  };

  const handleRevoke = async (code: string) => {
    setError(null);
    try {
      await gisApi.revokeToken(code);
      setNotice(`Token ${code} revocado.`);
      await loadData();
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo revocar el token.");
    }
  };

  const copyLink = async (link: string) => {
    try {
      await navigator.clipboard.writeText(link);
      setNotice(`Enlace copiado: ${link}`);
    } catch {
      setNotice(link);
    }
  };

  return (
    <>
      <div style={{ display: "flex", flexDirection: "column", gap: 16 }}>
        {error && <div className="error-banner">{error}</div>}
        {notice && <div className="info-banner">{notice}</div>}

        <section className="panel">
          <div className="panel-header">
            <h2 className="panel-title">
              <QrCode size={18} /> Control de Brigadistas y Códigos QR ({tokens.length})
            </h2>
            <div style={{ display: "flex", gap: 10, flexWrap: "wrap", alignItems: "center" }}>
              <div style={{ position: "relative", minWidth: 230 }}>
                <Search
                  size={15}
                  style={{ position: "absolute", left: 10, top: 10, color: "var(--muted)" }}
                />
                <input
                  style={{
                    height: 36,
                    width: "100%",
                    borderRadius: 8,
                    border: "1px solid var(--border)",
                    padding: "0 10px 0 32px",
                    fontSize: "0.85rem",
                  }}
                  placeholder="Buscar token o brigadista..."
                  value={searchQuery}
                  onChange={(e) => setSearchQuery(e.target.value)}
                />
              </div>
              <button
                type="button"
                className="btn"
                onClick={() => {
                  const activeTokens = filteredTokens.filter((t) => t.is_active);
                  if (activeTokens.length === 0) {
                    setError("No hay códigos QR activos para imprimir.");
                    return;
                  }
                  setError(null);
                  setPrintSheetTokens(activeTokens);
                }}
              >
                <Printer size={15} /> Hoja de QRs Activos ({filteredTokens.filter((t) => t.is_active).length})
              </button>
              <button
                type="button"
                className="btn btn-primary"
                onClick={() => setCreateModalOpen(true)}
              >
                <QrCode size={15} /> Nuevo Código QR
              </button>
            </div>
          </div>

          <div className="qr-grid">
            {filteredTokens.map((tok) => (
              <div key={tok.id} className="qr-card">
                <div style={{ display: "flex", width: "100%", justifyContent: "space-between", alignItems: "center" }}>
                  <strong style={{ fontSize: "1.15rem", letterSpacing: "0.08em" }}>{tok.token_code}</strong>
                  <span className={`badge ${tok.is_active ? "badge-active" : "badge-revoked"}`}>
                    {tok.is_active ? "Activo" : "Inactivo"}
                  </span>
                </div>
                <div style={{ fontSize: "0.82rem", color: "var(--muted)" }}>{tok.label || "Sin etiqueta"}</div>
                <AuthorizedQrImage url={tok.qr_image_url} code={tok.token_code} />
                <div style={{ fontSize: "0.78rem", color: "var(--muted)" }}>
                  Usos: <strong>{tok.used_count} / {tok.max_uses}</strong>
                </div>
                <div style={{ display: "flex", gap: 6, flexWrap: "wrap", justifyContent: "center" }}>
                  <button
                    type="button"
                    className="btn btn-sm"
                    onClick={() => setPreviewToken(tok)}
                  >
                    <Printer size={13} /> Imprimir
                  </button>
                  <button
                    type="button"
                    className="btn btn-sm"
                    onClick={() => void gisApi.downloadAuthorizedFile(tok.qr_image_url, `qr_${tok.token_code}.png`)}
                  >
                    <Download size={13} /> PNG
                  </button>
                  {tok.is_active && (
                    <button type="button" className="btn btn-sm btn-danger" onClick={() => void handleRevoke(tok.token_code)}>
                      <Ban size={13} /> Revocar
                    </button>
                  )}
                </div>
              </div>
            ))}
          </div>
        </section>

        <section className="panel">
          <div className="panel-header">
            <h3 className="panel-title">
              <Smartphone size={18} /> Dispositivos en Campo ({filteredDevices.length})
            </h3>
          </div>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th>Brigadista</th>
                  <th>Modelo</th>
                  <th>Android</th>
                  <th>App</th>
                  <th>Estado</th>
                  <th>Última Sincronización</th>
                </tr>
              </thead>
              <tbody>
                {filteredDevices.map((dev) => (
                  <tr key={dev.id}>
                    <td><strong>{dev.brigadista_name}</strong></td>
                    <td>{dev.device_model}</td>
                    <td>{dev.os_name} {dev.os_version}</td>
                    <td>v{dev.app_version}</td>
                    <td>
                      <span className={`badge ${dev.status === "active" ? "badge-active" : "badge-revoked"}`}>
                        {dev.status}
                      </span>
                    </td>
                    <td>{dev.last_sync_at ? new Date(dev.last_sync_at).toLocaleString("es-MX") : "Sin envíos"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
      </div>

      {/* Modal limpio de creación de token QR */}
      {createModalOpen && (
        <div className="modal-backdrop">
          <form className="modal-card" onSubmit={(e) => void handleGenerate(e)}>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <h3 className="panel-title">
                <QrCode size={18} /> Emitir Acceso QR para Brigadista
              </h3>
              <button
                type="button"
                className="btn btn-sm"
                onClick={() => setCreateModalOpen(false)}
              >
                <X size={15} />
              </button>
            </div>

            <div className="field">
              <label>Etiqueta / Zona asignada</label>
              <input
                required
                placeholder="Ej. Brigada Zona Centro Altamira"
                value={label}
                onChange={(e) => setLabel(e.target.value)}
              />
            </div>

            <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr 1fr", gap: 10 }}>
              <div className="field">
                <label>Cantidad QRs (lote)</label>
                <input
                  type="number"
                  min={1}
                  max={30}
                  value={batchCount}
                  onChange={(e) => setBatchCount(Number(e.target.value))}
                />
              </div>
              <div className="field">
                <label>Usos máximos c/u</label>
                <input
                  type="number"
                  min={1}
                  max={500}
                  value={maxUses}
                  onChange={(e) => setMaxUses(Number(e.target.value))}
                />
              </div>
              <div className="field">
                <label>Vigencia (días)</label>
                <input
                  type="number"
                  min={1}
                  max={365}
                  value={expiresInDays}
                  onChange={(e) => setExpiresInDays(Number(e.target.value))}
                />
              </div>
            </div>

            <div style={{ display: "flex", gap: 10, justifyContent: "flex-end" }}>
              <button type="button" className="btn" onClick={() => setCreateModalOpen(false)}>
                Cancelar
              </button>
              <button type="submit" className="btn btn-primary" disabled={loading}>
                Generar Token y Ver QR
              </button>
            </div>
          </form>
        </div>
      )}

      {/* Modal vista previa imprimible de QR */}
      {previewToken && (
        <div className="modal-backdrop">
          <div className="modal-card" style={{ alignItems: "center", textAlign: "center" }}>
            <div className="no-print" style={{ display: "flex", width: "100%", justifyContent: "space-between", alignItems: "center" }}>
              <h3 className="panel-title">Credencial QR · Altamira</h3>
              <button type="button" className="btn btn-sm" onClick={() => setPreviewToken(null)}>
                <X size={15} />
              </button>
            </div>

            <div style={{ fontSize: "0.86rem", color: "var(--muted)", fontWeight: 700 }}>
              DBA CENSO ALTAMIRA · {previewToken.label || "Brigada de Campo"}
            </div>
            <AuthorizedQrImage
              url={previewToken.qr_image_url}
              code={previewToken.token_code}
              className="qr-preview-img"
            />
            <div style={{ fontSize: "1.6rem", fontWeight: 800, letterSpacing: "0.14em" }}>
              {previewToken.token_code}
            </div>
            <code style={{ fontSize: "0.78rem", color: "var(--muted)" }}>{previewToken.deep_link}</code>

            <div className="no-print" style={{ display: "flex", gap: 8, flexWrap: "wrap", justifyContent: "center" }}>
              <button
                type="button"
                className="btn btn-primary"
                onClick={() =>
                  void copyLink(`${window.location.origin}/campo?token=${previewToken.token_code}`)
                }
              >
                <Copy size={14} /> Copiar Link PWA (/campo)
              </button>
              <button type="button" className="btn" onClick={() => void copyLink(previewToken.deep_link)}>
                <Copy size={14} /> Enlace App Android
              </button>
              <button
                type="button"
                className="btn"
                onClick={() => void gisApi.downloadAuthorizedFile(previewToken.qr_image_url, `qr_${previewToken.token_code}.png`)}
              >
                <Download size={14} /> Descargar PNG
              </button>
              <button type="button" className="btn btn-primary" onClick={() => window.print()}>
                <Printer size={14} /> Imprimir Tarjeta
              </button>
            </div>
          </div>
        </div>
      )}
      {/* Modal hoja imprimible por lote / QRs activos */}
      {printSheetTokens && (
        <div className="modal-backdrop">
          <div className="modal-card modal-card-wide">
            <div className="no-print" style={{ display: "flex", width: "100%", justifyContent: "space-between", alignItems: "center", gap: 8 }}>
              <h3 className="panel-title">
                <Printer size={18} /> Hoja Imprimible de Credenciales QR ({printSheetTokens.length})
              </h3>
              <div style={{ display: "flex", gap: 8 }}>
                <button type="button" className="btn btn-primary" onClick={() => window.print()}>
                  <Printer size={14} /> Imprimir Hoja
                </button>
                <button type="button" className="btn btn-sm" onClick={() => setPrintSheetTokens(null)}>
                  <X size={15} />
                </button>
              </div>
            </div>

            <div className="qr-print-sheet-grid">
              {printSheetTokens.map((tok) => (
                <div key={tok.id} className="qr-print-tile">
                  <div style={{ fontSize: "0.72rem", fontWeight: 800, color: "#6d1a2e" }}>
                    DBA CENSO ALTAMIRA
                  </div>
                  <div style={{ fontSize: "0.8rem", fontWeight: 700, color: "var(--text)" }}>
                    {tok.label || "Brigadista"}
                  </div>
                  <AuthorizedQrImage url={tok.qr_image_url} code={tok.token_code} />
                  <div style={{ fontSize: "1.2rem", fontWeight: 800, letterSpacing: "0.14em" }}>
                    {tok.token_code}
                  </div>
                  <div style={{ fontSize: "0.68rem", color: "var(--muted)" }}>
                    {tok.used_count}/{tok.max_uses} usos · {tok.deep_link}
                  </div>
                </div>
              ))}
            </div>
          </div>
        </div>
      )}
    </>
  );
}
