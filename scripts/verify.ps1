[CmdletBinding()]
param(
    [string]$Maven = 'mvn',
    [string]$Java = 'java',
    [string]$Python = 'python',
    [int]$Port = 18081
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Push-Location $root
try {
    Write-Host 'Running unit and integration tests...'
    & $Maven '-B' '-ntp' 'test'
    if ($LASTEXITCODE -ne 0) {
        throw "Maven tests failed with exit code $LASTEXITCODE"
    }

    Write-Host 'Packaging the executable jar...'
    & (Join-Path $PSScriptRoot 'build.ps1') -Maven $Maven -SkipTests

    $scratch = Join-Path $root '.task_tmp\verify'
    if (Test-Path -LiteralPath $scratch) {
        Remove-Item -LiteralPath $scratch -Recurse -Force
    }
    New-Item -ItemType Directory -Force -Path $scratch | Out-Null
    $stdout = Join-Path $scratch 'server.out.log'
    $stderr = Join-Path $scratch 'server.err.log'
    $dbUrlPath = (Join-Path $scratch 'smoke').Replace('\', '/')
    $url = "jdbc:h2:rwfile:$dbUrlPath;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=15000;DB_CLOSE_ON_EXIT=FALSE"
    $jar = Join-Path $root 'dist\coffee-shop-backend.jar'
    $processArgs = @(
        '-jar',
        ('"{0}"' -f $jar),
        "--server.port=$Port",
        ('"--spring.datasource.url={0}"' -f $url)
    )
    $process = $null
    try {
        $process = Start-Process -FilePath $Java -ArgumentList $processArgs -PassThru -WindowStyle Hidden `
            -RedirectStandardOutput $stdout -RedirectStandardError $stderr
        $baseUrl = "http://127.0.0.1:$Port"
        $ready = $false
        for ($i = 0; $i -lt 60; $i++) {
            if ($process.HasExited) {
                throw "Server exited before becoming ready. See $stderr"
            }
            try {
                $health = Invoke-RestMethod -Uri "$baseUrl/healthz" -TimeoutSec 2
                if ($health.status -eq 'ok') {
                    $ready = $true
                    break
                }
            }
            catch {
                Start-Sleep -Milliseconds 500
            }
        }
        if (-not $ready) {
            throw "Server did not become ready at $baseUrl. See $stdout"
        }

        & $Python (Join-Path $PSScriptRoot 'smoke_test.py') '--base-url' $baseUrl
        if ($LASTEXITCODE -ne 0) {
            throw "Smoke test failed with exit code $LASTEXITCODE"
        }
        Write-Host 'Verification passed: tests, executable jar, and live HTTP smoke test.'
    }
    finally {
        if ($null -ne $process -and -not $process.HasExited) {
            Stop-Process -Id $process.Id -Force
            $process.WaitForExit()
        }
    }
}
finally {
    Pop-Location
}

