param(
    [string]$ApiUrl = "https://censo.altamira.gob.mx",
    [string]$VersionName = "1.0.0",
    [int]$VersionCode = 1,
    [switch]$SkipTests
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$CleanApiUrl = $ApiUrl.Trim().TrimEnd('/')
if (-not $CleanApiUrl.StartsWith("https://")) {
    throw "La URL de producción debe usar HTTPS (ej. https://censo.altamira.gob.mx). Recibido: '$CleanApiUrl'"
}

if (-not $env:JAVA_HOME -or -not (Test-Path $env:JAVA_HOME)) {
    $DefaultJdk = "C:\Program Files\Microsoft\jdk-21.0.11.10-hotspot"
    if (Test-Path $DefaultJdk) {
        $env:JAVA_HOME = $DefaultJdk
    }
}

$AndroidRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$KeystorePropsPath = Join-Path $AndroidRoot "keystore.properties"
$HasEnvSigning = (-not [string]::IsNullOrWhiteSpace($env:DBACENSO_KEYSTORE_PATH)) -and
    (-not [string]::IsNullOrWhiteSpace($env:DBACENSO_KEYSTORE_PASSWORD)) -and
    (-not [string]::IsNullOrWhiteSpace($env:DBACENSO_KEY_ALIAS)) -and
    (-not [string]::IsNullOrWhiteSpace($env:DBACENSO_KEY_PASSWORD))

if (-not (Test-Path $KeystorePropsPath) -and -not $HasEnvSigning) {
    throw "No existe '$KeystorePropsPath' ni variables de entorno de firma. Ejecuta primero .\scripts\generate_release_keystore.ps1"
}

function Resolve-ApkSigner {
    $SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:LOCALAPPDATA) { Join-Path $env:LOCALAPPDATA "Android\Sdk" } else { "" }
    if ($SdkRoot) {
        $BuildToolsDir = Join-Path $SdkRoot "build-tools"
        if (Test-Path $BuildToolsDir) {
            $Candidates = Get-ChildItem $BuildToolsDir -Directory | Sort-Object Name -Descending
            foreach ($Dir in $Candidates) {
                $Tool = Join-Path $Dir.FullName "apksigner.bat"
                if (Test-Path $Tool) {
                    return $Tool
                }
            }
        }
    }
    $Cmd = Get-Command apksigner.bat -ErrorAction SilentlyContinue
    if ($Cmd) {
        return $Cmd.Source
    }
    throw "No se encontró apksigner.bat en Android SDK build-tools."
}

Push-Location $AndroidRoot
try {
    $GradleArgs = @()
    if (-not $SkipTests) {
        $GradleArgs += "testDebugUnitTest"
    }
    $GradleArgs += @(
        "assembleRelease",
        "-PapiUrl=$CleanApiUrl",
        "-PversionName=$VersionName",
        "-PversionCode=$VersionCode",
        "--no-daemon"
    )

    Write-Host "Compilando APK Release firmado (R8 activo, API=$CleanApiUrl, v$VersionName [$VersionCode])..." -ForegroundColor Cyan
    & .\gradlew.bat @GradleArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle falló con código $LASTEXITCODE."
    }

    $BuiltApk = Join-Path $AndroidRoot "app\build\outputs\apk\release\app-release.apk"
    if (-not (Test-Path $BuiltApk)) {
        throw "No se encontró el APK generado en '$BuiltApk' (¿falta configuración de firma en build.gradle.kts?)."
    }

    $ApkSigner = Resolve-ApkSigner
    Write-Host "`nVerificando firma criptográfica con apksigner..." -ForegroundColor Cyan
    & $ApkSigner verify --verbose --print-certs $BuiltApk
    if ($LASTEXITCODE -ne 0) {
        throw "La verificación de firma apksigner falló (código $LASTEXITCODE)."
    }

    $DistDir = Join-Path $AndroidRoot "release-dist"
    if (-not (Test-Path $DistDir)) {
        New-Item -ItemType Directory -Path $DistDir -Force | Out-Null
    }
    $SafeVersion = ($VersionName -replace '[^A-Za-z0-9._-]', '_')
    $OutApkName = "dbacenso-altamira-v$SafeVersion-c$VersionCode-release.apk"
    $OutApkPath = Join-Path $DistDir $OutApkName
    Copy-Item -Path $BuiltApk -Destination $OutApkPath -Force

    $HashObj = Get-FileHash -Path $OutApkPath -Algorithm SHA256
    $Sha256Line = "$($HashObj.Hash.ToLowerInvariant())  $OutApkName"
    $Sha256Path = "$OutApkPath.sha256"
    Set-Content -Path $Sha256Path -Value $Sha256Line -Encoding ASCII

    $SizeMb = [Math]::Round((Get-Item $OutApkPath).Length / 1MB, 2)
    Write-Host "`nAPK Release listo para distribución:" -ForegroundColor Green
    Write-Host "  Archivo : $OutApkPath ($SizeMb MB)"
    Write-Host "  SHA-256 : $($HashObj.Hash.ToLowerInvariant())"
    Write-Host "  Checksum: $Sha256Path"
    Write-Host "  Backend : $CleanApiUrl`n"
}
finally {
    Pop-Location
}
