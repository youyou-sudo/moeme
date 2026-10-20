#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Builds the moemo Android app and installs it on a connected physical device.

.DESCRIPTION
    Asks which device to use when more than one is plugged in, so a phone and a tablet
    (or an emulator) can stay attached at the same time. After installing it starts the
    app. adb is looked up through ANDROID_HOME / local.properties / PATH.

.EXAMPLE
    ./scripts/install_on_device.ps1
    Build the debug APK, ask which device, install it, and launch it.

.EXAMPLE
    ./scripts/install_on_device.ps1 -List
    Show the connected devices and exit.

.EXAMPLE
    ./scripts/install_on_device.ps1 -Device 2 -Variant release
    Install the release APK on the second listed device without prompting.

.EXAMPLE
    ./scripts/install_on_device.ps1 -NoBuild -x lint
    Reinstall the APK already on disk; unrecognised arguments are forwarded to Gradle.
#>
[CmdletBinding()]
param(
    # Serial, 1-based index from the listing, or any substring of the model name.
    [Alias("s")]
    [string]$Device,

    [ValidateSet("debug", "release")]
    [string]$Variant = "debug",

    # Skip the Gradle build and install whatever APK is already on disk.
    [switch]$NoBuild,

    # Don't start the app after installing.
    [switch]$NoLaunch,

    # Uninstall first. This wipes the app's local data (imported stickers!).
    [switch]$Uninstall,

    # Print the device list and exit.
    [switch]$List,

    # Anything after the known parameters is forwarded to Gradle.
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$GradleArgs
)

$ErrorActionPreference = "Stop"
# Keep native tools (adb/gradlew) from turning a non-zero exit into a terminating error;
# we check $LASTEXITCODE ourselves so we can print a useful hint.
if (Test-Path variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

$Root = Split-Path -Parent $PSScriptRoot
$AppId = "com.moemo.app"
$Launcher = "$AppId/.MainActivity"

function Write-Step($Message) { Write-Host "==> $Message" -ForegroundColor Cyan }
function Write-Note($Message) { Write-Host "    $Message" -ForegroundColor DarkGray }
function Write-Warn($Message) { Write-Host "!!  $Message" -ForegroundColor Yellow }

function Resolve-Adb {
    $candidates = @()
    foreach ($name in "ANDROID_HOME", "ANDROID_SDK_ROOT", "ANDROID_SDK") {
        $value = [Environment]::GetEnvironmentVariable($name)
        if ($value) { $candidates += (Join-Path $value "platform-tools/adb.exe") }
    }

    $localProps = Join-Path $Root "local.properties"
    if (Test-Path -LiteralPath $localProps) {
        $match = Select-String -LiteralPath $localProps -Pattern '^\s*sdk\.dir\s*=\s*(.+?)\s*$' |
            Select-Object -First 1
        if ($match) {
            # Java-properties escaping: "D\:\\sdk" -> "D:\sdk", "\\\\" -> "\".
            $sdk = $match.Matches[0].Groups[1].Value.Trim()
            $sdk = $sdk -replace '\\\\', '\'
            $sdk = $sdk -replace '\\:', ':'
            $candidates += (Join-Path $sdk "platform-tools/adb.exe")
        }
    }

    $onPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($onPath) { $candidates += $onPath.Source }

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }

    throw "adb not found. Install the Android SDK platform-tools, set ANDROID_HOME, or keep " +
          "local.properties (sdk.dir) in sync with your SDK."
}

function Get-AdbDevices($Adb) {
    $devices = @()
    $output = & $Adb devices -l 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "``adb devices -l`` failed:`n$($output -join "`n")"
    }

    foreach ($line in $output) {
        $line = "$line"
        if ($line -notmatch '\S' -or $line -match '^List of devices') { continue }

        $parts = @($line -split '\s+' | Where-Object { $_ })
        if ($parts.Count -lt 2) { continue }

        $props = @{}
        if ($parts.Count -gt 2) {
            foreach ($prop in $parts[2..($parts.Count - 1)]) {
                if ($prop -match '^([^:]+):(.*)$') { $props[$Matches[1]] = $Matches[2] }
            }
        }

        $model = if ($props.ContainsKey("model")) { $props["model"] -replace '_', ' ' } else { "unknown model" }
        $devices += [pscustomobject]@{
            Serial   = $parts[0]
            State    = $parts[1]
            Model    = $model
            Product  = if ($props.ContainsKey("product")) { $props["product"] } else { "" }
            Transport = if ($props.ContainsKey("transport_id")) { $props["transport_id"] } else { "" }
        }
    }

    return @($devices)
}

function Show-Devices($Devices) {
    $ready = @($Devices | Where-Object { $_.State -eq "device" })
    $other = @($Devices | Where-Object { $_.State -ne "device" })

    if ($ready.Count -eq 0) {
        Write-Host "No device ready for install." -ForegroundColor Yellow
    } else {
        Write-Host "Connected devices:" -ForegroundColor Yellow
        for ($i = 0; $i -lt $ready.Count; $i++) {
            $d = $ready[$i]
            Write-Host ("  [{0}] {1}  {2}" -f ($i + 1), $d.Model, $d.Serial)
        }
    }

    foreach ($d in $other) {
        Write-Warn "$($d.Serial) is `"$($d.State)`" - unlock the phone and accept the USB debugging prompt."
    }
}

