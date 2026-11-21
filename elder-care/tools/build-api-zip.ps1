# Build CloudBase deployment package api.zip (includes node_modules)
# Note: keep script strings ASCII-safe so Windows PowerShell 5.1 (GBK default without UTF-8 BOM) never misparses quotes.
$ErrorActionPreference = 'Stop'
$api = Join-Path $PSScriptRoot '..\backend\cloudfunctions\api'
$dist = Join-Path $PSScriptRoot '..\backend\dist'
Push-Location $api
try {
    if (-not (Test-Path 'node_modules\@cloudbase\node-sdk')) {
        npm install --no-audit --no-fund --registry=https://registry.npmmirror.com
    }
    node --test test/
    if ($LASTEXITCODE -ne 0) { throw 'Backend tests failed; aborting zip build.' }
    New-Item -ItemType Directory -Force -Path $dist | Out-Null
    $zip = Join-Path $dist 'api.zip'
    if (Test-Path $zip) { Remove-Item $zip -Force }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::CreateFromDirectory($api, $zip, [System.IO.Compression.CompressionLevel]::Optimal, $false)
    $sizeMb = '{0:N1}' -f ((Get-Item $zip).Length / 1MB)
    Write-Host "built: $zip ($sizeMb MB)"
} finally {
    Pop-Location
}
