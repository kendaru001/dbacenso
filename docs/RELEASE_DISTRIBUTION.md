# Guía de Firma Release y Distribución a Brigadas — DBA Censo Altamira

Esta guía documenta la compilación segura del APK `release` (R8 activado, HTTPS obligatorio sin excepciones cleartext) y su instalación en teléfonos de campo.

---

## 1. Generación única del Keystore de Firma (`JKS / PKCS12`)

Ejecuta una sola vez desde `android-app/`:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\generate_release_keystore.ps1
```

Esto crea:
- `android-app/release-signing/dbacenso-release.jks` (llave RSA-4096 / SHA256withRSA, vigencia 25 años).
- `android-app/keystore.properties` (ignorado por `.gitignore`).

> **Importante:** Respalda `dbacenso-release.jks` y `keystore.properties` en un gestor de secretos o bóveda externa institucional. Si pierdes el keystore, no podrás actualizar la app sobre instalaciones existentes sin desinstalar primero.

---

## 2. Compilación del APK Release Firmado

Desde `android-app/` (reemplaza el dominio por tu servidor HTTPS real con TLS activo):

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\build_release_apk.ps1 `
  -ApiUrl "https://censo.altamira.gob.mx" `
  -VersionName "1.0.0" `
  -VersionCode 1
```

El script realiza:
1. Ejecución completa de pruebas unitarias (`testDebugUnitTest`).
2. Compilación `assembleRelease` con **R8 (`isMinifyEnabled = true`, `isShrinkResources = true`)** usando `app/proguard-rules.pro`.
3. Endurecimiento de red: `app/src/main/res/xml/network_security_config.xml` bloquea `cleartextTrafficPermitted="false"` globalmente (las excepciones `127.0.0.1`/`10.0.2.2` existen únicamente en `src/debug/res/xml/network_security_config.xml`), y `ServerUrlValidator` rechaza cualquier URL `http://` en builds `release`.
4. Verificación criptográfica con `apksigner verify --verbose --print-certs`.
5. Generación del entregable firmado y su checksum en:
   - `android-app/release-dist/dbacenso-altamira-v<VersionName>-c<VersionCode>-release.apk`
   - `android-app/release-dist/dbacenso-altamira-v<VersionName>-c<VersionCode>-release.apk.sha256`

---

## 3. Distribución e Instalación en Teléfonos de Brigada

### Opción A: Cable USB con ADB (preparación masiva en oficina)
```powershell
adb install -r android-app\release-dist\dbacenso-altamira-v1.0.0-c1-release.apk
```

### Opción B: Archivo directo (Google Drive / Portal interno / WhatsApp)
1. Comparte el `.apk` y verifica su integridad contra el archivo `.sha256`.
2. En el teléfono del brigadista, abre el archivo `.apk` y habilita **Instalar apps desconocidas** para el navegador o gestor de archivos usado.

---

## 4. Configuración Obligatoria del Teléfono Antes de Salir a Campo

Para evitar que el sistema operativo detenga el rastreo GPS (`LocationTrackingService`) con la pantalla apagada:

1. **Ubicación:** Seleccionar **Permitir todo el tiempo** y activar **Usar ubicación precisa**.
2. **Batería:**
   - **Xiaomi (MIUI / HyperOS / Redmi 14C):** Ajustes → Aplicaciones → **DBA Censo Altamira** → Ahorro de batería → **Sin restricciones** + activar **Inicio automático** si aplica.
   - **Samsung / Motorola:** Información de la app → Batería → **No restringido** / **Sin restricciones**.
3. **Notificaciones:** Permitir notificaciones para mantener visible el servicio en primer plano (`foregroundServiceType="location"`).

---

## 5. Emisión y Vinculación con Códigos QR

1. En el Panel Web GIS, abre **Brigadistas y QR** → **Nuevo Código QR**.
2. Selecciona **Cantidad QRs (lote)** (de `1` a `30`) para emitir credenciales individuales o de toda una brigada de golpe.
3. Imprime la credencial individual o la **Hoja de QRs Activos (Imprimir)**.
4. El brigadista abre **DBA Censo Altamira**, toca **Escanear QR de Brigadista**, escribe su nombre completo y queda vinculado offline-first con la URL HTTPS preconfigurada.
