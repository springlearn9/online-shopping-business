$ErrorActionPreference = 'Stop'

$root = $PSScriptRoot
$envPath = Join-Path $root '.env'
if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) {
    throw '.env is required.'
}

$roleByPasswordSetting = @{
    'POSTGRES_PASSWORD' = 'postgres'
    'USER_DB_PASSWORD' = 'user_service'
    'TOKEN_DB_PASSWORD' = 'token_service'
    'PRODUCT_DB_PASSWORD' = 'product_service'
    'INVENTORY_DB_PASSWORD' = 'inventory_service'
    'CART_DB_PASSWORD' = 'cart_service'
    'ORDER_DB_PASSWORD' = 'order_service'
    'PAYMENT_DB_PASSWORD' = 'payment_service'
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
    'INTERNAL_SERVICE_SECRET'
)

$originalLines = [System.IO.File]::ReadAllLines($envPath)
$settingLines = @{}
$secretSettings = @()
for ($lineIndex = 0; $lineIndex -lt $originalLines.Length; $lineIndex++) {
    $assignment = [regex]::Match(
        $originalLines[$lineIndex],
        '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*='
    )
    if (-not $assignment.Success) {
        continue
    }

    $settingName = $assignment.Groups[1].Value
    if ($settingName -notmatch '(?i)(password|passwd|secret)') {
        continue
    }
    if ($settingLines.ContainsKey($settingName)) {
        throw "Duplicate secret setting in .env: $settingName."
    }
    $settingLines[$settingName] = $lineIndex
    $secretSettings += $settingName
}

foreach ($settingName in $requiredSettings) {
    if (-not $settingLines.ContainsKey($settingName)) {
        throw "Required secret setting is missing from .env: $settingName."
    }
}
foreach ($settingName in $secretSettings) {
    if ($settingName -match '(?i)(password|passwd)' -and
            -not $roleByPasswordSetting.ContainsKey($settingName)) {
        throw "No PostgreSQL role mapping is defined for password setting: $settingName."
    }
}

function New-RandomSecret {
    $bytes = New-Object byte[] 48
    $generator = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $generator.GetBytes($bytes)
        [Convert]::ToBase64String($bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_')
    } finally {
        [Array]::Clear($bytes, 0, $bytes.Length)
        $generator.Dispose()
    }
}

function New-StagedLines {
    param(
        [Parameter(Mandatory = $true)][string[]]$Lines
    )

    $temporaryPath = Join-Path $root ('.env.rotate-' + [Guid]::NewGuid().ToString('N') + '.tmp')
    try {
        $encoding = [System.Text.UTF8Encoding]::new($false)
        [System.IO.File]::WriteAllLines($temporaryPath, $Lines, $encoding)
        return $temporaryPath
    } catch {
        if (Test-Path -LiteralPath $temporaryPath -PathType Leaf) {
            Remove-Item -LiteralPath $temporaryPath -Force -ErrorAction SilentlyContinue
        }
        throw 'Could not stage the .env update safely.'
    }
}

function Replace-StagedFile {
    param(
        [Parameter(Mandatory = $true)][string]$StagedPath,
        [Parameter(Mandatory = $true)][string]$DestinationPath
    )

    [System.IO.File]::Replace($StagedPath, $DestinationPath, [NullString]::Value)
}

function Remove-StagedFile {
    param([Parameter(Mandatory = $true)][string]$Path)

    if (Test-Path -LiteralPath $Path -PathType Leaf) {
        Remove-Item -LiteralPath $Path -Force
    }
}

function Invoke-ComposeChecked {
    param([Parameter(Mandatory = $true)][string[]]$ArgumentList)

    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $commandOutput = & docker compose @ArgumentList 2>&1
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousErrorActionPreference
    }
    if ($exitCode -ne 0) {
        throw "Docker Compose failed (exit code $exitCode)."
    }
}

function Invoke-PostgresSql {
    param([Parameter(Mandatory = $true)][string]$Sql)

    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $commandOutput = $Sql | & docker compose exec -T postgres psql `
            -X -v ON_ERROR_STOP=1 -U postgres -d postgres 2>&1
        $exitCode = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $previousErrorActionPreference
    }
    if ($exitCode -ne 0) {
        throw "PostgreSQL secret rotation failed (exit code $exitCode)."
    }
}

$secretValues = @{}
foreach ($settingName in $secretSettings) {
    $secretValues[$settingName] = New-RandomSecret
}

$updatedLines = [string[]]$originalLines.Clone()
foreach ($settingName in $secretSettings) {
    $lineIndex = $settingLines[$settingName]
    $prefix = [regex]::Match(
        $originalLines[$lineIndex],
        '^(\s*[A-Za-z_][A-Za-z0-9_]*\s*=\s*)'
    ).Groups[1].Value
    $updatedLines[$lineIndex] = $prefix + $secretValues[$settingName]
}

$sqlLines = @('\set ON_ERROR_STOP on', 'BEGIN;')
$passwordSettings = @($roleByPasswordSetting.Keys | Sort-Object)
for ($index = 0; $index -lt $passwordSettings.Count; $index++) {
    $settingName = $passwordSettings[$index]
    $variableName = 'secret_' + $index
    $sqlLines += "\set $variableName '$($secretValues[$settingName])'"
    $roleName = $roleByPasswordSetting[$settingName]
    $sqlLines += "ALTER ROLE $roleName WITH LOGIN PASSWORD :'$variableName';"
}
$sqlLines += 'COMMIT;'
$sql = $sqlLines -join "`n"

Push-Location $root
$updatedPath = $null
$rollbackPath = $null
$retainRollback = $false
try {
    Invoke-ComposeChecked -ArgumentList @('up', '-d', '--wait', 'postgres')
    Invoke-ComposeChecked -ArgumentList @('--profile', 'db-init', 'run', '--rm', 'payment-db-init')

    $updatedPath = New-StagedLines -Lines $updatedLines
    $rollbackPath = New-StagedLines -Lines $originalLines
    Replace-StagedFile -StagedPath $updatedPath -DestinationPath $envPath
    $updatedPath = $null

    try {
        Invoke-PostgresSql -Sql $sql
    } catch {
        try {
            Replace-StagedFile -StagedPath $rollbackPath -DestinationPath $envPath
            $rollbackPath = $null
        } catch {
            $retainRollback = $true
            throw 'PostgreSQL rotation failed and .env could not be restored; a recovery copy was retained as .env.rotate-*.tmp.'
        }
        throw 'PostgreSQL rotation failed; .env was restored and the database transaction was rolled back.'
    }
} finally {
    try {
        if ($null -ne $updatedPath) {
            Remove-StagedFile -Path $updatedPath
        }
        if ($null -ne $rollbackPath -and -not $retainRollback) {
            Remove-StagedFile -Path $rollbackPath
        }
    } finally {
        Pop-Location
    }
}

Write-Output 'Rotated PostgreSQL passwords and service secrets. Restart application services to load the new values.'
