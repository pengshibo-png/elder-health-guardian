# Android build toolchain bootstrap for this project.
# Everything goes to D: drive. Nothing is written to C: except user-level env vars.
# Log: D:\software\_downloads\setup.log

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$Root    = 'D:\software'
$DL      = Join-Path $Root '_downloads'
$SdkRoot = 'D:\Android\Sdk'
$JdkHome = Join-Path $Root 'jdk-17'
$GradleHome = Join-Path $Root 'gradle-8.9'
$LogFile = Join-Path $DL 'setup.log'

New-Item -ItemType Directory -Force -Path $DL | Out-Null

function Log([string]$msg) {
    $line = '[{0}] {1}' -f (Get-Date -Format 'HH:mm:ss'), $msg
    Add-Content -Path $LogFile -Value $line -Encoding UTF8
}

function Fetch([string]$url, [string]$out) {
    Log "GET $url"
    if (Test-Path $out) { Remove-Item $out -Force }
    & curl.exe -L --fail --retry 3 --connect-timeout 20 --max-time 1800 -o $out $url
    if ($LASTEXITCODE -ne 0) { throw "download failed ($LASTEXITCODE): $url" }
    $sizeMb = [math]::Round((Get-Item $out).Length / 1MB, 1)
    Log "  -> $out ($sizeMb MB)"
}

function Unzip([string]$zip, [string]$dest) {
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    & tar.exe -xf $zip -C $dest
    if ($LASTEXITCODE -ne 0) { throw "extract failed: $zip" }
}

Log '================ setup start ================'

# ---------- 1. JDK 17 ----------
if (Test-Path (Join-Path $JdkHome 'bin\java.exe')) {
    Log "JDK already present: $JdkHome"
} else {
    # 实测带宽：华为云 6.7 MB/s > TUNA 2.3 MB/s > 微软 CDN 0.36 MB/s，按速度排序
    $jdkCandidates = @(
        'https://mirrors.huaweicloud.com/openjdk/17.0.2/openjdk-17.0.2_windows-x64_bin.zip',
        'https://mirrors.tuna.tsinghua.edu.cn/Adoptium/17/jdk/x64/windows/OpenJDK17U-jdk_x64_windows_hotspot_17.0.21_9.zip',
        'https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse'
    )

    $zip = Join-Path $DL 'jdk17.zip'
    $got = $false
    foreach ($u in $jdkCandidates) {
        try {
            Log "JDK try: $u"
            Fetch $u $zip
            $got = $true
            break
        } catch {
            Log "  failed: $($_.Exception.Message)"
        }
    }
    if (-not $got) { throw 'all JDK sources failed' }
    $tmp = Join-Path $DL '_jdk_tmp'
    if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
    Unzip $zip $tmp
    $inner = Get-ChildItem $tmp -Directory | Select-Object -First 1
    if (-not $inner) { throw 'JDK archive layout unexpected' }
    if (Test-Path $JdkHome) { Remove-Item $JdkHome -Recurse -Force }
    Move-Item $inner.FullName $JdkHome
    Remove-Item $tmp -Recurse -Force
    Log "JDK installed: $JdkHome"

    $env:JAVA_HOME = $JdkHome
    $env:Path = (Join-Path $JdkHome 'bin') + ';' + $env:Path
    Log "JDK bin present: $(Test-Path (Join-Path $JdkHome 'bin\java.exe'))"
}

$env:JAVA_HOME = $JdkHome

# ---------- 2. Gradle 8.9 ----------
if (Test-Path (Join-Path $GradleHome 'bin\gradle.bat')) {
    Log "Gradle already present: $GradleHome"
} else {
    $zip = Join-Path $DL 'gradle-8.9-bin.zip'
    Fetch 'https://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip' $zip
    $tmp = Join-Path $DL '_gradle_tmp'
    if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
    Unzip $zip $tmp
    $inner = Get-ChildItem $tmp -Directory | Select-Object -First 1
    if (-not $inner) { throw 'Gradle archive layout unexpected' }
    if (Test-Path $GradleHome) { Remove-Item $GradleHome -Recurse -Force }
    Move-Item $inner.FullName $GradleHome
    Remove-Item $tmp -Recurse -Force
    Log "Gradle installed: $GradleHome"
}

