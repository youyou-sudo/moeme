#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Builds the moemo Android app as a production (release) build and installs it on a device.

.DESCRIPTION
    Same flow as install_on_device.ps1 - build, choose a device, install, launch - but it
    builds the release variant instead of debug, which is the build actually worth judging
    performance on.

    A debug APK is *debuggable*: ART keeps the profiler attached, Compose keeps its
    composition inspector live, and the debug-only tooling artifacts ride along on the
    classpath. On a real phone that reads as jank, so "the app feels slow" measured on a
    debug install says little about the app you ship. The release variant is
    non-debuggable and drops that overhead, which is why it is the one to test on.

    After building, the APK is checked so a debug build can never pass for a production
    one: the manifest must not be debuggable, and the signing certificate is reported. The
    release build type currently reuses the debug keystore on purpose (see
    app/build.gradle.kts) so a release APK installs with -r straight over an existing debug
    install, keeping the imported stickers and local database. That is what you want when
    sideloading to your own phone; it is not the signature you would publish with.

.EXAMPLE
    ./scripts/install_production_on_device.ps1
    Build the release APK, ask which device, install it, and launch it.

.EXAMPLE
    ./scripts/install_production_on_device.ps1 -List
    Show the connected devices and exit.

.EXAMPLE
    ./scripts/install_production_on_device.ps1 -Device 2 -Aot
    Install on the second listed device and pre-compile the app (AOT) so the first launch
    is not spent JIT-warming every method you touch.

.EXAMPLE
    ./scripts/install_production_on_device.ps1 -DebugVariant
    Build and install the debug variant instead - the slow, janky one, for debugging only.

.EXAMPLE
    ./scripts/install_production_on_device.ps1 -NoBuild -SkipChecks -x lint
    Reinstall the APK already on disk; unrecognised arguments are forwarded to Gradle.
#>
[CmdletBinding()]
param(
    # Serial, 1-based index from the listing, or any substring of the model name.
    [Alias("s")]
    [string]$Device,

    # Build the debug variant instead. Expect jank; this is the escape hatch, not the point.
    [switch]$DebugVariant,

    # Skip the Gradle build and install whatever APK is already on disk.
    [switch]$NoBuild,

    # Don't start the app after installing.
    [switch]$NoLaunch,

    # Uninstall first. This wipes the app's local data (imported stickers!).
    [switch]$Uninstall,

    # Print the device list and exit.
    [switch]$List,

    # Ask the platform to AOT-compile the app right after install, so the first run is not
    # spent JIT-warming every method you touch. Best effort: some OEM builds refuse it.
    [switch]$Aot,

    # Don't verify that the APK really is a non-debuggable production build.
    [switch]$SkipChecks,

    # Anything after the known parameters is forwarded to Gradle.
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$GradleArgs
)

$ErrorActionPreference = "Stop"
# Keep native tools (adb/gradlew/aapt2) from turning a non-zero exit into a terminating
# error; we check $LASTEXITCODE ourselves so we can print a useful hint.
if (Test-Path variable:PSNativeCommandUseErrorActionPreference) {
    $PSNativeCommandUseErrorActionPreference = $false
}

$Root = Split-Path -Parent $PSScriptRoot
$AppId = "com.moemo.app"
$Launcher = "$AppId/.MainActivity"
$Variant = if ($DebugVariant) { "debug" } else { "release" }

function Write-Step($Message) { Write-Host "==> $Message" -ForegroundColor Cyan }
function Write-Note($Message) { Write-Host "    $Message" -ForegroundColor DarkGray }
function Write-Warn($Message) { Write-Host "!!  $Message" -ForegroundColor Yellow }

# The SDK root, from the same places Gradle itself looks. $null when none is configured.
function Get-SdkRoot {
    $candidates = @()
    foreach ($name in "ANDROID_HOME", "ANDROID_SDK_ROOT", "ANDROID_SDK") {
        $value = [Environment]::GetEnvironmentVariable($name)
        if ($value) { $candidates += $value }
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
            $candidates += $sdk
        }
    }

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }

    return $null
}

function Resolve-Adb($SdkRoot) {
    $candidates = @()
    if ($SdkRoot) { $candidates += (Join-Path $SdkRoot "platform-tools/adb.exe") }

    $onPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($onPath) { $candidates += $onPath.Source }

    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path -LiteralPath $candidate)) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }

    throw ('adb not found. Install the Android SDK platform-tools, set ANDROID_HOME, or keep ' +
           'local.properties (sdk.dir) in sync with your SDK.')
}

# build-tools holds aapt2 and apksigner. Take them from the newest installed version that
# actually ships the tool, so a half-unpacked preview in the folder cannot shadow it.
function Resolve-SdkTool($SdkRoot, $Relative) {
    if (-not $SdkRoot) { return $null }

    $buildTools = Join-Path $SdkRoot "build-tools"
    if (-not (Test-Path -LiteralPath $buildTools)) { return $null }

    return (Get-ChildItem -LiteralPath $buildTools -Directory -ErrorAction SilentlyContinue |
        Sort-Object { try { [version]$_.Name } catch { [version]"0.0" } } -Descending |
        ForEach-Object { Join-Path $_.FullName $Relative } |
        Where-Object { Test-Path -LiteralPath $_ } |
        Select-Object -First 1)
}

function Get-AdbDevices($Adb) {
    $devices = @()
    $output = & $Adb devices -l 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw ('adb devices -l failed:' + [Environment]::NewLine + ($output -join [Environment]::NewLine))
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
        Write-Warn ('{0} is "{1}" - unlock the phone and accept the USB debugging prompt.' -f $d.Serial, $d.State)
    }
}

