param(
    [ValidateSet('bank', 'simulator')]
    [string] $Service = 'bank'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Use-LocalEnvironment.ps1')
$root = Split-Path $PSScriptRoot -Parent
$jar = Join-Path $root 'target\transferencias-0.1.0-SNAPSHOT.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    throw 'Compile primero con .\mvnw.cmd -DskipTests package.'
}
$runtimeJar = Join-Path $root ".local\$Service-runtime.jar"
Copy-Item -LiteralPath $jar -Destination $runtimeJar -Force
Push-Location $root
try {
    if ($Service -eq 'simulator') {
        & java -jar $runtimeJar '--spring.profiles.active=simulator'
    } else {
        & java -jar $runtimeJar
    }
    if ($LASTEXITCODE -ne 0) { throw "El proceso termino con codigo $LASTEXITCODE." }
} finally {
    Pop-Location
}
