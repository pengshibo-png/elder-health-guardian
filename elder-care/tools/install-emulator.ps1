# Install Android emulator + Android 14 (API 34) x86_64 system image, all under D:.
# Log: D:\software\_downloads\sdk-emu.log

$ErrorActionPreference = 'Stop'
$Log = 'D:\software\_downloads\sdk-emu.log'
function Log([string]$m) { Add-Content -Path $Log -Value ('[{0}] {1}' -f (Get-Date -Format 'HH:mm:ss'), $m) -Encoding UTF8 }

$env:JAVA_HOME = 'D:\software\jdk-17'
$env:ANDROID_HOME = 'D:\Android\Sdk'
$env:ANDROID_SDK_ROOT = 'D:\Android\Sdk'
$env:ANDROID_AVD_HOME = 'D:\Android\avd'
$env:ANDROID_EMULATOR_HOME = 'D:\Android\emulator-home'

New-Item -ItemType Directory -Force -Path 'D:\Android\avd', 'D:\Android\emulator-home' | Out-Null

$sm = 'D:\Android\Sdk\cmdline-tools\latest\bin\sdkmanager.bat'

Log '=== install emulator + system image ==='
$yes = & cmd.exe /c 'for /L %i in (1,1,80) do @echo y'
$out = $yes | & $sm --sdk_root='D:\Android\Sdk' 'emulator' 'system-images;android-34;google_apis;x86_64' 2>&1
$out | Select-Object -Last 40 | ForEach-Object { Log "  $_" }

Log '=== create AVD ==='
$avd = 'D:\Android\Sdk\cmdline-tools\latest\bin\avdmanager.bat'
$avdOut = 'no' | & $avd create avd -n elder34 -k 'system-images;android-34;google_apis;x86_64' -d pixel_5 --force 2>&1
$avdOut | ForEach-Object { Log "  $_" }

Log "emulator.exe exists: $(Test-Path 'D:\Android\Sdk\emulator\emulator.exe')"
Log "avd dir: $(Test-Path 'D:\Android\avd\elder34.avd')"
Log '=== done ==='