function Select-Device($Devices, $Choice) {
    $ready = @($Devices | Where-Object { $_.State -eq "device" })

    if ($ready.Count -eq 0) {
        if ($Devices.Count -gt 0) {
            throw ('No usable device: ' + (($Devices | ForEach-Object { "$($_.Serial)=$($_.State)" }) -join ', '))
        }
        throw 'No device connected. Plug in a phone with USB debugging on, then check "adb devices".'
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
            throw ('"{0}" matches {1} devices ({2}). Use the serial.' -f $Choice, $hit.Count, ($hit.Serial -join ', '))
        }
        throw ('No connected device matches "{0}". Run with -List to see the options.' -f $Choice)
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

# Confirms the APK on disk is the thing we think it is. Both checks are best effort: a
# missing SDK tool is a note, not a reason to refuse an install.
function Test-ProductionApk($Apk, $SdkRoot, $ExpectProduction) {
    if ($SkipChecks) {
        Write-Note "Skipping the APK checks (-SkipChecks)."
        return
    }

    $aapt2 = Resolve-SdkTool $SdkRoot "aapt2.exe"
    if (-not $aapt2) { $aapt2 = Resolve-SdkTool $SdkRoot "aapt2" }

    if ($aapt2) {
        $badging = $null
        try { $badging = @(& $aapt2 dump badging $Apk 2>&1) } catch { $badging = $null }

        if ($badging) {
            if ($badging -match '^application-debuggable') {
                if ($ExpectProduction) {
                    throw 'The APK is debuggable, so it is not a production build. Delete the ' +
                          'build/outputs/apk folder and rebuild, or pass -DebugVariant if it was on purpose.'
                }
                Write-Note "Manifest is debuggable (-DebugVariant)."
            }

            $pkg = @($badging | Where-Object { "$_" -match '^package:' } | Select-Object -First 1)
            if ($pkg) { Write-Note ("$pkg") }
        } else {
            Write-Note "aapt2 could not read the APK; skipping the debuggable check."
        }
    } else {
        Write-Note "aapt2 not found in build-tools; skipping the debuggable check."
    }

    $apksigner = Resolve-SdkTool $SdkRoot "apksigner.bat"
    if (-not $apksigner) { $apksigner = Resolve-SdkTool $SdkRoot "apksigner" }

    if ($apksigner) {
        $certs = $null
        try { $certs = @(& $apksigner verify --print-certs $Apk 2>&1) } catch { $certs = $null }

        $dn = @($certs | Where-Object { "$_" -match 'certificate DN:' } | Select-Object -First 1)
        if ($dn) {
            $dn = "$dn" -replace '^.*certificate DN:\s*', ''
            if ($dn -match 'Android Debug') {
                # Not a failure: it is deliberate, and it is what lets -r keep app data.
                Write-Warn "Signed with the debug keystore - $dn"
                Write-Note "Fine for sideloading; not a signature to publish. See app/build.gradle.kts."
            } else {
                Write-Note "Signed by: $dn"
            }
        } else {
            Write-Note "apksigner could not read the certificate; skipping the signing check."
        }
    } else {
        Write-Note "apksigner not found in build-tools; skipping the signing check."
    }
}

function Invoke-Deploy {
    $SdkRoot = Get-SdkRoot
    $Adb = Resolve-Adb $SdkRoot
    $Devices = Get-AdbDevices $Adb

    if ($List) {
        Show-Devices $Devices
        return
    }

    $Target = Select-Device $Devices $Device
    $Apk = Join-Path $Root "app/build/outputs/apk/$Variant/app-$Variant.apk"

    if (-not $NoBuild) {
        # Release is the default here, so spell the task out rather than deriving it from a
        # variant name that only ever changes under -DebugVariant.
        $Task = if ($DebugVariant) { ":app:assembleDebug" } else { ":app:assembleRelease" }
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
        throw "No APK at $Apk. Build it first (drop -NoBuild)."
    }

    Write-Step "Checking $(Split-Path -Leaf $Apk)"
    Test-ProductionApk $Apk $SdkRoot (-not $DebugVariant)
    Write-Note ("APK: {0} ({1:N1} MB)" -f $Apk, ((Get-Item -LiteralPath $Apk).Length / 1MB))

    Write-Step "Installing $(Split-Path -Leaf $Apk) on $($Target.Model) ($($Target.Serial))"

    if ($Uninstall) {
        Write-Warn "Uninstalling $AppId - this deletes the app's local database and imported stickers."
        & $Adb -s $Target.Serial uninstall $AppId | Out-Null
    }

    # -r: replace keeping data. -t: allow the testOnly flag, which only matters under
    # -DebugVariant. -d: allow a lower versionCode than what is installed.
    $installOutput = & $Adb -s $Target.Serial install -r -t -d $Apk 2>&1
    $installExit = $LASTEXITCODE
    $installOutput | ForEach-Object { Write-Note "$_" }
    if ($installExit -ne 0 -or "$installOutput" -match "Failure") {
        if ("$installOutput" -match "INSTALL_FAILED_UPDATE_INCOMPATIBLE") {
            throw "The installed app has a different signature. Re-run with -Uninstall (wipes app data)."
        }
        throw "adb install failed."
    }

    if ($Aot) {
        Write-Step "AOT-compiling $AppId (this can take a minute)"
        $compileOutput = & $Adb -s $Target.Serial shell cmd package compile -m speed -f $AppId 2>&1
        $compileOutput | ForEach-Object { Write-Note "$_" }
        if ($LASTEXITCODE -ne 0) {
            Write-Warn "The device refused the compile request; the app still runs, just JIT-warm."
        }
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
