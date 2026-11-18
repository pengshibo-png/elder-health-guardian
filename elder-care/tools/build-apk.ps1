# 一键构建探针 APK。所有工具链与缓存都在 D 盘。
# 用法：powershell -ExecutionPolicy Bypass -File tools\build-apk.ps1

$ErrorActionPreference = 'Stop'

$env:JAVA_HOME        = 'D:\software\jdk-17'
$env:GRADLE_USER_HOME = 'D:\software\gradle-home'
$env:ANDROID_HOME     = 'D:\Android\Sdk'
$env:ANDROID_SDK_ROOT = 'D:\Android\Sdk'

$probe = Join-Path $PSScriptRoot '..\probe'
Set-Location $probe

& 'D:\software\gradle-8.11.1\bin\gradle.bat' assembleDebug --no-daemon --console=plain
if ($LASTEXITCODE -ne 0) { throw "build failed ($LASTEXITCODE)" }

$apk = Join-Path $probe 'app\build\outputs\apk\debug\app-debug.apk'
Write-Host ""
Write-Host "APK: $apk"
Write-Host "大小: $([math]::Round((Get-Item $apk).Length/1MB,2)) MB"
Write-Host "安装: D:\Android\Sdk\platform-tools\adb.exe install -r `"$apk`""