# ---------- 3. Android cmdline-tools ----------
$sdkManager = Join-Path $SdkRoot 'cmdline-tools\latest\bin\sdkmanager.bat'
if (Test-Path $sdkManager) {
    Log "cmdline-tools already present"
} else {
    $candidates = @(13114758, 12700392, 11076708, 10406996)
    $cmdUrl = $null
    foreach ($v in $candidates) {
        $u = "https://dl.google.com/android/repository/commandlinetools-win-${v}_latest.zip"
        try {
            $r = Invoke-WebRequest -Uri $u -Method Head -UseBasicParsing -TimeoutSec 20
            if ($r.StatusCode -eq 200) { $cmdUrl = $u; Log "cmdline-tools version: $v"; break }
        } catch { }
    }
    if (-not $cmdUrl) { throw 'no reachable cmdline-tools archive' }

    $zip = Join-Path $DL 'cmdline-tools.zip'
    Fetch $cmdUrl $zip
    $tmp = Join-Path $DL '_cmd_tmp'
    if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
    Unzip $zip $tmp
    $inner = Get-ChildItem $tmp -Directory | Select-Object -First 1
    if (-not $inner) { throw 'cmdline-tools archive layout unexpected' }
    $dest = Join-Path $SdkRoot 'cmdline-tools\latest'
    if (Test-Path $dest) { Remove-Item $dest -Recurse -Force }
    New-Item -ItemType Directory -Force -Path (Split-Path $dest) | Out-Null
    Move-Item $inner.FullName $dest
    Remove-Item $tmp -Recurse -Force
    Log "cmdline-tools installed: $dest"
}

# ---------- 4. SDK packages ----------
Log 'accepting licenses'
$yesInput = & cmd.exe /c 'for /L %i in (1,1,30) do @echo y'
$yesInput | & $sdkManager --sdk_root=$SdkRoot --licenses 2>&1 | ForEach-Object { Log "  $_" }

Log 'installing platform-tools / platforms;android-35 / build-tools;35.0.0'
& $sdkManager --sdk_root=$SdkRoot 'platform-tools' 'platforms;android-35' 'build-tools;35.0.0' 2>&1 | ForEach-Object { Log "  $_" }

if (-not (Test-Path (Join-Path $SdkRoot 'platforms\android-35'))) { throw 'platforms;android-35 missing after install' }
if (-not (Test-Path (Join-Path $SdkRoot 'build-tools\35.0.0')))   { throw 'build-tools;35.0.0 missing after install' }

# ---------- 5. User env vars (no admin needed) ----------
$userPath = [Environment]::GetEnvironmentVariable('Path', 'User')
if (-not $userPath) { $userPath = '' }
$toAdd = @(
    (Join-Path $JdkHome 'bin'),
    (Join-Path $GradleHome 'bin'),
    (Join-Path $SdkRoot 'cmdline-tools\latest\bin'),
    (Join-Path $SdkRoot 'platform-tools')
)
$parts = $userPath -split ';' | Where-Object { $_ -ne '' }
foreach ($p in $toAdd) {
    if ($parts -notcontains $p) { $parts += $p }
}
[Environment]::SetEnvironmentVariable('Path', ($parts -join ';'), 'User')
[Environment]::SetEnvironmentVariable('JAVA_HOME', $JdkHome, 'User')
[Environment]::SetEnvironmentVariable('ANDROID_HOME', $SdkRoot, 'User')
[Environment]::SetEnvironmentVariable('ANDROID_SDK_ROOT', $SdkRoot, 'User')
Log 'user env vars written (JAVA_HOME / ANDROID_HOME / ANDROID_SDK_ROOT / Path)'

# ---------- 6. gradle wrapper for the probe project ----------
# 在空的临时目录里生成 wrapper，避免触发 AGP 依赖解析（那会拖很久且易失败）
$probe = 'd:\Users\psb\Desktop\手机软件\elder-care\probe'
$wrapperTmp = Join-Path $DL '_wrapper_tmp'
if (Test-Path $probe) {
    Log 'generating gradle wrapper in temp dir'
    if (Test-Path $wrapperTmp) { Remove-Item $wrapperTmp -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $wrapperTmp | Out-Null
    Push-Location $wrapperTmp
    try {
        & (Join-Path $GradleHome 'bin\gradle.bat') wrapper --gradle-version 8.9 --no-daemon 2>&1 | ForEach-Object { Log "  $_" }
    } finally {
        Pop-Location
    }
    if (Test-Path (Join-Path $wrapperTmp 'gradle\wrapper\gradle-wrapper.jar')) {
        Copy-Item (Join-Path $wrapperTmp 'gradle') $probe -Recurse -Force
        Copy-Item (Join-Path $wrapperTmp 'gradlew') $probe -Force
        Copy-Item (Join-Path $wrapperTmp 'gradlew.bat') $probe -Force
        Log "gradle wrapper copied to $probe"
    } else {
        Log 'WARN: wrapper jar not generated, will fall back to global gradle'
    }
    Remove-Item $wrapperTmp -Recurse -Force
}

Log '================ setup done ================'
