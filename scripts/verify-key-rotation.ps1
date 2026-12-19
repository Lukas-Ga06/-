#requires -Version 5.1
<#
.SYNOPSIS
    Verify credentials after rotation: real S3 (OSS/MinIO/AWS) + real Embedding.

.DESCRIPTION
    Reads travel-agent-server/.env.local and never prints secret values
    (only SHA-256 fingerprints). Steps:
      1) scripts/s3-real-e2e.ps1  -> real upload / read-back / delete
      2) EmbeddingLiveTest       -> real provider active, no hash fallback
    Any step failure makes the script exit non-zero.

.PARAMETER EnvFile
    Env file to read. Default: <repo>/travel-agent-server/.env.local

.PARAMETER SkipS3
    Skip step 1.

.PARAMETER SkipEmbedding
    Skip step 2.

.PARAMETER CheckConfigOnly
    Only validate that required keys are present; do not call any external service.

.PARAMETER FullRag
    Also run RagEvaluationTest after EmbeddingLiveTest.

.NOTES
    Exit codes: 0 all pass; 1 verification failed; 2 config missing.
    ASCII only on purpose: Windows PowerShell 5.1 decodes BOM-less UTF-8 as ANSI.
#>
[CmdletBinding()]
param(
    [string]$EnvFile = '',
    [switch]$SkipS3,
    [switch]$SkipEmbedding,
    [switch]$CheckConfigOnly,
    [switch]$FullRag
)

$ErrorActionPreference = 'Stop'
$script:RepoRoot = Split-Path -Parent $PSScriptRoot
if (-not $EnvFile) { $EnvFile = Join-Path $script:RepoRoot 'travel-agent-server\.env.local' }

function Write-Step([string]$text) {
    Write-Host ''
    Write-Host ('== ' + $text) -ForegroundColor Cyan
}

function Write-Pass([string]$text) {
    Write-Host ('  PASS  ' + $text) -ForegroundColor Green
}

function Write-Fail([string]$text) {
    Write-Host ('  FAIL  ' + $text) -ForegroundColor Red
}

function Read-EnvValue([string]$path, [string]$key) {
    if (-not (Test-Path -LiteralPath $path)) { return $null }
    $pattern = '^\s*' + [regex]::Escape($key) + '\s*=\s*(.*)$'
    foreach ($line in [IO.File]::ReadAllLines($path)) {
        if ($line -match $pattern) {
            return ($matches[1].Trim().Trim('"').Trim("'"))
        }
    }
    return $null
}

function Get-Fingerprint([string]$value) {
    if (-not $value) { return '(empty)' }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $hash = $sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($value))
    }
    finally {
        $sha.Dispose()
    }
    return ([BitConverter]::ToString($hash)).Replace('-', '').Substring(0, 8)
}

function Require-Value([string]$name, [string]$value, [string]$secretKind) {
    if (-not $value -or -not $value.Trim()) {
        throw ('missing ' + $name + ' in ' + $EnvFile)
    }
    if ($secretKind -eq 'secret') {
        Write-Host ('  ' + $name + ' = set (len=' + $value.Length + ', fp=' + (Get-Fingerprint $value) + ')')
    }
    else {
        Write-Host ('  ' + $name + ' = ' + $value)
    }
}

# ---------------------------------------------------------------- config
Write-Step '0) Read and validate .env.local'
if (-not (Test-Path -LiteralPath $EnvFile)) {
    Write-Fail ('env file not found: ' + $EnvFile)
    exit 2
}

$s3Endpoint = Read-EnvValue $EnvFile 'S3_ENDPOINT'
$s3Bucket = Read-EnvValue $EnvFile 'S3_BUCKET'
$s3Ak = Read-EnvValue $EnvFile 'S3_ACCESS_KEY'
$s3Sk = Read-EnvValue $EnvFile 'S3_SECRET_KEY'
$s3Region = Read-EnvValue $EnvFile 'S3_REGION'
$embKey = Read-EnvValue $EnvFile 'EMBEDDING_API_KEY'
$embBase = Read-EnvValue $EnvFile 'EMBEDDING_BASE_URL'
$embModel = Read-EnvValue $EnvFile 'EMBEDDING_MODEL'

$missing = New-Object System.Collections.ArrayList
foreach ($pair in @(
        @('S3_BUCKET', $s3Bucket),
        @('S3_ACCESS_KEY', $s3Ak),
        @('S3_SECRET_KEY', $s3Sk),
        @('EMBEDDING_API_KEY', $embKey)
    )) {
    if (-not $pair[1] -or -not $pair[1].Trim()) { [void]$missing.Add($pair[0]) }
}
if ($missing.Count -gt 0) {
    Write-Fail ('missing required keys: ' + ($missing -join ', '))
    exit 2
}

