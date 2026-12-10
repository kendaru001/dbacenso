import { useCallback, useEffect, useRef, useState } from "react";

export type WakeLockStatus = "inactive" | "active" | "unsupported" | "denied";

interface WakeLockSentinelLike {
  released: boolean;
  release: () => Promise<void>;
  addEventListener?: (type: "release", listener: () => void) => void;
}

interface NavigatorWithWakeLock {
  wakeLock?: {
    request: (type: "screen") => Promise<WakeLockSentinelLike>;
  };
}

export function useScreenWakeLock(active: boolean) {
  const sentinelRef = useRef<WakeLockSentinelLike | null>(null);
  const [status, setStatus] = useState<WakeLockStatus>(() =>
    typeof navigator !== "undefined" && "wakeLock" in navigator ? "inactive" : "unsupported",
  );

  const releaseWakeLock = useCallback(async () => {
    const cur = sentinelRef.current;
    sentinelRef.current = null;
    if (cur && !cur.released) {
      try {
        await cur.release();
      } catch {
        // ignora si ya fue liberado por el navegador
      }
    }
    setStatus(typeof navigator !== "undefined" && "wakeLock" in navigator ? "inactive" : "unsupported");
  }, []);

  const requestWakeLock = useCallback(async () => {
    const nav = navigator as unknown as NavigatorWithWakeLock;
    if (!nav.wakeLock || typeof nav.wakeLock.request !== "function") {
      setStatus("unsupported");
      return;
    }
    try {
      const sentinel = await nav.wakeLock.request("screen");
      sentinelRef.current = sentinel;
      setStatus("active");
      sentinel.addEventListener?.("release", () => {
        if (sentinelRef.current === sentinel) {
          sentinelRef.current = null;
          setStatus("inactive");
        }
      });
    } catch {
      setStatus("denied");
    }
  }, []);

  useEffect(() => {
    if (!active) {
      void releaseWakeLock();
      return;
    }

    void requestWakeLock();

    const handleVisibilityChange = () => {
      if (document.visibilityState === "visible" && active) {
        void requestWakeLock();
      }
    };
    document.addEventListener("visibilitychange", handleVisibilityChange);

    return () => {
      document.removeEventListener("visibilitychange", handleVisibilityChange);
      void releaseWakeLock();
    };
  }, [active, requestWakeLock, releaseWakeLock]);

  return {
    wakeLockStatus: status,
    retryWakeLock: requestWakeLock,
  };
}
