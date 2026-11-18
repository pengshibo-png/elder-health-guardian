# 构建 CloudBase 部署包 api.zip
# 关键：必须包含 node_modules —— 云函数 ZIP 部署不会自动装依赖，
# 旧包(11KB)只有源码，上云后 require('@cloudbase/node-sdk') 直接崩。
$ErrorActionPreference = 'Stop'
$api = Join-Path $PSScriptRoot '..\backend\cloudfunctions\api'
$dist = Join-Path $PSScriptRoot '..\backend\dist'
Push-Location $api
try {
    if (-not (Test-Path 'node_modules\@cloudbase\node-sdk')) {
        npm install --no-audit --no-fund --registry=https://registry.npmmirror.com
    }
    # 打包前先跑测试，失败的代码不许上云
    node --test test/
    if ($LASTEXITCODE -ne 0) { throw '测试未通过，停止打包' }
    New-Item -ItemType Directory -Force -Path $dist | Out-Null
    $zip = Join-Path $dist 'api.zip'
    if (Test-Path $zip) { Remove-Item $zip -Force }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::CreateFromDirectory($api, $zip, [System.IO.Compression.CompressionLevel]::Optimal, $false)
    Write-Host "built: $zip ($('{0:N1}' -f ((Get-Item $zip).Length / 1MB)) MB)"
} finally { Pop-Location }
