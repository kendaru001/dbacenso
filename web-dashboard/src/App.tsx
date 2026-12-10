import { useCallback, useEffect, useState } from "react";
import { LogOut, Map, MapPin, PawPrint, Users } from "lucide-react";
import { gisApi, setUnauthorizedHandler } from "./api/client";
import { LoginView } from "./features/auth/LoginView";
import { BrigadistasView } from "./features/brigadistas/BrigadistasView";
import { CampoApp } from "./features/campo/CampoApp";
import { MapAnalyticsView } from "./features/map-analytics/MapAnalyticsView";
import { SectorsView } from "./features/sectors/SectorsView";
import type { AdminUser, DashboardMapData, MapFilters } from "./types/gis";

type TabId = "map" | "sectors" | "brigadistas";

const INITIAL_FILTERS: MapFilters = {
  species: "all",
  zone_type: "",
  sector_id: "",
  indicator: "",
  date_from: "",
  date_to: "",
};

export function App() {
  if (typeof window !== "undefined" && window.location.pathname.startsWith("/campo")) {
    return <CampoApp />;
  }

  const [user, setUser] = useState<AdminUser | null>(null);
  const [sessionExpired, setSessionExpired] = useState(false);
  const [authChecking, setAuthChecking] = useState(true);
  const [activeTab, setActiveTab] = useState<TabId>("map");
  const [filters, setFilters] = useState<MapFilters>(INITIAL_FILTERS);
  const [data, setData] = useState<DashboardMapData | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setUnauthorizedHandler(() => {
      setSessionExpired(true);
      setUser(null);
      setData(null);
    });
    if (!gisApi.isAuthenticated()) {
      setAuthChecking(false);
      return () => setUnauthorizedHandler(null);
    }
    void gisApi
      .getMe()
      .then((me) => setUser(me))
      .catch(() => {
        gisApi.logout();
        setUser(null);
      })
      .finally(() => setAuthChecking(false));
    return () => setUnauthorizedHandler(null);
  }, []);

  const fetchData = useCallback(async () => {
    if (!user) return;
    setLoading(true);
    setError(null);
    try {
      const res = await gisApi.getMapData(filters);
      setData(res);
    } catch (err) {
      setError(err instanceof Error ? err.message : "No se pudo conectar con la API GIS.");
    } finally {
      setLoading(false);
    }
  }, [filters, user]);

  useEffect(() => {
    if (user) {
      void fetchData();
    }
  }, [user, fetchData]);

  if (authChecking) {
    return (
      <div className="app-shell" style={{ alignItems: "center", justifyContent: "center" }}>
        <p style={{ color: "var(--muted)", fontWeight: 600 }}>Verificando sesión administrativa...</p>
      </div>
    );
  }

  if (!user) {
    return (
      <LoginView
        sessionExpired={sessionExpired}
        onSuccess={(logged) => {
          setSessionExpired(false);
          setUser(logged);
        }}
      />
    );
  }

  return (
    <div className="app-shell">
      <header className="topbar">
        <div className="brand">
          <div className="brand-icon">
            <PawPrint size={20} />
          </div>
          <div>
            <h1>DBA Censo · Centro de Mando</h1>
            <p>{data?.overview.municipality ?? "Altamira, Tamaulipas"} · Monitoreo Territorial</p>
          </div>
        </div>

        <nav className="nav-tabs">
          <button
            type="button"
            className={`nav-tab ${activeTab === "map" ? "active" : ""}`}
            onClick={() => setActiveTab("map")}
          >
            <Map size={15} /> Mapa Operativo
          </button>
          <button
            type="button"
            className={`nav-tab ${activeTab === "sectors" ? "active" : ""}`}
            onClick={() => setActiveTab("sectors")}
          >
            <MapPin size={15} /> Colonias y Exportación
          </button>
          <button
            type="button"
            className={`nav-tab ${activeTab === "brigadistas" ? "active" : ""}`}
            onClick={() => setActiveTab("brigadistas")}
          >
            <Users size={15} /> Brigadistas y QR
          </button>
          <button
            type="button"
            className="nav-tab"
            title={`Sesión: ${user.username} (${user.role})`}
            onClick={() => {
              gisApi.logout();
              setSessionExpired(false);
              setUser(null);
              setData(null);
            }}
          >
            <LogOut size={15} /> Salir ({user.username})
          </button>
        </nav>
      </header>

      {activeTab === "map" ? (
        <MapAnalyticsView
          data={data}
          loading={loading}
          error={error}
          filters={filters}
          onFiltersChange={setFilters}
          onRefresh={() => void fetchData()}
        />
      ) : (
        <main className="main-content">
          {error && <div className="error-banner">{error}</div>}
          {activeTab === "sectors" && (
            <SectorsView sectors={data?.sectors ?? []} onChanged={() => void fetchData()} />
          )}
          {activeTab === "brigadistas" && <BrigadistasView />}
        </main>
      )}
    </div>
  );
}
