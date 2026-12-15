param([int] $Rows = 2000000)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Use-LocalEnvironment.ps1')
$root = Split-Path $PSScriptRoot -Parent
$classpathFile = Join-Path $root '.local\h2-classpath.txt'
Push-Location $root
try {
    & .\mvnw.cmd -q dependency:build-classpath '-DincludeArtifactIds=h2' "-Dmdep.outputFile=$classpathFile"
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo resolver el driver H2 de Maven.' }
    $classpath = (Get-Content -LiteralPath $classpathFile -Raw).Trim()
    & java '-Xmx512m' '--class-path' $classpath (Join-Path $PSScriptRoot 'SeedPerformance.java') $Rows
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo generar la base aislada de rendimiento.' }
} finally {
    Pop-Location
}
