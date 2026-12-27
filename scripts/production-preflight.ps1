#Requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$EnvFile,
    [string[]]$ComposeOverride = @()
)

$ErrorActionPreference = 'Stop'
$composeFile = Join-Path (Split-Path -Parent $PSScriptRoot) 'docker-compose.yml'
$composeArgs = @('compose', '--env-file', (Resolve-Path -LiteralPath $EnvFile).Path, '-f', $composeFile)
foreach ($overrideFile in $ComposeOverride) {
    $composeArgs += @('-f', (Resolve-Path -LiteralPath $overrideFile).Path)
}

$docker = Get-Command docker -ErrorAction SilentlyContinue
if (-not $docker) {
    Write-Host 'FAIL: Docker Compose CLI is unavailable'
    exit 2
}

try {
    $configJson = & $docker.Source @composeArgs config --format json 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Invalid Compose configuration' }
    $services = ($configJson -join [Environment]::NewLine | ConvertFrom-Json).services
} catch {
    Write-Host 'FAIL: Compose configuration could not be rendered. Check Docker Compose and required variables.'
    exit 2
}

$script:Failures = 0
function Check([string]$Label, [bool]$Passed) {
    if ($Passed) {
        Write-Host "PASS: $Label"
    } else {
        Write-Host "FAIL: $Label"
        $script:Failures++
    }
}

function Has-Value([string]$Text) {
    return (-not [string]::IsNullOrWhiteSpace($Text) -and $Text -notmatch '^\s*<.*>\s*$')
}

function Test-PlaceholderHost([string]$HostName) {
    return $HostName -match '(?i)(^|\.)example(\.(com|org|net))?$|\.(example|invalid|test|localhost)$'
}

function Test-HttpsOrigin([string]$Text) {
    $uri = $null
    return [Uri]::TryCreate($Text.Trim(), [UriKind]::Absolute, [ref]$uri) -and
        $uri.Scheme -eq 'https' -and $uri.Host -notmatch '\*|^localhost$' -and -not $uri.IsLoopback -and
        -not (Test-PlaceholderHost $uri.Host) -and
        $uri.AbsolutePath -eq '/' -and -not ($uri.Query -or $uri.Fragment -or $uri.UserInfo)
}

$backend = $services.backend
$settings = $backend.environment
$database = $services.mysql
Check 'Backend uses the mysql profile' (([string]$settings.SPRING_PROFILES_ACTIVE -split ',') -contains 'mysql')
Check 'Dedicated MySQL account and distinct passwords' (
    (Has-Value $settings.MYSQL_USERNAME) -and $settings.MYSQL_USERNAME -ne 'root' -and
    $database.environment.MYSQL_USER -ceq $settings.MYSQL_USERNAME -and
    (Has-Value $settings.MYSQL_PASSWORD) -and (Has-Value $database.environment.MYSQL_ROOT_PASSWORD) -and
    $database.environment.MYSQL_PASSWORD -ceq $settings.MYSQL_PASSWORD -and
    $database.environment.MYSQL_ROOT_PASSWORD -cne $settings.MYSQL_PASSWORD
)
Check 'MySQL verifies the server identity' (
    $settings.MYSQL_SSL_MODE -eq 'VERIFY_IDENTITY' -and $settings.MYSQL_ALLOW_PUBLIC_KEY_RETRIEVAL -eq 'false'
)
Check 'Demo account and H2 console disabled' (
    $settings.DEMO_ACCOUNT -eq 'false' -and $settings.H2_CONSOLE_ENABLED -eq 'false'
)
Check 'Secure cookies and strict startup guard enabled' (
    $settings.COOKIE_SECURE -eq 'true' -and $settings.SECURITY_FAIL_ON_INSECURE -eq 'true'
)
$jwtReady = $false
try {
    $jwtReady = [Convert]::FromBase64String([string]$settings.JWT_SECRET).Length -ge 32
} catch {
    $jwtReady = $false
}
Check 'JWT key is configured' $jwtReady
$origins = [string]$settings.CORS_ALLOWED_ORIGINS -split ','
Check 'CORS allows only explicit HTTPS origins' (
    @($origins | Where-Object { -not (Test-HttpsOrigin $_) }).Count -eq 0
)
Check 'MySQL, Redis and backend have no published host ports' (
    -not ($database.ports -or $services.redis.ports -or $backend.ports)
)
Check 'Database storage is persistent' (
    @($database.volumes | Where-Object { $_.target -eq '/var/lib/mysql' -and $_.type -in @('volume', 'bind') }).Count -eq 1
)
$localMedia = @($backend.volumes | Where-Object { $_.target -eq '/app/data' -and $_.type -in @('volume', 'bind') })
$s3MediaReady = (Has-Value $settings.TRAVEL_PHOTOS_S3_BUCKET) -and
    (Has-Value $settings.TRAVEL_PHOTOS_S3_ACCESS_KEY) -and (Has-Value $settings.TRAVEL_PHOTOS_S3_SECRET_KEY)
Check 'Media storage is configured' (
    ($settings.PHOTOS_STORE -eq 'local' -and $localMedia.Count -eq 1) -or
    ($settings.PHOTOS_STORE -eq 's3' -and $s3MediaReady)
)
foreach ($name in @('mysql', 'redis', 'backend', 'web')) {
    $service = $services.$name
    Check "$name restarts automatically" ($service.restart -in @('unless-stopped', 'always'))
}
foreach ($provider in @(
    @{ Switch = 'LLM_ENABLED'; Key = 'LLM_API_KEY'; Quotas = @('LLM_DAILY_QUOTA') },
    @{ Switch = 'MCP_VARIFLIGHT_ENABLED'; Key = 'VARIFLIGHT_API_KEY'; Quotas = @('MCP_VARIFLIGHT_MAX_CALLS_PER_DAY') },
    @{ Switch = 'MCP_TAVILY_ENABLED'; Key = 'TAVILY_API_KEY'; Quotas = @('MCP_TAVILY_MAX_CALLS_PER_DAY') }
)) {
    if ($settings.($provider.Switch) -eq 'true') {
        Check "$($provider.Switch) has a configured credential" (Has-Value $settings.($provider.Key))
        foreach ($quota in $provider.Quotas) {
            [long]$limit = 0
            Check "$quota is positive" (([long]::TryParse([string]$settings.$quota, [ref]$limit)) -and $limit -gt 0)
        }
    }
}

if ($script:Failures -gt 0) { exit 1 }
exit 0
