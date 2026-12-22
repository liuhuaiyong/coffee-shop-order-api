[CmdletBinding()]
param(
    [switch]$SkipTests,
    [string]$Maven = 'mvn'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    $mavenArgs = @('-B', '-ntp', 'clean', 'package')
    if ($SkipTests) {
        $mavenArgs += '-DskipTests'
    }
    & $Maven @mavenArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Maven build failed with exit code $LASTEXITCODE"
    }

    $dist = Join-Path $root 'dist'
    New-Item -ItemType Directory -Force -Path $dist | Out-Null
    $jar = Join-Path $root 'target\coffee-shop-backend.jar'
    Copy-Item -LiteralPath $jar -Destination (Join-Path $dist 'coffee-shop-backend.jar') -Force
    Write-Host "Built dist\coffee-shop-backend.jar"
}
finally {
    Pop-Location
}

