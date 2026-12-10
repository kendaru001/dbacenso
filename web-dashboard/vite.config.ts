import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { VitePWA } from "vite-plugin-pwa";

export default defineConfig({
  plugins: [
    react(),
    VitePWA({
      registerType: "autoUpdate",
      injectRegister: "auto",
      includeAssets: ["pwa-192x192.png", "pwa-512x512.png"],
      manifest: {
        name: "DBA Censo · Altamira Campo",
        short_name: "DBA Campo",
        description: "Aplicación offline-first de censo y monitoreo en campo de fauna urbana (Altamira).",
        lang: "es",
        start_url: "/campo",
        scope: "/",
        display: "standalone",
        orientation: "portrait",
        background_color: "#f7f5f4",
        theme_color: "#6d1a2e",
        icons: [
          {
            src: "/pwa-192x192.png",
            sizes: "192x192",
            type: "image/png",
            purpose: "any maskable",
          },
          {
            src: "/pwa-512x512.png",
            sizes: "512x512",
            type: "image/png",
            purpose: "any maskable",
          },
        ],
      },
      workbox: {
        globPatterns: ["**/*.{js,css,html,ico,png,svg,woff2}"],
        maximumFileSizeToCacheInBytes: 5 * 1024 * 1024,
        navigateFallback: "/index.html",
        navigateFallbackDenylist: [/^\/api\//],
        runtimeCaching: [
          {
            urlPattern: /\/api\/v1\/maps\/.*\.pmtiles$/i,
            handler: "CacheFirst",
            options: {
              cacheName: "dbacenso-pmtiles-v1",
              rangeRequests: true,
              cacheableResponse: {
                statuses: [0, 200, 206],
              },
              expiration: {
                maxEntries: 4,
                maxAgeSeconds: 60 * 60 * 24 * 60,
              },
            },
          },
          {
            urlPattern: /^https:\/\/tiles\.openfreemap\.org\/fonts\/.*/i,
            handler: "CacheFirst",
            options: {
              cacheName: "dbacenso-fonts-v1",
              cacheableResponse: {
                statuses: [0, 200],
              },
              expiration: {
                maxEntries: 64,
                maxAgeSeconds: 60 * 60 * 24 * 30,
              },
            },
          },
        ],
      },
    }),
  ],
  server: {
    host: "127.0.0.1",
    port: 5173,
    proxy: {
      "/api": {
        target: "http://127.0.0.1:8000",
        changeOrigin: true,
      },
      "/health": {
        target: "http://127.0.0.1:8000",
        changeOrigin: true,
      },
    },
  },
});
