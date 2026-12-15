param(
    [ValidateRange(1024, 65535)]
    [int] $BankPort = 18080,
    [ValidateRange(1024, 65535)]
    [int] $RciPort = 18443
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jar = Join-Path $root 'target\transferencias-0.1.0-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar)) { throw 'Ejecute primero .\mvnw.cmd verify.' }
Get-Command java, node -ErrorAction Stop | Out-Null
if ($BankPort -eq $RciPort) { throw 'Banco y RCI requieren puertos diferentes.' }
foreach ($port in @($BankPort, $RciPort)) {
    $probe = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Loopback, $port)
    try { $probe.Start() } finally { $probe.Stop() }
}
. (Join-Path $PSScriptRoot 'Use-LocalEnvironment.ps1')
$directory = Join-Path $root ('.local\runtime-validation-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $directory | Out-Null
$env:RUNTIME_BANK_URL = "http://127.0.0.1:$BankPort"
$env:RUNTIME_RCI_URL = "https://localhost:$RciPort"
$env:RUNTIME_STATE = Join-Path $directory 'state.json'
$processes = New-Object 'System.Collections.Generic.List[System.Diagnostics.Process]'

function Start-VerifiedService {
    param([string] $Name, [int] $Port, [string[]] $Extra)
    $arguments = @('-Xmx256m', '-jar', "`"$jar`"", "--server.port=$Port",
        "--spring.r2dbc.url=r2dbc:h2:file:///./$Name;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=1500") + $Extra
    $process = Start-Process -FilePath 'java' -ArgumentList $arguments -WorkingDirectory $directory `
        -RedirectStandardOutput (Join-Path $directory "$Name.out.log") `
        -RedirectStandardError (Join-Path $directory "$Name.err.log") -PassThru
    $processes.Add($process)
    $deadline = [DateTime]::UtcNow.AddSeconds(60)
    while ([DateTime]::UtcNow -lt $deadline) {
        $process.Refresh()
        if ($process.HasExited) { throw "$Name termino antes de iniciar. Codigo: $($process.ExitCode)." }
        $log = Get-Content -LiteralPath (Join-Path $directory "$Name.out.log") -Raw
        if ($log -match 'Started BankApplication') {
            $tcp = New-Object System.Net.Sockets.TcpClient
            try { $tcp.Connect('127.0.0.1', $Port) } finally { $tcp.Dispose() }
            Write-Host "PASS inicio $Name, puerto $Port."
            return $process
        }
        Start-Sleep -Milliseconds 250
    }
    throw "Tiempo agotado iniciando $Name."
}

function Stop-OwnedServices {
    foreach ($process in $processes) {
        $process.Refresh()
        if (-not $process.HasExited) {
            Stop-Process -Id $process.Id -ErrorAction Stop
            if (-not $process.WaitForExit(10000)) { throw "No termino el proceso propio $($process.Id)." }
        }
    }
    $processes.Clear()
}

Push-Location $root
try {
    $null = Start-VerifiedService 'rci' $RciPort @('--spring.profiles.active=simulator')
    $null = Start-VerifiedService 'bank' $BankPort @("--rci.url=$env:RUNTIME_RCI_URL")
    $tests = Join-Path $PSScriptRoot 'runtime'
    & node --test --test-concurrency=1 (Join-Path $tests 'registration.test.cjs') `
        (Join-Path $tests 'settlement.test.cjs') (Join-Path $tests 'uncertainty.test.cjs')
    if ($LASTEXITCODE -ne 0) { throw "Pruebas de endpoints fallidas. Codigo: $LASTEXITCODE." }
    Stop-OwnedServices
    $null = Start-VerifiedService 'rci' $RciPort @('--spring.profiles.active=simulator')
    $null = Start-VerifiedService 'bank' $BankPort @("--rci.url=$env:RUNTIME_RCI_URL")
    & node --test (Join-Path $tests 'persistence.test.cjs')
    if ($LASTEXITCODE -ne 0) { throw "Prueba de reinicio fallida. Codigo: $LASTEXITCODE." }
    Write-Host 'PASS JAR, endpoints, RCI mTLS y persistencia tras reiniciar ambos procesos.'
} catch {
    foreach ($name in @('bank', 'rci')) {
        foreach ($kind in @('out', 'err')) {
            $log = Join-Path $directory "$name.$kind.log"
            if (Test-Path -LiteralPath $log) { Get-Content -LiteralPath $log -Tail 40 | Write-Host }
        }
    }
    throw
} finally {
    try {
        Stop-OwnedServices
        Remove-Item -LiteralPath $directory -Recurse -Force
    } finally {
        Pop-Location
    }
}
