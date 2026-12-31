$ErrorActionPreference = 'Stop'

$root = $PSScriptRoot
$pidPath = Join-Path $root 'logs\pids'
$services = @('discovery', 'config', 'gateway', 'user', 'token', 'product', 'inventory', 'cart', 'order', 'payment')

if (Test-Path -LiteralPath $pidPath -PathType Container) {
    foreach ($service in $services) {
        $servicePidPath = Join-Path $pidPath "$service.pid"
        if (-not (Test-Path -LiteralPath $servicePidPath -PathType Leaf)) {
            continue
        }

        $processIdText = (Get-Content -LiteralPath $servicePidPath -Raw).Trim()
        $processId = 0
        if ([int]::TryParse($processIdText, [ref]$processId)) {
            $process = Get-CimInstance Win32_Process -Filter "ProcessId = $processId" -ErrorAction SilentlyContinue
            $jarRelativePath = switch ($service) {
                'discovery' { 'discovery-server\target\discovery-server-0.0.1-SNAPSHOT.jar' }
                'config' { 'config-server\target\config-server-0.0.1-SNAPSHOT.jar' }
                'gateway' { 'api-gateway\target\api-gateway-0.0.1-SNAPSHOT.jar' }
                'user' { 'user-service\target\user-service-0.0.1-SNAPSHOT.jar' }
                'token' { 'token-service\target\token-service-0.0.1-SNAPSHOT.jar' }
                'product' { 'product-service\target\product-service-0.0.1-SNAPSHOT.jar' }
                'inventory' { 'inventory-service\target\inventory-service-0.0.1-SNAPSHOT.jar' }
                'cart' { 'cart-service\target\cart-service-0.0.1-SNAPSHOT.jar' }
                'order' { 'order-service\target\order-service-0.0.1-SNAPSHOT.jar' }
                'payment' { 'payment-service\target\payment-service-0.0.1-SNAPSHOT.jar' }
            }
            $expectedJar = Join-Path $root $jarRelativePath
            $stopped = $false
            if ($null -ne $process -and $process.Name -match '^powershell\.exe$' -and $process.CommandLine) {
                $encodedCommandMatch = [regex]::Match(
                    $process.CommandLine,
                    '(?i)(?:^|\s)-EncodedCommand\s+"?([A-Za-z0-9+/=]+)"?(?:\s|$)'
                )
                if ($encodedCommandMatch.Success) {
                    $childCommand = [Text.Encoding]::Unicode.GetString(
                        [Convert]::FromBase64String($encodedCommandMatch.Groups[1].Value)
                    )
                    $expectedJarArgument = '.\' + $jarRelativePath
                    if ($childCommand.Contains("# local-stack-service:$service") -and
                            $childCommand.Contains($expectedJarArgument)) {
                        $children = Get-CimInstance Win32_Process -Filter "ParentProcessId = $processId" -ErrorAction SilentlyContinue
                        foreach ($child in $children) {
                            if ($child.Name -match '^java(w)?\.exe$' -and $child.CommandLine -and
                                    $child.CommandLine.IndexOf($jarRelativePath, [StringComparison]::OrdinalIgnoreCase) -ge 0) {
                                Stop-Process -Id $child.ProcessId -Force -ErrorAction SilentlyContinue
                            }
                        }
                        Stop-Process -Id $processId -Force -ErrorAction SilentlyContinue
                        Write-Output "Stopped $service PowerShell window (PID $processId)."
                        $stopped = $true
                    }
                }
            } elseif ($null -ne $process -and $process.Name -match '^java(w)?\.exe$' -and
                    $process.CommandLine -and $process.CommandLine.Contains($expectedJar)) {
                Stop-Process -Id $processId -Force -ErrorAction SilentlyContinue
                Write-Output "Stopped legacy $service process (PID $processId)."
                $stopped = $true
            }
            if (-not $stopped -and $null -ne $process) {
                Write-Warning "PID $processId does not match the recorded $service launcher; leaving it running."
            }
        }
        Remove-Item -LiteralPath $servicePidPath -Force
        Remove-Item -LiteralPath (Join-Path $pidPath "$service.exitcode") -Force -ErrorAction SilentlyContinue
    }
}

& docker compose --project-directory $root stop postgres redis
if ($LASTEXITCODE -ne 0) {
    throw "docker compose stop failed with exit code $LASTEXITCODE."
}
Write-Output 'Stopped local application processes and postgres/redis containers; the database volume was retained.'
