param(
    [string]$GatewayUrl = 'http://localhost:8080'
)

Add-Type -AssemblyName System.Net.Http

$ErrorActionPreference = 'Stop'
$GatewayUrl = $GatewayUrl.TrimEnd('/')
$OrderServiceUrl = 'http://localhost:8086'
$client = [System.Net.Http.HttpClient]::new()
$script:CustomerToken = $null
$script:OrderId = $null
$script:OrderKey = $null
$script:ProductId = $null
$script:ServiceCredential = $null
$testFailures = 0

function Invoke-Gateway {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Path,
        [string]$Token,
        [object]$Body,
        [string]$IdempotencyKey
    )
    $request = [System.Net.Http.HttpRequestMessage]::new(
        [System.Net.Http.HttpMethod]::new($Method),
        "$GatewayUrl$Path"
    )
    if ($Token) {
        $request.Headers.TryAddWithoutValidation('Authorization', "Bearer $Token") | Out-Null
    }
    if ($IdempotencyKey) {
        $request.Headers.TryAddWithoutValidation('Idempotency-Key', $IdempotencyKey) | Out-Null
    }
    if ($Method -in @('POST', 'PUT', 'PATCH') -and $null -ne $Body) {
        $request.Content = [System.Net.Http.StringContent]::new(
            $Body,
            [System.Text.Encoding]::UTF8,
            'application/json'
        )
    }
    $response = $null
    try {
        $response = $client.SendAsync($request).GetAwaiter().GetResult()
        $content = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        Start-Sleep -Milliseconds 125
        return @{
            Status = [int]$response.StatusCode
            Content = $content
        }
    } finally {
        if ($null -ne $response) {
            $response.Dispose()
        }
        $request.Dispose()
    }
}

function ConvertFrom-ResponseJson {
    param([Parameter(Mandatory = $true)]$Response)
    if ([string]::IsNullOrWhiteSpace($Response.Content)) {
        throw 'Response body was empty.'
    }
    return $Response.Content | ConvertFrom-Json
}

function Invoke-SetupRequest {
    param(
        [string]$Method,
        [string]$Path,
        [string]$Token,
        [object]$Body,
        [string]$IdempotencyKey
    )
    $response = Invoke-Gateway -Method $Method -Path $Path -Token $Token -Body $Body -IdempotencyKey $IdempotencyKey
    if ($response.Status -lt 200 -or $response.Status -ge 300) {
        throw "Setup request $Method $Path returned HTTP $($response.Status)."
    }
    return $response
}

function Read-ServiceCredential {
    $envPath = Join-Path $PSScriptRoot '.env'
    if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) {
        throw '.env is required to call the order-service payment callback.'
    }
    foreach ($line in [System.IO.File]::ReadAllLines($envPath)) {
        if ($line -match '^\s*INTERNAL_SERVICE_SECRET\s*=\s*(.*?)\s*$') {
            $credential = $matches[1]
            if ($credential.Length -ge 2 -and
                    (($credential.StartsWith('"') -and $credential.EndsWith('"')) -or
                    ($credential.StartsWith("'") -and $credential.EndsWith("'")))) {
                $credential = $credential.Substring(1, $credential.Length - 2)
            }
            if ([string]::IsNullOrWhiteSpace($credential)) {
                throw 'INTERNAL_SERVICE_SECRET is empty in .env.'
            }
            return $credential
        }
    }
    throw 'INTERNAL_SERVICE_SECRET is missing from .env.'
}

function Invoke-OrderPaymentCallback {
    param(
        [Parameter(Mandatory = $true)][string]$OrderId,
        [Parameter(Mandatory = $true)][ValidateSet('SUCCESS', 'FAILURE')][string]$Outcome
    )
    $request = [System.Net.Http.HttpRequestMessage]::new(
        [System.Net.Http.HttpMethod]::Post,
        "$OrderServiceUrl/internal/orders/$OrderId/payment-result"
    )
    $request.Headers.TryAddWithoutValidation(
        'X-Service-Credential',
        $script:ServiceCredential
    ) | Out-Null
    $request.Content = [System.Net.Http.StringContent]::new(
        (@{ eventId = [Guid]::NewGuid().ToString(); outcome = $Outcome } | ConvertTo-Json -Compress),
        [System.Text.Encoding]::UTF8,
        'application/json'
    )
    $response = $null
    try {
        $response = $client.SendAsync($request).GetAwaiter().GetResult()
        $content = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        return @{
            Status = [int]$response.StatusCode
            Content = $content
        }
    } finally {
        if ($null -ne $response) {
            $response.Dispose()
        }
        $request.Dispose()
    }
}

