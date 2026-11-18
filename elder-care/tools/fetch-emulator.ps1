# Manually fetch Android emulator + API34 x86_64 system image from Tencent mirror.
# sdkmanager stalls on dl.google.com in this network, so we fetch and unpack ourselves.
# Log: D:\software\_downloads\emu-manual.log

$ErrorActionPreference = 'Stop'
$Log = 'D:\software\_downloads\emu-manual.log'
function Log([string]$m) { Add-Content -Path $Log -Value ('[{0}] {1}' -f (Get-Date -Format 'HH:mm:ss'), $m) -Encoding UTF8 }

$mirror = 'https://mirrors.cloud.tencent.com/AndroidSDK'
$dl     = 'D:\software\_downloads'
$sdk    = 'D:\Android\Sdk'
$tmp    = Join-Path $dl '_emu_unzip'

Log '=== start ==='

$emuZip = Join-Path $dl 'emulator-windows_x64.zip'
if (-not (Test-Path (Join-Path $sdk 'emulator\emulator.exe'))) {
    Log "GET $mirror/emulator-windows_x64-16740729.zip"
    & curl.exe -L --fail --retry 2 -o $emuZip "$mirror/emulator-windows_x64-16740729.zip"
    if ($LASTEXITCODE -ne 0) { throw 'emulator download failed' }
    Log "  size=$([math]::Round((Get-Item $emuZip).Length/1MB,1))MB"
    if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    & tar.exe -xf $emuZip -C $tmp
    Log '  unzipped'
    if (Test-Path (Join-Path $sdk 'emulator')) { Remove-Item (Join-Path $sdk 'emulator') -Recurse -Force }
    Move-Item (Join-Path $tmp 'emulator') (Join-Path $sdk 'emulator')
    Log "  emulator installed: $(Test-Path (Join-Path $sdk 'emulator\emulator.exe'))"
}

$imgZip = Join-Path $dl 'x86_64-34_r14.zip'
$imgDir = Join-Path $sdk 'system-images\android-34\google_apis\x86_64'
if (-not (Test-Path (Join-Path $imgDir 'source.properties'))) {
    Log "GET $mirror/sys-img/google_apis/x86_64-34_r14.zip"
    & curl.exe -L --fail --retry 2 -o $imgZip "$mirror/sys-img/google_apis/x86_64-34_r14.zip"
    if ($LASTEXITCODE -ne 0) { throw 'system image download failed' }
    Log "  size=$([math]::Round((Get-Item $imgZip).Length/1MB,1))MB"
    if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $tmp | Out-Null
    & tar.exe -xf $imgZip -C $tmp
    Log '  unzipped'
    New-Item -ItemType Directory -Force -Path (Split-Path $imgDir) | Out-Null
    if (Test-Path $imgDir) { Remove-Item $imgDir -Recurse -Force }
    Move-Item (Join-Path $tmp 'x86_64') $imgDir
    Log "  image installed: $(Test-Path (Join-Path $imgDir 'source.properties'))"
}

Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue

# ---- create AVD ----
$env:JAVA_HOME = 'D:\software\jdk-17'
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:ANDROID_AVD_HOME = 'D:\Android\avd'
$env:ANDROID_EMULATOR_HOME = 'D:\Android\emulator-home'
New-Item -ItemType Directory -Force -Path 'D:\Android\avd', 'D:\Android\emulator-home' | Out-Null

if (-not (Test-Path 'D:\Android\avd\elder34.avd')) {
    Log '=== create AVD elder34 ==='
    $avd = Join-Path $sdk 'cmdline-tools\latest\bin\avdmanager.bat'
    $out = 'no' | & $avd create avd -n elder34 -k 'system-images;android-34;google_apis;x86_64' -d pixel_5 --force 2>&1
    $out | ForEach-Object { Log "  $_" }
}

Log "avd exists: $(Test-Path 'D:\Android\avd\elder34.avd')"
Log '=== done ==='
