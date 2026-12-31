param(
    [switch]$OrderTestMode
)

$ErrorActionPreference = 'Stop'

$root = $PSScriptRoot
$envPath = Join-Path $root '.env'
if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) {
    throw '.env is required. Copy .env.example to .env and configure local values.'
}

foreach ($line in [System.IO.File]::ReadAllLines($envPath)) {
    if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*?)\s*$') {
        $name = $matches[1]
        $value = $matches[2]
        if ($value.Length -ge 2 -and
                (($value.StartsWith('"') -and $value.EndsWith('"')) -or
                ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        Set-Item -Path "Env:$name" -Value $value
    }
}

$requiredSettings = @(
    'POSTGRES_PASSWORD',
    'USER_DB_PASSWORD',
    'TOKEN_DB_PASSWORD',
    'PRODUCT_DB_PASSWORD',
    'INVENTORY_DB_PASSWORD',
    'CART_DB_PASSWORD',
    'ORDER_DB_PASSWORD',
    'PAYMENT_DB_PASSWORD',
    'INTERNAL_SERVICE_SECRET',
    'JWT_PRIVATE_KEY_LOCATION'
)
$missingSettings = @($requiredSettings | Where-Object {
    [string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($_))
})
if ($missingSettings.Count -gt 0) {
    throw "Missing or empty required .env settings: $($missingSettings -join ', ')"
}
if ($env:INTERNAL_SERVICE_SECRET.Length -lt 32) {
    throw 'INTERNAL_SERVICE_SECRET must contain at least 32 characters.'
}

$keyLocation = $env:JWT_PRIVATE_KEY_LOCATION.Trim().Trim('"').Trim("'")
$keyUri = $null
if ([Uri]::TryCreate($keyLocation, [UriKind]::Absolute, [ref]$keyUri) -and $keyUri.IsFile) {
    $keyPath = $keyUri.LocalPath
} else {
    $keyPath = $keyLocation
}
if (-not (Test-Path -LiteralPath $keyPath -PathType Leaf)) {
    throw 'JWT_PRIVATE_KEY_LOCATION does not point to an existing file.'
}

function Invoke-CheckedCommand {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [Parameter(Mandatory = $true)][string[]]$ArgumentList
    )
    & $FilePath @ArgumentList
    if ($LASTEXITCODE -ne 0) {
        throw "$FilePath failed with exit code $LASTEXITCODE."
    }
}

function ConvertTo-PowerShellLiteral {
    param([Parameter(Mandatory = $true)][string]$Value)
    "'" + $Value.Replace("'", "''") + "'"
}

function Write-ServiceFailure {
    param(
        [Parameter(Mandatory = $true)][string]$ServiceName,
        [Parameter(Mandatory = $true)][string]$ExitCodePath,
        [Parameter(Mandatory = $true)][string]$StdoutPath,
        [Parameter(Mandatory = $true)][string]$StderrPath
    )

    if (Test-Path -LiteralPath $ExitCodePath -PathType Leaf) {
        $exitCode = (Get-Content -LiteralPath $ExitCodePath -Raw).Trim()
        Write-Output "$ServiceName Java exit code: $exitCode"
    } else {
        Write-Output "$ServiceName Java exit code: unavailable"
    }

    foreach ($logPath in @($StdoutPath, $StderrPath)) {
        Write-Output "--- Last 30 lines of $logPath ---"
        if (Test-Path -LiteralPath $logPath -PathType Leaf) {
            Get-Content -LiteralPath $logPath -Tail 30 | ForEach-Object {
                $logLine = $_
                foreach ($settingName in $requiredSettings) {
                    if ($settingName -match '(?i)password|secret|token|key') {
                        $secretValue = [Environment]::GetEnvironmentVariable($settingName)
                        if (-not [string]::IsNullOrEmpty($secretValue)) {
                            $logLine = $logLine.Replace($secretValue, '[REDACTED]')
                        }
                    }
                }
                $logLine = $logLine -replace '(?i)(password|passwd|secret|token|api[_-]?key)\s*([=:])\s*("[^"]*"|''[^'']*''|[^,\s;]+)', '$1$2[REDACTED]'
                $logLine = $logLine -replace '(?i)(Bearer\s+)[A-Za-z0-9._~+/-]+=*', '$1[REDACTED]'
                $logLine = $logLine -replace '(?i)(://[^:/@\s]+:)[^@\s]+@', '$1[REDACTED]@'
                Write-Output $logLine
            }
        } else {
            Write-Output '[log file not found]'
        }
    }
}

