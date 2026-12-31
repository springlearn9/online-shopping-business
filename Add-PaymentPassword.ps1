$ErrorActionPreference = 'Stop'

$envPath = Join-Path $PSScriptRoot '.env'
if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) {
    throw '.env is required. Copy .env.example to .env first.'
}

$content = [System.IO.File]::ReadAllText($envPath)
$matches = [regex]::Matches($content, '(?m)^[ \t]*PAYMENT_DB_PASSWORD[ \t]*=[ \t]*(.*?)[ \t]*$')
if ($matches.Count -gt 1) {
    throw '.env contains multiple PAYMENT_DB_PASSWORD entries; resolve them manually.'
}
if ($matches.Count -eq 1 -and -not [string]::IsNullOrWhiteSpace($matches[0].Groups[1].Value)) {
    Write-Output 'PAYMENT_DB_PASSWORD is already set; no changes made.'
    return
}

$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
try {
    $random.GetBytes($bytes)
} finally {
    $random.Dispose()
}
$password = [System.BitConverter]::ToString($bytes).Replace('-', '')
[Array]::Clear($bytes, 0, $bytes.Length)

if ($matches.Count -eq 1) {
    $emptyEntry = [regex]::new('(?m)^([ \t]*PAYMENT_DB_PASSWORD[ \t]*=[ \t]*)[ \t]*(\r?)$')
    $content = $emptyEntry.Replace($content, ('$1' + $password + '$2'), 1)
} else {
    if ($content.Length -gt 0 -and -not $content.EndsWith("`n")) {
        $content += [Environment]::NewLine
    }
    $content += "PAYMENT_DB_PASSWORD=$password$([Environment]::NewLine)"
}

[System.IO.File]::WriteAllText($envPath, $content, (New-Object System.Text.UTF8Encoding($false)))
$password = $null
Write-Output 'Generated and saved PAYMENT_DB_PASSWORD in .env; value withheld.'