Write-Host ('  env file = ' + $EnvFile)
Write-Host ('  S3_ENDPOINT = ' + $(if ($s3Endpoint) { $s3Endpoint } else { '(AWS default)' }))
Require-Value 'S3_BUCKET' $s3Bucket 'plain'
Require-Value 'S3_REGION' $(if ($s3Region) { $s3Region } else { 'us-east-1' }) 'plain'
Require-Value 'S3_ACCESS_KEY' $s3Ak 'secret'
Require-Value 'S3_SECRET_KEY' $s3Sk 'secret'
Require-Value 'EMBEDDING_API_KEY' $embKey 'secret'
Require-Value 'EMBEDDING_BASE_URL' $(if ($embBase) { $embBase } else { '(service default)' }) 'plain'
Require-Value 'EMBEDDING_MODEL' $(if ($embModel) { $embModel } else { '(service default)' }) 'plain'
Write-Pass 'required keys are present'

if ($CheckConfigOnly) {
    Write-Step 'config-only mode: no external calls'
    Write-Pass 'configuration check done'
    exit 0
}

$failures = New-Object System.Collections.ArrayList

# ---------------------------------------------------------------- S3
if (-not $SkipS3) {
    Write-Step '1) Real S3: upload -> read-back -> delete'
    $s3Script = Join-Path $script:RepoRoot 'scripts\s3-real-e2e.ps1'
    if (-not (Test-Path -LiteralPath $s3Script)) {
        Write-Fail ('script not found: ' + $s3Script)
        [void]$failures.Add('S3 script missing')
    }
    else {
        $env:S3_ENDPOINT = $s3Endpoint
        $env:S3_BUCKET = $s3Bucket
        $env:S3_ACCESS_KEY = $s3Ak
        $env:S3_SECRET_KEY = $s3Sk
        if ($s3Region) { $env:S3_REGION = $s3Region }
        $s3Args = @('-Endpoint', $s3Endpoint, '-Bucket', $s3Bucket)
        if ($s3Region) { $s3Args += @('-Region', $s3Region) }
        & powershell -NoProfile -ExecutionPolicy Bypass -File $s3Script @s3Args
        $s3Exit = $LASTEXITCODE

        $latest = Get-ChildItem -LiteralPath (Join-Path $script:RepoRoot '.evidence') -Directory -Filter 's3-real-*' -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        $isStub = $false
        if ($latest) {
            $summary = Join-Path $latest.FullName 'summary.md'
            if ((Test-Path -LiteralPath $summary) -and ((Get-Content -LiteralPath $summary -Raw) -match 'STUB-ONLY')) {
                $isStub = $true
            }
        }
        if ($s3Exit -eq 0 -and -not $isStub) {
            Write-Pass ('S3 verification passed' + $(if ($latest) { ' (evidence: ' + $latest.FullName + ')' } else { '' }))
        }
        elseif ($s3Exit -eq 0 -and $isStub) {
            Write-Fail 'S3 endpoint is localhost and result is STUB-ONLY; not a real endpoint verification'
            [void]$failures.Add('S3 STUB-ONLY')
        }
        else {
            Write-Fail ('S3 verification failed (exit=' + $s3Exit + ')')
            [void]$failures.Add('S3 failed')
        }
    }
}

# ---------------------------------------------------------------- Embedding
if (-not $SkipEmbedding) {
    Write-Step '2) Real Embedding: provider active, no hash fallback'
    $env:EMBEDDING_API_KEY = $embKey
    if ($embBase) { $env:EMBEDDING_BASE_URL = $embBase }
    if ($embModel) { $env:EMBEDDING_MODEL = $embModel }
    $env:EMBEDDING_LIVE = 'true'
    $env:EMBEDDING_LIVE_PROVIDER = 'openai'
    $env:EMBEDDING_PROVIDER = 'openai'

    $tests = 'EmbeddingLiveTest'
    if ($FullRag) { $tests = 'EmbeddingLiveTest,RagEvaluationTest' }
    $mvnArgs = '-B -Dtest=' + $tests + ' -DfailIfNoTests=false test'
    $lock = Join-Path $script:RepoRoot '.tools\mvn-lock.ps1'
    if (Test-Path -LiteralPath $lock) {
        & powershell -NoProfile -ExecutionPolicy Bypass -File $lock -Args $mvnArgs
    }
    else {
        Push-Location (Join-Path $script:RepoRoot 'travel-agent-server')
        try { & mvn @($mvnArgs -split '\s+') }
        finally { Pop-Location }
    }
    $embExit = $LASTEXITCODE
    if ($embExit -eq 0) {
        Write-Pass 'Embedding verification passed'
    }
    else {
        Write-Fail ('Embedding verification failed (exit=' + $embExit + ')')
        [void]$failures.Add('Embedding failed')
    }
}

# ---------------------------------------------------------------- summary
Write-Step 'Summary'
if ($failures.Count -eq 0) {
    Write-Pass 'all requested checks passed'
    exit 0
}
Write-Fail ('failed: ' + ($failures -join '; '))
exit 1
