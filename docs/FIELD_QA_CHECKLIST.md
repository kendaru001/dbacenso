# Protocolo QA de Campo Offline (Fase 4.2 — Simulacro de Estrés)

Este protocolo valida que la plataforma soporta condiciones reales sin señal de telefonía ni internet, sin pérdida de datos ni corrupción en Room o PostGIS.

---

## 1. Pre-condiciones
- [ ] Instancia PostgreSQL 16 + PostGIS y backend `app.main:app` activos (o `dev_server.py` si es simulacro local controlado).
- [ ] APK compilado instalado en el dispositivo Android de campo.
- [ ] Dispositivo vinculado mediante token QR o código de 6 caracteres (`censo://reg?token=...`).
- [ ] Descarga inicial ejecutada con red: verificar que existen al menos 1 sector urbano y 1 ruta rural, y que `altamira_28003.pmtiles` fue descargado y verificado por SHA-256.
- [ ] Permisos concedidos en el dispositivo: **Ubicación precisa + Todo el tiempo**, **Notificaciones** y **Sin restricciones de batería**.

---

## 2. Ejecución del Simulacro (30 minutos en Modo Avión)
1. **Activar Modo Avión** en el teléfono (Wi-Fi y datos móviles apagados).
2. Abrir **DBA Censo → Sectores**, seleccionar un sector de Altamira e iniciar recorrido.
3. Verificar visualmente:
   - [ ] El mapa base vectorial offline (`.pmtiles`) muestra calles, colonias, cuerpos de agua y el contorno azul del sector sin internet.
   - [ ] La notificación persistente aparece inmediatamente y muestra el nombre del sector.
4. Caminar durante **30 minutos** cubriendo tanto zona dentro del polígono asignado como un desvío breve (> `routeBufferMeters`) fuera del sector:
   - [ ] La polilínea se pinta en **verde** dentro de zona + precisión dinámica y cambia a **rojo** al salir del polígono.
   - [ ] Cada 3–5 s se incrementa el contador de puntos GPS y la distancia recorrida en la barra superior y en la notificación.
5. Capturar **50+ avistamientos simulados** mezclando:
   - [ ] Captura ultrarrápida 1-toque (perro/gato, etapa, sexo, condición, indicadores).
   - [ ] Retroceso mediante chip superior cambiando especie de `Gato` a `Perro`, validando que respuestas exclusivas de gato se limpian automáticamente.
   - [ ] Al menos 5 avistamientos usando el botón de **Pin Manual** a distancia, verificando la línea discontinua GPS→pin y la advertencia si supera `maxSightingDistanceMeters`.
6. **Prueba de Cierre Abrupto (Process-Death):**
   - [ ] Con el recorrido `IN_PROGRESS`, deslizar la app para cerrarla de recientes o bloquear la pantalla 5 minutos.
   - [ ] Verificar que la notificación sigue viva o se restaura automáticamente sin cerrar la sesión (`START_STICKY`).
   - [ ] Reabrir la app, entrar a la pestaña **Activos**, retomar la sesión y comprobar que los ~50 avistamientos y todo el track siguen intactos en Room.
7. Tocar **Finalizar → Completar** aún en Modo Avión y comprobar que la sesión pasa a estado **Pendiente** en la pestaña **Listos**.

---

## 3. Reconexión y Validación Atómica en Servidor
1. Desactivar el Modo Avión (activar datos móviles o Wi-Fi).
2. Esperar a que `WorkManager` dispare la sincronización automática (o pulsar **Sincronizar** manualmente).
3. Verificar criterios de aceptación:
   - [ ] La sesión cambia a estado **Enviada** (`SYNCED`) en el móvil.
   - [ ] En el **Panel Web GIS**, los `50+` avistamientos y la ruta `LineString` aparecen exactamente sobre el sector de Altamira con el conteo completo (`0` pérdidas).
   - [ ] Repetir manualmente una segunda petición de sincronización con el mismo payload: el backend debe responder `status: "duplicate"` sin duplicar registros en `survey_sessions`, `track_points` ni `observations`.
   - [ ] Descargar **GeoJSON (QGIS)** y **Excel (`.xlsx`)** desde el Panel Web GIS y validar que los conteos coinciden 1 a 1 con el teléfono.