function New-TestOrder {
    param([Parameter(Mandatory = $true)][string]$IdempotencyKey)
    $response = Invoke-Gateway -Method 'POST' -Path '/api/orders' -Token $script:CustomerToken -IdempotencyKey $IdempotencyKey
    if ($response.Status -ne 201) {
        throw "Checkout returned HTTP $($response.Status)."
    }
    $order = ConvertFrom-ResponseJson $response
    if ($order.status -ne 'PENDING_PAYMENT') {
        throw "Expected PENDING_PAYMENT, got $($order.status)."
    }
    if ([string]::IsNullOrWhiteSpace($order.id)) {
        throw 'Checkout response did not contain an order ID.'
    }
    return $order
}

function Invoke-Scenario {
    param([string]$Name, [scriptblock]$Test)
    try {
        & $Test
        Write-Output "PASS: $Name"
    } catch {
        $script:testFailures++
        Write-Output "FAIL: $Name - $($_.Exception.Message)"
    }
}

try {
    $guid = [Guid]::NewGuid().ToString('N')
    $script:ServiceCredential = Read-ServiceCredential
    $email = "local-order-$guid@example.test"
    $otherEmail = "local-order-other-$guid@example.test"
    $password = "LocalTest-$guid!"
    $registerBody = @{
        email = $email
        password = $password
        firstName = 'Local'
        lastName = 'OrderTest'
    } | ConvertTo-Json -Compress
    $otherRegisterBody = @{
        email = $otherEmail
        password = $password
        firstName = 'Other'
        lastName = 'OrderTest'
    } | ConvertTo-Json -Compress

    Invoke-SetupRequest -Method 'POST' -Path '/api/users/register' -Body $registerBody | Out-Null
    Invoke-SetupRequest -Method 'POST' -Path '/api/users/register' -Body $otherRegisterBody | Out-Null

    $promoteSql = "INSERT INTO user_roles (user_id, role_id) SELECT u.id, r.id FROM users u, roles r WHERE u.email = '$email' AND r.name = 'ADMIN' ON CONFLICT DO NOTHING;"
    & docker compose --project-directory $PSScriptRoot exec -T postgres psql -U postgres -d user_service_db -v ON_ERROR_STOP=1 -c $promoteSql
    if ($LASTEXITCODE -ne 0) {
        throw "Could not grant the temporary test account ADMIN role (docker/psql exit code $LASTEXITCODE)."
    }

    $login = ConvertFrom-ResponseJson (Invoke-SetupRequest -Method 'POST' -Path '/api/tokens/login' -Body (@{ email = $email; password = $password } | ConvertTo-Json -Compress))
    $script:CustomerToken = $login.accessToken
    $otherLogin = ConvertFrom-ResponseJson (Invoke-SetupRequest -Method 'POST' -Path '/api/tokens/login' -Body (@{ email = $otherEmail; password = $password } | ConvertTo-Json -Compress))
    $otherToken = $otherLogin.accessToken
    if ([string]::IsNullOrWhiteSpace($script:CustomerToken) -or [string]::IsNullOrWhiteSpace($otherToken)) {
        throw 'Login did not return access tokens.'
    }

    $category = ConvertFrom-ResponseJson (Invoke-SetupRequest -Method 'POST' -Path '/api/products/categories' -Token $script:CustomerToken -Body (@{ name = "Order test $guid"; description = 'Temporary live-order test category' } | ConvertTo-Json -Compress))
    $product = ConvertFrom-ResponseJson (Invoke-SetupRequest -Method 'POST' -Path '/api/products' -Token $script:CustomerToken -Body (@{
        sku = "OT-$($guid.Substring(0, 20))"
        name = "Order test $guid"
        description = 'Temporary live-order test product'
        price = 1.25
        active = $true
        categoryId = $category.id
    } | ConvertTo-Json -Compress))
    $script:ProductId = $product.id
    Invoke-SetupRequest -Method 'POST' -Path "/api/inventory/$($product.id)/stock" -Token $script:CustomerToken -Body (@{ availableQuantity = 10 } | ConvertTo-Json -Compress) | Out-Null
    Invoke-SetupRequest -Method 'POST' -Path '/api/carts/items' -Token $script:CustomerToken -Body (@{ productId = $product.id; quantity = 1 } | ConvertTo-Json -Compress) | Out-Null

    Invoke-Scenario 'unauthenticated checkout is rejected' {
        $response = Invoke-Gateway -Method 'POST' -Path '/api/orders' -Body '{}'
        if ($response.Status -ne 401) { throw "Expected HTTP 401, got $($response.Status)." }
    }

    Invoke-Scenario 'checkout requires an idempotency key' {
        $response = Invoke-Gateway -Method 'POST' -Path '/api/orders' -Token $script:CustomerToken
        if ($response.Status -ne 400) { throw "Expected HTTP 400, got $($response.Status)." }
    }

    Invoke-Scenario 'checkout idempotency and user scoping' {
        $script:OrderKey = "order-test-$guid"
        $order = New-TestOrder -IdempotencyKey $script:OrderKey
        $script:OrderId = $order.id
        $response = Invoke-Gateway -Method 'POST' -Path '/api/orders' -Token $script:CustomerToken -IdempotencyKey $script:OrderKey
        if ($response.Status -ne 201) { throw "Expected HTTP 201, got $($response.Status)." }
        $replay = ConvertFrom-ResponseJson $response
        if ($replay.id -ne $script:OrderId) { throw 'Idempotent replay returned a different order ID.' }
        $response = Invoke-Gateway -Method 'GET' -Path '/api/orders' -Token $script:CustomerToken
        if ($response.Status -ne 200) { throw "Expected HTTP 200, got $($response.Status)." }
        $orders = ConvertFrom-ResponseJson $response
        if (@($orders | Where-Object { $_.id -eq $script:OrderId }).Count -ne 1) {
            throw 'The owner order list did not contain the created order.'
        }
        $response = Invoke-Gateway -Method 'GET' -Path "/api/orders/$script:OrderId" -Token $otherToken
        if ($response.Status -ne 404) { throw "Expected HTTP 404, got $($response.Status)." }
    }

    Invoke-Scenario 'payment success confirms the order through the internal API' {
        if ([string]::IsNullOrWhiteSpace($script:OrderId)) { throw 'Checkout prerequisite failed.' }
        $response = Invoke-OrderPaymentCallback -OrderId $script:OrderId -Outcome 'SUCCESS'
        if ($response.Status -ne 200) { throw "Internal order-service callback returned HTTP $($response.Status)." }
        $result = ConvertFrom-ResponseJson $response
        if ($result.status -ne 'CONFIRMED' -or $result.result -ne 'CONFIRMED' -or $result.refundRequired) {
            throw 'Payment success did not confirm the order.'
        }
    }

    Invoke-Scenario 'payment failure cancels the order through the internal API' {
        Invoke-SetupRequest -Method 'POST' -Path '/api/carts/items' -Token $script:CustomerToken -Body (@{
            productId = $script:ProductId
            quantity = 1
        } | ConvertTo-Json -Compress) | Out-Null
        $failureOrder = New-TestOrder -IdempotencyKey "order-failure-$guid"
        $response = Invoke-OrderPaymentCallback -OrderId $failureOrder.id -Outcome 'FAILURE'
        if ($response.Status -ne 200) { throw "Internal order-service callback returned HTTP $($response.Status)." }
        $result = ConvertFrom-ResponseJson $response
        if ($result.status -ne 'CANCELLED' -or $result.result -ne 'CANCELLED' -or $result.refundRequired) {
            throw 'Payment failure did not cancel the order and release its reservation.'
        }
    }

    Invoke-Scenario 'late success after inventory expiry requires a refund' {
        $expiryOrder = New-TestOrder -IdempotencyKey "order-expiry-$guid"
        $expiresAt = [DateTimeOffset]::Parse($expiryOrder.reservationExpiresAt)
        $remaining = $expiresAt - [DateTimeOffset]::UtcNow
        if ($remaining.TotalSeconds -gt 60) {
            throw 'Reservation expiry is longer than 60 seconds; restart with .\start-local.ps1 -OrderTestMode.'
        }
        $waitMilliseconds = [int][Math]::Ceiling(($remaining.TotalMilliseconds) + 1500)
        if ($waitMilliseconds -gt 0) {
            Start-Sleep -Milliseconds $waitMilliseconds
        }
        $response = Invoke-OrderPaymentCallback -OrderId $expiryOrder.id -Outcome 'SUCCESS'
        if ($response.Status -ne 200) { throw "Internal order-service callback returned HTTP $($response.Status)." }
        $result = ConvertFrom-ResponseJson $response
        if ($result.status -ne 'EXPIRED' -or $result.result -ne 'REFUND_REQUIRED' -or -not $result.refundRequired) {
            throw 'Late success after inventory expiry did not return REFUND_REQUIRED.'
        }
    }
} catch {
    $reason = $_.Exception.Message
    foreach ($scenario in @(
        'unauthenticated checkout is rejected',
        'checkout requires an idempotency key',
        'checkout idempotency and user scoping',
        'payment success confirms the order through the internal API',
        'payment failure cancels the order through the internal API',
        'late success after inventory expiry requires a refund'
    )) {
        Write-Output "FAIL: $scenario - setup failed: $reason"
    }
    $testFailures = 6
} finally {
    $client.Dispose()
}

if ($testFailures -gt 0) {
    exit 1
}