Push-Location $root
try {
    Invoke-CheckedCommand -FilePath 'docker' -ArgumentList @('compose', 'up', '-d', '--wait', 'postgres', 'redis')
    foreach ($dbInitService in @('product-db-init', 'inventory-db-init', 'cart-db-init', 'order-db-init', 'payment-db-init')) {
        Invoke-CheckedCommand -FilePath 'docker' -ArgumentList @('compose', '--profile', 'db-init', 'run', '--rm', $dbInitService)
    }

    Invoke-CheckedCommand -FilePath 'mvn' -ArgumentList @('-DskipTests', 'package')

    $logsPath = Join-Path $root 'logs'
    $pidPath = Join-Path $logsPath 'pids'
    New-Item -ItemType Directory -Force -Path $logsPath, $pidPath | Out-Null

    $services = @(
        @{ Name = 'discovery'; Jar = 'discovery-server\target\discovery-server-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8761/actuator/health' },
        @{ Name = 'config'; Jar = 'config-server\target\config-server-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8888/actuator/health' },
        @{ Name = 'gateway'; Jar = 'api-gateway\target\api-gateway-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8080/actuator/health' },
        @{ Name = 'user'; Jar = 'user-service\target\user-service-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8081/actuator/health' },
        @{ Name = 'token'; Jar = 'token-service\target\token-service-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8082/actuator/health' },
        @{ Name = 'product'; Jar = 'product-service\target\product-service-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8083/actuator/health' },
        @{ Name = 'inventory'; Jar = 'inventory-service\target\inventory-service-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8084/actuator/health' },
        @{ Name = 'cart'; Jar = 'cart-service\target\cart-service-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8085/actuator/health' },
        @{ Name = 'order'; Jar = 'order-service\target\order-service-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8086/actuator/health' },
        @{ Name = 'payment'; Jar = 'payment-service\target\payment-service-0.0.1-SNAPSHOT.jar'; Health = 'http://localhost:8087/actuator/health' }
    )

    foreach ($service in $services) {
        $jarPath = Join-Path $root $service.Jar
        if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
            throw "Build did not produce the expected jar for $($service.Name)."
        }

        $stdoutPath = Join-Path $logsPath "$($service.Name).out.log"
        $stderrPath = Join-Path $logsPath "$($service.Name).err.log"
        $servicePidPath = Join-Path $pidPath "$($service.Name).pid"
        $exitCodePath = Join-Path $pidPath "$($service.Name).exitcode"
        $jarArgument = '.\' + $service.Jar
        $childCommand = @(
            "# local-stack-service:$($service.Name)"
            "Set-Location -LiteralPath $(ConvertTo-PowerShellLiteral $root)"
            "& java -Xms64m -Xmx192m -XX:+UseSerialGC -jar $(ConvertTo-PowerShellLiteral $jarArgument) 2>&1 | Tee-Object -FilePath $(ConvertTo-PowerShellLiteral $stdoutPath)"
            '$javaExitCode = $LASTEXITCODE'
            "Set-Content -LiteralPath $(ConvertTo-PowerShellLiteral $exitCodePath) -Value `$javaExitCode -NoNewline"
            'Write-Host "Java exited with code $javaExitCode."'
        ) -join "`r`n"
        $encodedCommand = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($childCommand))
        Remove-Item -LiteralPath $exitCodePath, $stdoutPath, $stderrPath -Force -ErrorAction SilentlyContinue
        Set-Content -LiteralPath $stderrPath -Value '' -NoNewline
        $previousReservationTtl = [Environment]::GetEnvironmentVariable('RESERVATION_TTL', 'Process')
        $previousExpiryInterval = [Environment]::GetEnvironmentVariable('RESERVATION_EXPIRY_CHECK_INTERVAL_MS', 'Process')
        if ($OrderTestMode -and $service.Name -eq 'inventory') {
            Set-Item -Path 'Env:RESERVATION_TTL' -Value 'PT20S'
            Set-Item -Path 'Env:RESERVATION_EXPIRY_CHECK_INTERVAL_MS' -Value '250'
            Write-Output 'Order test mode: inventory reservation expiry set to 20 seconds.'
        }
        try {
            $process = Start-Process -FilePath (Join-Path $PSHOME 'powershell.exe') `
                -ArgumentList @('-NoExit', '-EncodedCommand', $encodedCommand) `
                -WorkingDirectory $root -WindowStyle Minimized -PassThru
        } finally {
            if ($null -eq $previousReservationTtl) {
                Remove-Item -Path 'Env:RESERVATION_TTL' -ErrorAction SilentlyContinue
            } else {
                Set-Item -Path 'Env:RESERVATION_TTL' -Value $previousReservationTtl
            }
            if ($null -eq $previousExpiryInterval) {
                Remove-Item -Path 'Env:RESERVATION_EXPIRY_CHECK_INTERVAL_MS' -ErrorAction SilentlyContinue
            } else {
                Set-Item -Path 'Env:RESERVATION_EXPIRY_CHECK_INTERVAL_MS' -Value $previousExpiryInterval
            }
        }
        Set-Content -LiteralPath $servicePidPath -Value $process.Id -NoNewline
        Write-Output "Started $($service.Name) in minimized PowerShell window (PID $($process.Id)); waiting for health."

        $healthy = $false
        $healthDeadline = [DateTime]::UtcNow.AddMinutes(3)
        while ([DateTime]::UtcNow -lt $healthDeadline) {
            $remainingSeconds = [int][Math]::Floor(($healthDeadline - [DateTime]::UtcNow).TotalSeconds)
            if ($remainingSeconds -lt 1) {
                break
            }
            try {
                $health = Invoke-RestMethod -Uri $service.Health -TimeoutSec ([Math]::Min(3, $remainingSeconds))
                if ($health.status -eq 'UP') {
                    $healthy = $true
                    break
                }
            } catch {
            }
            $remainingMilliseconds = [int][Math]::Floor(($healthDeadline - [DateTime]::UtcNow).TotalMilliseconds)
            if ($remainingMilliseconds -gt 0) {
                Start-Sleep -Milliseconds ([Math]::Min(1000, $remainingMilliseconds))
            }
        }
        if (-not $healthy) {
            Write-ServiceFailure -ServiceName $service.Name -ExitCodePath $exitCodePath `
                -StdoutPath $stdoutPath -StderrPath $stderrPath
            throw "$($service.Name) did not become healthy within 3 minutes. See its PowerShell window."
        }
        Write-Output "$($service.Name) is healthy."
    }
} finally {
    Pop-Location
}
