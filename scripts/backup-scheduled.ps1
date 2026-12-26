#Requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$DbHost,
    [int]$Port = 3306,
    [Parameter(Mandatory = $true)]
    [string]$DbUser,
    [string]$Database = 'travel_agent',
    [Parameter(Mandatory = $true)]
    [string]$MediaSnapshotDir,
    [Parameter(Mandatory = $true)]
    [string]$StagingRoot,
    [Parameter(Mandatory = $true)]
    [string]$OffsiteRoot,
    [string]$MysqlBin = '',
    [string]$MysqldumpBin = ''
)

$ErrorActionPreference = 'Stop'
if ([string]::IsNullOrWhiteSpace($env:MYSQL_BACKUP_PASSWORD)) {
    throw 'Set MYSQL_BACKUP_PASSWORD in the scheduler environment.'
}

$media = (Resolve-Path -LiteralPath $MediaSnapshotDir).Path
$staging = (Resolve-Path -LiteralPath $StagingRoot).Path
$offsite = (Resolve-Path -LiteralPath $OffsiteRoot).Path
foreach ($rootPath in @($media, $staging, $offsite)) {
    if (-not (Test-Path -LiteralPath $rootPath -PathType Container)) { throw 'Backup roots must be directories.' }
}
function Test-SameOrBelow([string]$Path, [string]$Root) {
    $pathPrefix = $Path.TrimEnd('\', '/')
    $rootPrefix = $Root.TrimEnd('\', '/')
    return $pathPrefix.Equals($rootPrefix, [StringComparison]::OrdinalIgnoreCase) -or
        $pathPrefix.StartsWith($rootPrefix + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)
}
if ((Test-SameOrBelow $staging $offsite) -or (Test-SameOrBelow $offsite $staging) -or
    (Test-SameOrBelow $offsite $media) -or (Test-SameOrBelow $staging $media) -or
    (Test-SameOrBelow $media $offsite) -or (Test-SameOrBelow $media $staging)) {
    throw 'The media snapshot, staging directory and offsite destination must use separate, non-overlapping trees.'
}

$tar = (Get-Command tar -CommandType Application).Source
$captureStartedAt = [DateTime]::UtcNow
$id = 'travel-agent-' + $captureStartedAt.ToString('yyyyMMdd-HHmmss') + '-' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
$localBundle = Join-Path $staging $id
$pending = Join-Path $offsite ('.pending-' + $id)
$published = Join-Path $offsite $id
New-Item -ItemType Directory -Path $localBundle | Out-Null

try {
    $dumpArgs = @{
        DbHost = $DbHost; Port = $Port; DbUser = $DbUser; Database = $Database
        Password = $env:MYSQL_BACKUP_PASSWORD; OutDir = $localBundle
        MysqlBin = $MysqlBin; MysqldumpBin = $MysqldumpBin
    }
    & (Join-Path $PSScriptRoot 'backup-drill.ps1') @dumpArgs
    if ($LASTEXITCODE -ne 0) { throw 'MySQL dump failed.' }
    $dumps = @(Get-ChildItem -LiteralPath $localBundle -File -Filter '*.sql')
    if ($dumps.Count -ne 1) { throw 'Expected exactly one database dump.' }
    Rename-Item -LiteralPath $dumps[0].FullName -NewName 'database.sql'

    & $tar -cf (Join-Path $localBundle 'media.tar') -C $media .
    if ($LASTEXITCODE -ne 0) { throw 'Media archive failed.' }

    $files = foreach ($name in @('database.sql', 'media.tar')) {
        $path = Join-Path $localBundle $name
        [ordered]@{ name = $name; bytes = (Get-Item -LiteralPath $path).Length; sha256 = (Get-FileHash -LiteralPath $path).Hash }
    }
    $manifest = [ordered]@{
        formatVersion = 1
        captureStartedAt = $captureStartedAt.ToString('o')
        captureFinishedAt = [DateTime]::UtcNow.ToString('o')
        files = $files
    }
    $manifest | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $localBundle 'manifest.json') -Encoding UTF8

    New-Item -ItemType Directory -Path $pending | Out-Null
    foreach ($name in @('database.sql', 'media.tar', 'manifest.json')) {
        Copy-Item -LiteralPath (Join-Path $localBundle $name) -Destination $pending
    }
    & (Join-Path $PSScriptRoot 'backup-verify.ps1') -BundleDir $pending
    Rename-Item -LiteralPath $pending -NewName $id
    Write-Host "PASS: The verified backup is available at $published"
} catch {
    throw "Backup $id failed. No verified bundle was published. $($_.Exception.Message)"
}
