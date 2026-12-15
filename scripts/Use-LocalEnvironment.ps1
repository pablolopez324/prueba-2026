$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$local = Join-Path $root '.local'
$file = Join-Path $local 'dev-secrets.json'
if (-not (Test-Path -LiteralPath $file)) {
    throw 'Ejecute primero scripts\Initialize-Local.ps1.'
}
$settings = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json
foreach ($property in $settings.PSObject.Properties) {
    [Environment]::SetEnvironmentVariable($property.Name, [string] $property.Value, 'Process')
}
$env:RCI_CLIENT_KEYSTORE = Join-Path $local 'client.p12'
$env:RCI_CLIENT_TRUSTSTORE = Join-Path $local 'client-trust.p12'
$env:RCI_SERVER_KEYSTORE = Join-Path $local 'server.p12'
$env:RCI_SERVER_TRUSTSTORE = Join-Path $local 'server-trust.p12'
