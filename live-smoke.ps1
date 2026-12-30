$ErrorActionPreference = 'Stop'
$envPath = Join-Path (Get-Location) '.env'
if (-not (Test-Path $envPath)) {
    throw '.env is required for the local live smoke test.'
}

$content = [System.IO.File]::ReadAllText($envPath)
$required = @(
    'POSTGRES_PASSWORD',
    'USER_DB_PASSWORD',
    'TOKEN_DB_PASSWORD',
    'PRODUCT_DB_PASSWORD',
    'INVENTORY_DB_PASSWORD',
    'CART_DB_PASSWORD',
    'INTERNAL_SERVICE_SECRET',
    'JWT_PRIVATE_KEY_LOCATION'
)
$missing = @()
foreach ($name in $required) {
    $match = [regex]::Match($content, "(?m)^\s*$([regex]::Escape($name))=(.*)$")
    if (-not $match.Success -or [string]::IsNullOrWhiteSpace($match.Groups[1].Value)) {
        $missing += $name
    }
}
if ($missing.Count -gt 0) {
    throw "Missing or empty required .env settings: $($missing -join ', ')"
}

$secretMatch = [regex]::Match($content, '(?m)^\s*INTERNAL_SERVICE_SECRET=(.*)$')
if ($secretMatch.Groups[1].Value.Trim().Length -lt 32) {
    throw 'INTERNAL_SERVICE_SECRET must contain at least 32 characters.'
}

$keyMatch = [regex]::Match($content, '(?m)^\s*JWT_PRIVATE_KEY_LOCATION=(.*)$')
$keyLocation = $keyMatch.Groups[1].Value.Trim().Trim('"').Trim("'")
$keyUri = [Uri]$keyLocation
$keyPath = if ($keyUri.IsFile) { $keyUri.LocalPath } else { $keyLocation }
if (-not (Test-Path $keyPath -PathType Leaf)) {
    throw 'JWT_PRIVATE_KEY_LOCATION does not point to an existing file.'
}

$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
$random.GetBytes($bytes)
$random.Dispose()
$newPassword = [System.BitConverter]::ToString($bytes).Replace('-', '')
if ($content -match '(?m)^\s*ORDER_DB_PASSWORD=.*$') {
    $content = [regex]::Replace($content, '(?m)^\s*ORDER_DB_PASSWORD=.*$', "ORDER_DB_PASSWORD=$newPassword")
} else {
    if (-not $content.EndsWith("`n")) {
        $content += "`r`n"
    }
    $content += "ORDER_DB_PASSWORD=$newPassword`r`n"
}
[System.IO.File]::WriteAllText($envPath, $content, (New-Object System.Text.UTF8Encoding($false)))

foreach ($line in ($content -split "`r?`n")) {
    if ($line -match '^\s*([A-Z][A-Z0-9_]*)=(.*)$') {
        $name = $matches[1]
        $value = $matches[2].Trim()
        if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or
                ($value.StartsWith("'") -and $value.EndsWith("'")))) {
            $value = $value.Substring(1, $value.Length - 2)
        }
        Set-Item "Env:$name" $value
    }
}

Write-Output 'Required local settings and JWT key are present.'
Write-Output 'ORDER_DB_PASSWORD generated and saved to ignored .env; value withheld.'