function Select-Device($Devices, $Choice) {
    $ready = @($Devices | Where-Object { $_.State -eq "device" })

    if ($ready.Count -eq 0) {
        if ($Devices.Count -gt 0) {
            throw "No usable device: $(($Devices | ForEach-Object { "$($_.Serial)=$($_.State)" }) -join ', ')"
        }
        throw "No device connected. Plug in a phone with USB debugging on, then check ``adb devices``."
    }

    if ($Choice) {
        $index = 0
        if ([int]::TryParse($Choice, [ref]$index) -and $index -ge 1 -and $index -le $ready.Count) {
            return $ready[$index - 1]
        }

        $hit = @($ready | Where-Object {
            $_.Serial -eq $Choice -or $_.Serial -like "$Choice*" -or
            $_.Model -like "*$Choice*" -or $_.Product -eq $Choice
        })
        if ($hit.Count -eq 1) { return $hit[0] }
        if ($hit.Count -gt 1) {
            throw "`"$Choice`" matches $($hit.Count) devices ($($hit.Serial -join ', ')). Use the serial."
        }
        throw "No connected device matches `"$Choice`". Run with -List to see the options."
    }

    if ($ready.Count -eq 1) {
        Write-Note "Using the only connected device: $($ready[0].Model) ($($ready[0].Serial))"
        return $ready[0]
    }

    Show-Devices $Devices
    while ($true) {
        $answer = Read-Host "Which device? [1-$($ready.Count), serial, model, or q to quit]"
        $answer = "$answer".Trim()
        if ($answer -eq "q" -or $answer -eq "Q") { exit 1 }
        if (-not $answer) { continue }
        try {
            return Select-Device $Devices $answer
        } catch {
            Write-Warn $_.Exception.Message
        }
    }
}

function Invoke-Deploy {
    $Adb = Resolve-Adb
    $Devices = Get-AdbDevices $Adb

    if ($List) {
        Show-Devices $Devices
        return
    }

    $Target = Select-Device $Devices $Device
    $Apk = Join-Path $Root "app/build/outputs/apk/$Variant/app-$Variant.apk"

    if (-not $NoBuild) {
        $Task = if ($Variant -eq "release") { ":app:assembleRelease" } else { ":app:assembleDebug" }
        Write-Step "Building $Task"
        $gradlew = Join-Path $Root "gradlew.bat"
        if (-not (Test-Path -LiteralPath $gradlew)) { throw "gradlew.bat not found at $gradlew" }

        # ndk-build figures out HOST_OS from the OS env var. Android Studio and cmd.exe
        # always set it, but stripped-down launchers (CI agents, some terminals) don't,
        # which fails the build with "Unable to determine HOST_OS".
        $onWindows = ($PSVersionTable.PSEdition -eq "Desktop") -or $IsWindows
        if ($onWindows -and -not $env:OS) { $env:OS = "Windows_NT" }

        $timer = [Diagnostics.Stopwatch]::StartNew()
        Push-Location $Root
        try {
            & $gradlew $Task --console=plain @GradleArgs
            $gradleExit = $LASTEXITCODE
        } finally {
            Pop-Location
        }
        $timer.Stop()

        if ($gradleExit -ne 0) { throw "Gradle failed with exit code $gradleExit" }
        Write-Note "Built in $([math]::Round($timer.Elapsed.TotalSeconds, 1))s"
    }

    if (-not (Test-Path -LiteralPath $Apk)) {
        throw "No APK at $Apk. Build it first (drop -NoBuild) or use -Variant."
    }

    Write-Step "Installing $([IO.Path]::GetFileName($Apk)) on $($Target.Model) ($($Target.Serial))"

    if ($Uninstall) {
        Write-Warn "Uninstalling $AppId - this deletes the app's local database and imported stickers."
        & $Adb -s $Target.Serial uninstall $AppId | Out-Null
    }

    # -r: replace keeping data, -t: allow the testOnly flag AGP puts on debug builds,
    # -d: allow a lower versionCode than what is installed.
    $installOutput = & $Adb -s $Target.Serial install -r -t -d $Apk 2>&1
    $installExit = $LASTEXITCODE
    $installOutput | ForEach-Object { Write-Note "$_" }
    if ($installExit -ne 0 -or "$installOutput" -match "Failure") {
        if ("$installOutput" -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE") {
            throw "The installed app has a different signature. Re-run with -Uninstall (wipes app data)."
        }
        throw "adb install failed."
    }

    if (-not $NoLaunch) {
        & $Adb -s $Target.Serial shell am start -n $Launcher | Out-Null
        Write-Step "Launched $Launcher"
    }

    Write-Host "Done." -ForegroundColor Green
}

try {
    Invoke-Deploy
} catch {
    Write-Host "error: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
