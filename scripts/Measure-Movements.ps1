param(
    [int] $Requests = 80,
    [string] $BaseUrl = 'http://127.0.0.1:8080',
    [string] $From = '2026-11-01',
    [string] $To = '2026-11-30',
    [ValidateSet('semilla', 'sinteticos-13-meses')]
    [string] $Dataset = 'semilla',
    [switch] $Traverse
)
$ErrorActionPreference = 'Stop'
if ($Requests -lt 20 -or $Requests -gt 90) {
    throw 'Use entre 20 y 90 solicitudes para no exceder el limite local por cliente.'
}
$headers = @{ 'X-Cliente-Documento' = 'NIT 900123456-7' }
$url = "$BaseUrl/v1/cuentas/20050000418/movimientos?desde=$From&hasta=$To&tamano=200"
for ($i = 0; $i -lt 5; $i++) {
    Invoke-WebRequest -UseBasicParsing -Uri $url -Headers $headers | Out-Null
}
$times = @()
for ($i = 0; $i -lt $Requests; $i++) {
    $watch = [System.Diagnostics.Stopwatch]::StartNew()
    $response = Invoke-WebRequest -UseBasicParsing -Uri $url -Headers $headers
    $watch.Stop()
    if ($response.StatusCode -ne 200) { throw 'La medicion recibio una respuesta no exitosa.' }
    $page = $response.Content | ConvertFrom-Json
    if ($null -eq $page.movimientos -or $page.movimientos.Count -gt 200) {
        throw 'La respuesta no respeta el contrato de movimientos.'
    }
    $times += $watch.Elapsed.TotalMilliseconds
    if ($Traverse) {
        if (-not $page.siguiente_cursor) { throw 'No hay suficientes paginas para la medicion de recorrido.' }
        $cursor = [Uri]::EscapeDataString($page.siguiente_cursor)
        $url = "$BaseUrl/v1/cuentas/20050000418/movimientos?cursor=$cursor"
    }
}
$sorted = @($times | Sort-Object)
$p95 = $sorted[[Math]::Ceiling($Requests * 0.95) - 1]
Write-Host ("Solicitudes={0}; p95_ms={1:N2}; max_ms={2:N2}; umbral_ms=300; datos={3}; recorrido={4}; concurrencia=1" -f
    $Requests, $p95, $sorted[-1], $Dataset, $Traverse.IsPresent)
if ($p95 -gt 300) { throw 'El p95 excede el presupuesto de rendimiento.' }
