<#
.SYNOPSIS
    Builds Spatial Mochi and deploys it to an online PICO emulator or connected headset.

.DESCRIPTION
    emulator-build-and-run.ps1 configures a session-scoped JDK 21, verifies Spatial Editor
    bundle and container size metadata, runs Gradle assembleDebug (and optional unit tests),
    and installs/launches com.sprixel.spatialpet on the target PICO device via pico-cli or adb.

.EXAMPLE
    .\emulator-build-and-run.bat -NoPause -WithTests
#>
[CmdletBinding()]
param(
    [switch]$WithTests,
    [switch]$NoPause,
    [string]$Device = ""
)

$ErrorActionPreference = "Stop"
$stopwatch = [System.Diagnostics.Stopwatch]::StartNew()

function Write-Step {
    param([string]$Message)
    Write-Host ""
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Write-Info {
    param([string]$Message)
    Write-Host $Message
}

function Write-WarnMessage {
    param([string]$Message)
    Write-Host $Message -ForegroundColor Yellow
}

function Write-Ok {
    param([string]$Message)
    Write-Host $Message -ForegroundColor Green
}

function Write-ErrMessage {
    param([string]$Message)
    Write-Host $Message -ForegroundColor Red
}

function Get-FileSha256Prefix {
    param(
        [string]$FilePath,
        [int]$Length = 8
    )

    $sha = [System.Security.Cryptography.SHA256]::Create()
    $stream = [System.IO.File]::OpenRead($FilePath)
    try {
        $hashBytes = $sha.ComputeHash($stream)
    } finally {
        $stream.Dispose()
        $sha.Dispose()
    }
    $hex = ([System.BitConverter]::ToString($hashBytes) -replace "-", "")
    return $hex.Substring(0, [Math]::Min($Length, $hex.Length))
}

function Format-VolumeSizeText {
    param(
        [long]$X,
        [long]$Y,
        [long]$Z,
        [string]$UnitType
    )

    if ($UnitType -eq "Meter") {
        $culture = [System.Globalization.CultureInfo]::InvariantCulture
        $mx = ([decimal]$X / 1250).ToString("0.####", $culture)
        $my = ([decimal]$Y / 1250).ToString("0.####", $culture)
        $mz = ([decimal]$Z / 1250).ToString("0.####", $culture)
        return "${mx}x${my}x${mz} meters (原始值: ${X}x${Y}x${Z} dp, unitType=Meter)"
    }

    if ($UnitType -eq "DevicePoint" -or $UnitType -eq "Dp") {
        return "${X}x${Y}x${Z} dp (unitType=$UnitType)"
    }

    return "${X}x${Y}x${Z} (unitType=$UnitType)"
}

function Resolve-AdbExecutable {
    param([string]$LocalPropertiesPath)

    if (Test-Path $LocalPropertiesPath) {
        $lines = Get-Content -Path $LocalPropertiesPath -Encoding UTF8
        foreach ($line in $lines) {
            if ($line -match '^\s*#') {
                continue
            }
            if ($line -match '^\s*sdk\.dir\s*=\s*(.+)$') {
                $rawSdkDir = $Matches[1].Trim()
                $sdkDir = [regex]::Replace($rawSdkDir, '\\(.)', '$1')
                $candidateAdb = Join-Path $sdkDir "platform-tools\adb.exe"
                if (Test-Path $candidateAdb) {
                    return $candidateAdb
                }
            }
        }
    }

    $adbFromPath = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($null -eq $adbFromPath) {
        $adbFromPath = Get-Command adb -ErrorAction SilentlyContinue
    }
    if ($null -ne $adbFromPath) {
        return $adbFromPath.Source
    }

    return $null
}

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$spatialAppDir = Join-Path $repoRoot "spatial-app"
$apkPath = Join-Path $spatialAppDir "app\build\outputs\apk\debug\app-debug.apk"
$localPropertiesPath = Join-Path $spatialAppDir "local.properties"
$packageName = "com.sprixel.spatialpet"
$launchActivity = ".platform.LaunchActivity"

# 步骤 1：自动配置会话级 JDK 21（不修改系统环境变量）
Write-Step "步骤 1/4：配置会话级 JDK 21"
$preferredJdk = "C:\Users\78158\AppData\Local\Programs\Android Studio\jbr"
$selectedJdk = $null

if (Test-Path (Join-Path $preferredJdk "bin\javac.exe")) {
    $selectedJdk = $preferredJdk
    $env:JAVA_HOME = $selectedJdk
    $env:PATH = "$(Join-Path $selectedJdk 'bin');$env:PATH"
    Write-Info "[JDK] 已配置会话级 JDK: $selectedJdk"
} elseif ((-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) -and (Test-Path (Join-Path $env:JAVA_HOME "bin\javac.exe"))) {
    $selectedJdk = $env:JAVA_HOME
    $jdkBin = Join-Path $selectedJdk "bin"
    if ($env:PATH -notlike "$jdkBin*") {
        $env:PATH = "$jdkBin;$env:PATH"
    }
    Write-Info "[JDK] 使用当前会话 JAVA_HOME: $selectedJdk"
} else {
    $javacCmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($null -ne $javacCmd) {
        $javacBinDir = Split-Path -Parent $javacCmd.Source
        $selectedJdk = Split-Path -Parent $javacBinDir
        $env:JAVA_HOME = $selectedJdk
        Write-Info "[JDK] 从 PATH 检测到 JDK，已设置会话级 JAVA_HOME: $selectedJdk"
    }
}

if ($null -eq $selectedJdk) {
    Write-ErrMessage "[错误] 未找到可用 JDK（已检查 '$preferredJdk'、JAVA_HOME 及 PATH）。请确认 Android Studio JBR 或 JDK 21 已安装。"
    exit 1
}

# 步骤 2：Spatial Editor 产物与容器尺寸预检
Write-Step "步骤 2/4：Spatial Editor 产物与容器尺寸预检"
$bundlePath = Join-Path $spatialAppDir "editor-scene\Build\editor-scene.bundle"
$usdaPath = Join-Path $spatialAppDir "editor-scene\Sources\Scenes\Default.usda"
$containerSettingsPath = Join-Path $spatialAppDir "editor-scene\UserSettings\EditorContainerSettings.json"
$snapshotPath = Join-Path $spatialAppDir "app\src\main\assets\scenes\editor-container-size.properties"

$bundleItem = $null
if (Test-Path $bundlePath) {
    $bundleItem = Get-Item $bundlePath
    $bundleSha8 = Get-FileSha256Prefix -FilePath $bundlePath -Length 8
    Write-Info "[Editor] editor-scene.bundle 修改时间: $($bundleItem.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss')) | SHA-256 前 8 位: $bundleSha8"
} else {
    Write-WarnMessage "[提醒] 未找到 editor-scene.bundle ($bundlePath)，请确认已在 Spatial Editor 中完成 Build/导出。"
}

if ((Test-Path $usdaPath) -and ($null -ne $bundleItem)) {
    $usdaItem = Get-Item $usdaPath
    if ($usdaItem.LastWriteTime -gt $bundleItem.LastWriteTime) {
        Write-WarnMessage "=================================================================="
        Write-WarnMessage "[提醒] Default.usda ($($usdaItem.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss'))) 比 editor-scene.bundle ($($bundleItem.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss'))) 更新！"
        Write-WarnMessage "[提醒] 请确认是否已在 Spatial Editor 中点击 Build / 导出最新 bundle（本次构建不会阻断）。"
        Write-WarnMessage "=================================================================="
    }
}

if (Test-Path $containerSettingsPath) {
    try {
        $settingsJson = Get-Content -Path $containerSettingsPath -Raw -Encoding UTF8 | ConvertFrom-Json
        $elements = $settingsJson.vectors.__elements
        $firstVolume = $null
        $defaultVolume = $null
        $entryVolume = $null

        foreach ($entry in $elements) {
            if ($entry.containerType -ne "Volume") {
                continue
            }
            if ($null -eq $firstVolume) {
                $firstVolume = $entry
            }
            if ($entry.scenePath) {
                $normalizedPath = ($entry.scenePath -replace '\\', '/')
                if ($normalizedPath -eq "Sources/Scenes/Default.usda") {
                    $entryVolume = $entry
                    break
                }
                if (($null -eq $defaultVolume) -and ($normalizedPath -eq "Default.usda" -or $normalizedPath -like "*/Default.usda")) {
                    $defaultVolume = $entry
                }
            }
        }

        $selectedVolume = $entryVolume
        if ($null -eq $selectedVolume) {
            $selectedVolume = $defaultVolume
        }
        if ($null -eq $selectedVolume) {
            $selectedVolume = $firstVolume
        }

        if (($null -ne $selectedVolume) -and ($null -ne $selectedVolume.volumeSize)) {
            $sizeText = Format-VolumeSizeText -X ([long]$selectedVolume.volumeSize.x) -Y ([long]$selectedVolume.volumeSize.y) -Z ([long]$selectedVolume.volumeSize.z) -UnitType ([string]$selectedVolume.unitType)
            Write-Info "[容器] 将同步 Default.usda Volume 容器尺寸: $sizeText"
        } else {
            Write-WarnMessage "[容器] EditorContainerSettings.json 中未找到有效 Volume 尺寸，Gradle 将使用缓存快照。"
        }
    } catch {
        Write-WarnMessage "[容器] 读取 EditorContainerSettings.json 失败 ($($_.Exception.Message))，Gradle 将使用缓存快照。"
    }
} else {
    Write-WarnMessage "[容器] 未找到 EditorContainerSettings.json，Gradle 将使用缓存快照: $snapshotPath"
    if (Test-Path $snapshotPath) {
        $snapProps = @{}
        foreach ($line in (Get-Content -Path $snapshotPath -Encoding UTF8)) {
            if ($line -match '^\s*([^#=]+?)\s*=\s*(.+?)\s*$') {
                $snapProps[$Matches[1]] = $Matches[2]
            }
        }
        if ($snapProps.ContainsKey("x") -and $snapProps.ContainsKey("y") -and $snapProps.ContainsKey("z") -and $snapProps.ContainsKey("unitType")) {
            $snapText = Format-VolumeSizeText -X ([long]$snapProps["x"]) -Y ([long]$snapProps["y"]) -Z ([long]$snapProps["z"]) -UnitType ([string]$snapProps["unitType"])
            Write-Info "[容器] 当前缓存快照尺寸: $snapText"
        }
    }
}

# 步骤 3：执行 Gradle 构建
Write-Step "步骤 3/4：执行 Gradle 构建"
$gradleTasks = @("assembleDebug")
if ($WithTests) {
    $gradleTasks = @("testDebugUnitTest", "assembleDebug")
}
Write-Info "[Gradle] 运行: .\gradlew.bat $($gradleTasks -join ' ')"

$gradleExitCode = 1
Push-Location $spatialAppDir
try {
    $prevErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & .\gradlew.bat @gradleTasks
    $gradleExitCode = $LASTEXITCODE
    $ErrorActionPreference = $prevErrorAction
} finally {
    Pop-Location
}

if ($gradleExitCode -ne 0) {
    Write-ErrMessage "[错误] Gradle 构建失败（退出码: $gradleExitCode）。"
    exit $gradleExitCode
}

if (-not (Test-Path $apkPath)) {
    Write-ErrMessage "[错误] Gradle 构建已返回成功，但未找到预期 APK: $apkPath"
    exit 1
}
Write-Ok "[Gradle] APK 构建完成: $apkPath"

# 步骤 4：自动检测在线设备/模拟器并热装启动
Write-Step "步骤 4/4：检测在线设备并热装启动"
$adbPath = Resolve-AdbExecutable -LocalPropertiesPath $localPropertiesPath
if ([string]::IsNullOrWhiteSpace($adbPath)) {
    Write-ErrMessage "[错误] 未找到 adb.exe（已检查 spatial-app\local.properties 的 sdk.dir 与 PATH）。"
    exit 1
}
Write-Info "[设备] 使用 adb: $adbPath"

$prevErrorAction = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$adbDevicesRaw = & $adbPath devices 2>&1
$adbDevicesExit = $LASTEXITCODE
$ErrorActionPreference = $prevErrorAction

if ($adbDevicesExit -ne 0) {
    Write-ErrMessage "[错误] 执行 adb devices 失败（退出码: $adbDevicesExit）。"
    exit $adbDevicesExit
}

$onlineDevices = @()
foreach ($line in $adbDevicesRaw) {
    $lineText = [string]$line
    if ($lineText -match '^\s*(\S+)\s+device\s*$') {
        $onlineDevices += $Matches[1]
    }
}

$targetDevice = $null
if (-not [string]::IsNullOrWhiteSpace($Device)) {
    if ($onlineDevices -notcontains $Device) {
        $listed = if ($onlineDevices.Count -gt 0) { $onlineDevices -join ", " } else { "无" }
        Write-ErrMessage "[错误] 指定的设备 '$Device' 不在线或状态非 device。当前在线设备: $listed"
        exit 1
    }
    $targetDevice = $Device
    Write-Info "[设备] 使用指定设备: $targetDevice"
} elseif ($onlineDevices.Count -eq 0) {
    $stopwatch.Stop()
    $elapsedText = $stopwatch.Elapsed.TotalSeconds.ToString("0.0", [System.Globalization.CultureInfo]::InvariantCulture)
    Write-WarnMessage "=================================================================="
    Write-WarnMessage "[提示] 未检测到在线设备或模拟器，已跳过安装与启动（构建成功，耗时 ${elapsedText}s）。"
    Write-WarnMessage "[提示] APK 路径: $apkPath"
    Write-WarnMessage "[提示] 请先双击 D:\Projects\PicoOS6\start-pico-emulator.bat 启动模拟器，或连接 PICO 头显后再运行本脚本。"
    Write-WarnMessage "=================================================================="
    exit 0
} elseif ($onlineDevices.Count -eq 1) {
    $targetDevice = $onlineDevices[0]
    Write-Info "[设备] 检测到 1 台在线设备: $targetDevice"
} else {
    Write-Info "[设备] 检测到多台在线设备: $($onlineDevices -join ', ')"
    if ($onlineDevices -contains "emulator-5554") {
        $targetDevice = "emulator-5554"
    } else {
        $targetDevice = $onlineDevices[0]
    }
    Write-Info "[设备] 自动选定目标设备: $targetDevice"
}

Write-Info "[安装] 停止旧进程: $packageName"
$prevErrorAction = $ErrorActionPreference
$ErrorActionPreference = "Continue"
& $adbPath -s $targetDevice shell am force-stop $packageName
$forceStopExit = $LASTEXITCODE
$ErrorActionPreference = $prevErrorAction
if ($forceStopExit -ne 0) {
    Write-ErrMessage "[错误] am force-stop 执行失败（退出码: $forceStopExit）。"
    exit $forceStopExit
}

$picoCliCmd = Get-Command pico-cli -ErrorAction SilentlyContinue
if ($null -ne $picoCliCmd) {
    Write-Info "[安装] 使用 pico-cli app install 安装 APK..."
    $prevErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $picoCliCmd.Source app install $apkPath --device $targetDevice --replace
    $installExit = $LASTEXITCODE
    $ErrorActionPreference = $prevErrorAction
} else {
    Write-Info "[安装] 使用 adb install -r 安装 APK..."
    $prevErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $adbPath -s $targetDevice install -r $apkPath
    $installExit = $LASTEXITCODE
    $ErrorActionPreference = $prevErrorAction
}

if ($installExit -ne 0) {
    Write-ErrMessage "[错误] APK 安装失败（退出码: $installExit）。"
    exit $installExit
}

if ($null -ne $picoCliCmd) {
    Write-Info "[启动] 使用 pico-cli app launch 启动应用..."
    $prevErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $picoCliCmd.Source app launch $packageName --activity $launchActivity --device $targetDevice
    $launchExit = $LASTEXITCODE
    $ErrorActionPreference = $prevErrorAction
} else {
    Write-Info "[启动] 使用 adb am start 启动应用..."
    $prevErrorAction = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    & $adbPath -s $targetDevice shell am start -n "$packageName/$launchActivity"
    $launchExit = $LASTEXITCODE
    $ErrorActionPreference = $prevErrorAction
}

if ($launchExit -ne 0) {
    Write-ErrMessage "[错误] 应用启动失败（退出码: $launchExit）。"
    exit $launchExit
}

Start-Sleep -Seconds 1
$prevErrorAction = $ErrorActionPreference
$ErrorActionPreference = "Continue"
$pidRaw = & $adbPath -s $targetDevice shell pidof $packageName 2>&1
$pidExit = $LASTEXITCODE
$ErrorActionPreference = $prevErrorAction
$appPid = (($pidRaw | Out-String).Trim())

$stopwatch.Stop()
$elapsedText = $stopwatch.Elapsed.TotalSeconds.ToString("0.0", [System.Globalization.CultureInfo]::InvariantCulture)

if ($pidExit -ne 0 -or [string]::IsNullOrWhiteSpace($appPid)) {
    Write-ErrMessage "[警告] 应用已启动，但等待 1 秒后未检测到存活进程 PID（请通过 logcat 排查）。"
    Write-ErrMessage "       目标设备: $targetDevice | APK: $apkPath | 总耗时: ${elapsedText}s"
    exit 1
}

Write-Ok "=================================================================="
Write-Ok "[完成] Spatial Mochi 构建并热装启动成功！"
Write-Ok "  APK 路径 : $apkPath"
Write-Ok "  目标设备 : $targetDevice"
Write-Ok "  进程 PID : $appPid"
Write-Ok "  总耗时   : ${elapsedText}s"
Write-Ok "=================================================================="
exit 0
