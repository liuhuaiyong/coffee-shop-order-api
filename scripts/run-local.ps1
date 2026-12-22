[CmdletBinding()]
param(
    [int]$Port = 8080,
    [string]$DatabasePath = '',
    [string]$Java = 'java'
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$jar = Join-Path $root 'dist\coffee-shop-backend.jar'
if (-not (Test-Path -LiteralPath $jar)) {
    throw "Missing $jar. Run scripts\build.ps1 first."
}

$javaArgs = @('-jar', $jar, "--server.port=$Port")
if ($DatabasePath) {
    $fullPath = [System.IO.Path]::GetFullPath($DatabasePath)
    $urlPath = $fullPath.Replace('\', '/')
    $url = "jdbc:h2:rwfile:$urlPath;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=15000;DB_CLOSE_ON_EXIT=FALSE"
    $javaArgs += "--spring.datasource.url=$url"
}

Push-Location $root
try {
    & $Java @javaArgs
    if ($LASTEXITCODE -ne 0) {
        exit $LASTEXITCODE
    }
}
finally {
    Pop-Location
}

