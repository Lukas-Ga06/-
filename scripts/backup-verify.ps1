#Requires -Version 5.1
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$BundleDir
)

$ErrorActionPreference = 'Stop'
$bundle = (Resolve-Path -LiteralPath $BundleDir).Path
$manifestPath = Join-Path $bundle 'manifest.json'
$manifest = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
if ($manifest.formatVersion -ne 1 -or -not $manifest.captureStartedAt) {
    throw 'The backup manifest is missing its format version or capture time.'
}

$expected = @('database.sql', 'media.tar')
if (@($manifest.files).Count -ne $expected.Count) { throw 'The backup manifest has unexpected entries.' }
foreach ($name in $expected) {
    $entries = @($manifest.files | Where-Object { $_.name -ceq $name })
    if ($entries.Count -ne 1) { throw "The backup manifest needs one record for $name." }
    $entry = $entries[0]
    $filePath = Join-Path $bundle $name
    $file = Get-Item -LiteralPath $filePath
    if ($file.PSIsContainer -or $file.Length -le 0 -or $file.Length -ne $entry.bytes) {
        throw "Backup size check failed for $name."
    }
    if ((Get-FileHash -LiteralPath $filePath -Algorithm SHA256).Hash -ne $entry.sha256) {
        throw "Backup checksum check failed for $name."
    }
}

Write-Host "PASS: Backup files verified. Capture started at $($manifest.captureStartedAt)."
