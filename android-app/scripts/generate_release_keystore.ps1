param(
    [string]$KeystorePath = "",
    [string]$Alias = "dbacenso_altamira",
    [int]$ValidityDays = 9125,
    [string]$StorePassword = "",
    [string]$KeyPassword = "",
    [switch]$Force
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function New-RandomPassword([int]$Length = 32) {
    $alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%_-+"
    $bytes = New-Object byte[] $Length
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $chars = for ($i = 0; $i -lt $Length; $i++) {
        $alphabet[$bytes[$i] % $alphabet.Length]
    }
    return -join $chars
}

function Resolve-Keytool {
    $candidates = @()
    if ($env:JAVA_HOME) {
        $candidates += (Join-Path $env:JAVA_HOME "bin\keytool.exe")
    }
    $candidates += "C:\Program Files\Microsoft\jdk-21.0.11.10-hotspot\bin\keytool.exe"
    $cmd = Get-Command keytool.exe -ErrorAction SilentlyContinue
    if ($cmd) {
        $candidates += $cmd.Source
    }
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path $candidate)) {
            return $candidate
        }
    }
    throw "No se encontró keytool.exe. Configura JAVA_HOME apuntando a JDK 17/21."
}

$AndroidRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($KeystorePath)) {
    $KeystorePath = Join-Path $AndroidRoot "release-signing\dbacenso-release.jks"
}
elseif (-not [System.IO.Path]::IsPathRooted($KeystorePath)) {
    $KeystorePath = Join-Path $AndroidRoot $KeystorePath
}

$KeystorePropsPath = Join-Path $AndroidRoot "keystore.properties"
if ((Test-Path $KeystorePath) -and -not $Force) {
    throw "Ya existe un keystore en '$KeystorePath'. Usa -Force solo si deseas reemplazarlo (perderás compatibilidad de actualización con APKs previos)."
}

$KeystoreDir = Split-Path -Parent $KeystorePath
if (-not (Test-Path $KeystoreDir)) {
    New-Item -ItemType Directory -Path $KeystoreDir -Force | Out-Null
}
if ((Test-Path $KeystorePath) -and $Force) {
    Remove-Item $KeystorePath -Force
}

if ([string]::IsNullOrWhiteSpace($StorePassword)) {
    $StorePassword = New-RandomPassword 32
}
if ([string]::IsNullOrWhiteSpace($KeyPassword)) {
    $KeyPassword = $StorePassword
}

$Keytool = Resolve-Keytool
Write-Host "Generando keystore PKCS12 RSA-4096 en: $KeystorePath" -ForegroundColor Cyan

& $Keytool -genkeypair -v `
    -keystore $KeystorePath `
    -storetype PKCS12 `
    -keyalg RSA `
    -keysize 4096 `
    -sigalg SHA256withRSA `
    -validity $ValidityDays `
    -alias $Alias `
    -storepass $StorePassword `
    -keypass $KeyPassword `
    -dname "CN=DBA Censo Altamira, OU=Bienestar Animal, O=Municipio de Altamira, L=Altamira, ST=Tamaulipas, C=MX"

if ($LASTEXITCODE -ne 0) {
    throw "keytool falló al generar el keystore (código $LASTEXITCODE)."
}

$RelativeStorePath = $KeystorePath
if ($KeystorePath.StartsWith($AndroidRoot, [System.StringComparison]::OrdinalIgnoreCase)) {
    $RelativeStorePath = $KeystorePath.Substring($AndroidRoot.Length).TrimStart('\', '/')
}
$GradleStorePath = $RelativeStorePath -replace '\\', '/'

$PropsLines = @(
    "# Archivo generado localmente para firma release (NO versionar en Git)",
    "storeFile=$GradleStorePath",
    "storePassword=$StorePassword",
    "keyAlias=$Alias",
    "keyPassword=$KeyPassword"
)
Set-Content -Path $KeystorePropsPath -Value $PropsLines -Encoding UTF8

Write-Host "`nPropiedades guardadas en: $KeystorePropsPath" -ForegroundColor Green
Write-Host "IMPORTANTE: Respalda '$KeystorePath' y '$KeystorePropsPath' en un lugar seguro fuera del repositorio.`n" -ForegroundColor Yellow

& $Keytool -list -v -keystore $KeystorePath -storepass $StorePassword | Select-String -Pattern "Alias name:|Signature algorithm name:|SHA256:"
