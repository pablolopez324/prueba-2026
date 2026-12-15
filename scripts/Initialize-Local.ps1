$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$local = Join-Path $root '.local'
$secretsFile = Join-Path $local 'dev-secrets.json'
if (Test-Path -LiteralPath $secretsFile) {
    throw 'La configuracion local ya existe. Use scripts\Use-LocalEnvironment.ps1; no se sobrescriben llaves.'
}
New-Item -ItemType Directory -Path $local -Force | Out-Null

function New-RandomSecret {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([BitConverter]::ToString($bytes)).Replace('-', '').ToLowerInvariant()
}

$env:RCI_STORE_PASSWORD = New-RandomSecret
$settings = @{
    DB_PASSWORD = (New-RandomSecret)
    CURSOR_SECRET = (New-RandomSecret)
    RCI_API_KEY = (New-RandomSecret)
    RCI_STORE_PASSWORD = $env:RCI_STORE_PASSWORD
}

function Invoke-Keytool {
    param([string[]] $Arguments)
    & keytool @Arguments
    if ($LASTEXITCODE -ne 0) { throw 'No fue posible generar el material TLS local.' }
}

$server = Join-Path $local 'server.p12'
$client = Join-Path $local 'client.p12'
$serverCert = Join-Path $local 'server.cer'
$clientCert = Join-Path $local 'client.cer'
Invoke-Keytool @('-genkeypair', '-alias', 'rci-server', '-keyalg', 'RSA', '-keysize', '2048',
    '-validity', '30', '-dname', 'CN=localhost', '-ext', 'SAN=dns:localhost,ip:127.0.0.1',
    '-ext', 'EKU=serverAuth', '-storetype', 'PKCS12', '-keystore', $server,
    '-storepass:env', 'RCI_STORE_PASSWORD', '-noprompt')
Invoke-Keytool @('-genkeypair', '-alias', 'bank-client', '-keyalg', 'RSA', '-keysize', '2048',
    '-validity', '30', '-dname', 'CN=cordillera-local', '-ext', 'EKU=clientAuth',
    '-storetype', 'PKCS12', '-keystore', $client, '-storepass:env', 'RCI_STORE_PASSWORD', '-noprompt')
Invoke-Keytool @('-exportcert', '-rfc', '-alias', 'rci-server', '-keystore', $server,
    '-storepass:env', 'RCI_STORE_PASSWORD', '-file', $serverCert)
Invoke-Keytool @('-exportcert', '-rfc', '-alias', 'bank-client', '-keystore', $client,
    '-storepass:env', 'RCI_STORE_PASSWORD', '-file', $clientCert)
Invoke-Keytool @('-importcert', '-alias', 'rci-server', '-file', $serverCert, '-storetype', 'PKCS12',
    '-keystore', (Join-Path $local 'client-trust.p12'), '-storepass:env', 'RCI_STORE_PASSWORD', '-noprompt')
Invoke-Keytool @('-importcert', '-alias', 'bank-client', '-file', $clientCert, '-storetype', 'PKCS12',
    '-keystore', (Join-Path $local 'server-trust.p12'), '-storepass:env', 'RCI_STORE_PASSWORD', '-noprompt')

if ($env:OS -eq 'Windows_NT') {
    & icacls.exe $local /inheritance:r /grant:r "$($env:USERDOMAIN)\$($env:USERNAME):(OI)(CI)F" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'No se pudieron restringir los permisos de .local.' }
}
$settings | ConvertTo-Json | Set-Content -LiteralPath $secretsFile -Encoding UTF8
Write-Host 'Configuracion creada en .local (ignorada por Git). Certificados validos por 30 dias.'
