#!/usr/bin/env bash
#
# Builds the moemo Android app and installs it on a connected physical device.
#
# Picks the device interactively when more than one is plugged in, so you can
# keep a phone and a tablet (or an emulator) attached at the same time.
#
# Usage:
#   ./scripts/install_on_device.sh                  # build debug, ask which device, install, launch
#   ./scripts/install_on_device.sh --list           # just show what is connected
#   ./scripts/install_on_device.sh --device 2       # pick the second device without prompting
#   ./scripts/install_on_device.sh --device R5CT    # pick by serial prefix or model name
#   ./scripts/install_on_device.sh --release
#   ./scripts/install_on_device.sh --no-build       # reinstall the APK that is already built
#   ./scripts/install_on_device.sh --uninstall      # wipe app data first (fresh install)
#   ./scripts/install_on_device.sh -- --offline     # extra args go to Gradle
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_ID="com.moemo.app"
LAUNCHER="$APP_ID/.MainActivity"

VARIANT=debug
DEVICE=""
LIST_ONLY=0
NO_BUILD=0
NO_LAUNCH=0
UNINSTALL=0
GRADLE_ARGS=()

# Progress goes to stderr so that stdout stays reserved for data: select_device() is
# called inside a command substitution, and any stray stdout there would end up in
# the serial.
step() { printf '\033[36m==> %s\033[0m\n' "$*" >&2; }
note() { printf '    %s\n' "$*" >&2; }
warn() { printf '\033[33m!!  %s\033[0m\n' "$*" >&2; }
die()  { printf '\033[31merror: %s\033[0m\n' "$*" >&2; exit 1; }

usage() {
    cat <<'EOF'
Build the moemo Android app and install it on a connected device.

  -s, --device <serial|index|model>  Pick a device up front instead of prompting
  -r, --release                      Install the release variant (default: debug)
      --debug                        Install the debug variant
  -n, --no-build                     Skip Gradle, install the APK already on disk
      --no-launch                    Do not start the app after installing
  -u, --uninstall                    Uninstall first; this wipes app data
  -l, --list                         List connected devices and exit
  -h, --help                         Show this help
  --                                 Everything after this goes to Gradle
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        -s|--device)    [ $# -ge 2 ] || die "--device needs a value"; DEVICE="$2"; shift 2 ;;
        -r|--release)   VARIANT=release; shift ;;
        --debug)        VARIANT=debug; shift ;;
        -n|--no-build)  NO_BUILD=1; shift ;;
        --no-launch)    NO_LAUNCH=1; shift ;;
        -u|--uninstall) UNINSTALL=1; shift ;;
        -l|--list)      LIST_ONLY=1; shift ;;
        -h|--help)      usage; exit 0 ;;
        --)             shift; GRADLE_ARGS=("$@"); break ;;
        *)              die "unknown option: $1 (try --help)" ;;
    esac
done

resolve_adb() {
    local candidate sdk
    for candidate in \
        "${ANDROID_HOME:-}/platform-tools/adb" \
        "${ANDROID_SDK_ROOT:-}/platform-tools/adb" \
        "${ANDROID_SDK:-}/platform-tools/adb"; do
        if [ -n "${candidate#/platform-tools}" ] && [ -x "$candidate" ]; then
            printf '%s\n' "$candidate"; return
        fi
    done

    if [ -f "$ROOT/local.properties" ]; then
        sdk="$(sed -n 's/^[[:space:]]*sdk\.dir[[:space:]]*=[[:space:]]*\(.*\)[[:space:]]*$/\1/p' \
            "$ROOT/local.properties" | head -n 1)"
        # Java-properties escaping: "\:" -> ":", "\\" -> "\".
        sdk="${sdk//\\\\/\\}"
        sdk="${sdk//\\:/:}"
        candidate="$sdk/platform-tools/adb"
        if [ -n "$sdk" ] && [ -x "$candidate" ]; then
            printf '%s\n' "$candidate"; return
        fi
    fi

    if command -v adb >/dev/null 2>&1; then
        command -v adb; return
    fi

    die "adb not found. Install the Android SDK platform-tools, set ANDROID_HOME, or keep local.properties in sync."
}

DEV_SERIAL=(); DEV_STATE=(); DEV_MODEL=()
DEV_COUNT=0

parse_devices() {
    local output line serial state model

    if ! output="$("$ADB" devices -l 2>&1)"; then
        die "adb devices -l failed: $output"
    fi

    DEV_SERIAL=(); DEV_STATE=(); DEV_MODEL=(); DEV_COUNT=0

    while IFS= read -r line; do
        [ -n "${line//[[:space:]]/}" ] || continue
        serial="$(awk '{print $1}' <<<"$line")"
        state="$(awk '{print $2}' <<<"$line")"
        model="$(sed -n 's/.*model:\([^ ]*\).*/\1/p' <<<"$line")"
        DEV_SERIAL+=("$serial")
        DEV_STATE+=("$state")
        DEV_MODEL+=("${model:-unknown model}")
        DEV_COUNT=$((DEV_COUNT + 1))
    done < <(printf '%s\n' "$output" | tail -n +2)
}

show_devices() {
    local i ready=0
    for ((i = 0; i < DEV_COUNT; i++)); do
        if [ "${DEV_STATE[$i]}" = "device" ]; then
            if [ "$ready" -eq 0 ]; then
                printf '\033[33mConnected devices:\033[0m\n'
            fi
            ready=$((ready + 1))
            printf '  [%d] %s  %s\n' "$ready" "${DEV_MODEL[$i]//_/ }" "${DEV_SERIAL[$i]}"
        fi
    done
    if [ "$ready" -eq 0 ]; then
        printf '\033[33mNo device ready for install.\033[0m\n'
    fi

    for ((i = 0; i < DEV_COUNT; i++)); do
        if [ "${DEV_STATE[$i]}" != "device" ]; then
            warn "${DEV_SERIAL[$i]} is \"${DEV_STATE[$i]}\" - unlock the phone and accept the USB debugging prompt."
        fi
    done
}

# Echoes the matching serial for an index, exact serial, serial prefix, or model substring.
match_device() {
    local choice="$1" i ready=0 hits="" hit_count=0
    for ((i = 0; i < DEV_COUNT; i++)); do
        [ "${DEV_STATE[$i]}" = "device" ] || continue
        ready=$((ready + 1))
        if [ "$choice" = "$ready" ] || [ "$choice" = "${DEV_SERIAL[$i]}" ]; then
            printf '%s\n' "${DEV_SERIAL[$i]}"; return 0
        fi
        case "${DEV_SERIAL[$i]}" in
            "$choice"*) hits="${hits}${hits:+, }${DEV_SERIAL[$i]}"; hit_count=$((hit_count + 1)); continue ;;
        esac
        case "${DEV_MODEL[$i]//_/ }" in
            *"$choice"*) hits="${hits}${hits:+, }${DEV_SERIAL[$i]}"; hit_count=$((hit_count + 1)) ;;
        esac
    done

    if [ "$hit_count" -eq 1 ]; then
        printf '%s\n' "${hits##*, }"; return 0
    fi
    if [ "$hit_count" -gt 1 ]; then
        die "\"$choice\" matches $hit_count devices: $hits. Use the serial."
    fi
    return 1
}

ready_count() {
    local i count=0
    for ((i = 0; i < DEV_COUNT; i++)); do
        [ "${DEV_STATE[$i]}" = "device" ] && count=$((count + 1))
    done
    printf '%s\n' "$count"
}

select_device() {
    local ready i serial choice
    ready="$(ready_count)"

    if [ "$ready" -eq 0 ]; then
        if [ "$DEV_COUNT" -gt 0 ]; then
            die "No usable device: ${DEV_SERIAL[*]} (states: ${DEV_STATE[*]})"
        fi
        die "No device connected. Plug in a phone with USB debugging on, then check 'adb devices'."
    fi

    if [ -n "$DEVICE" ]; then
        if serial="$(match_device "$DEVICE")"; then
            printf '%s\n' "$serial"; return
        fi
        die "No connected device matches \"$DEVICE\". Run with --list to see the options."
    fi

    if [ "$ready" -eq 1 ]; then
        for ((i = 0; i < DEV_COUNT; i++)); do
            if [ "${DEV_STATE[$i]}" = "device" ]; then
                note "Using the only connected device: ${DEV_MODEL[$i]//_/ } (${DEV_SERIAL[$i]})"
                printf '%s\n' "${DEV_SERIAL[$i]}"
                return
            fi
        done
    fi

    show_devices >&2
    while :; do
        if ! read -r -p "Which device? [1-$ready, serial, model, or q to quit] " choice; then
            die "stdin is not a terminal; pass --device <serial> instead."
        fi
        case "$choice" in q|Q|quit|exit) exit 1 ;; "") continue ;; esac
        if serial="$(match_device "$choice")"; then
            printf '%s\n' "$serial"; return
        fi
        warn "No connected device matches \"$choice\"."
    done
}

model_of() {
    local serial="$1" i
    for ((i = 0; i < DEV_COUNT; i++)); do
        if [ "${DEV_SERIAL[$i]}" = "$serial" ]; then
            printf '%s\n' "${DEV_MODEL[$i]//_/ }"; return
        fi
    done
    printf 'device\n'
}

ADB="$(resolve_adb)"
parse_devices

if [ "$LIST_ONLY" -eq 1 ]; then
    show_devices
    exit 0
fi

SERIAL="$(select_device)"
APK="$ROOT/app/build/outputs/apk/$VARIANT/app-$VARIANT.apk"

if [ "$NO_BUILD" -eq 0 ]; then
    TASK=":app:assembleDebug"
    [ "$VARIANT" = "release" ] && TASK=":app:assembleRelease"
    step "Building $TASK"

    # ndk-build figures out HOST_OS from the OS env var. Terminals normally export it,
    # but a stripped-down launcher does not, and the build then fails with
    # "Unable to determine HOST_OS".
    if [ -n "${WINDIR:-}" ] && [ -z "${OS:-}" ]; then export OS=Windows_NT; fi

    start="$(date +%s)"
    if [ "${#GRADLE_ARGS[@]}" -gt 0 ]; then
        ( cd "$ROOT" && ./gradlew "$TASK" --console=plain "${GRADLE_ARGS[@]}" ) || die "Gradle failed"
    else
        ( cd "$ROOT" && ./gradlew "$TASK" --console=plain ) || die "Gradle failed"
    fi
    note "Built in $(( $(date +%s) - start ))s"
fi

if [ ! -f "$APK" ]; then
    die "No APK at $APK. Build it first (drop --no-build) or pick another variant."
fi

step "Installing $(basename "$APK") on $(model_of "$SERIAL") ($SERIAL)"

if [ "$UNINSTALL" -eq 1 ]; then
    warn "Uninstalling $APP_ID - this deletes the app's local database and imported stickers."
    "$ADB" -s "$SERIAL" uninstall "$APP_ID" >/dev/null 2>&1 || true
fi

# -r: replace keeping data, -t: allow the testOnly flag Gradle puts on debug builds,
# -d: allow a lower versionCode than what is installed.
if install_output="$("$ADB" -s "$SERIAL" install -r -t -d "$APK" 2>&1)"; then
    printf '%s\n' "$install_output" | while IFS= read -r line; do note "$line"; done
else
    printf '%s\n' "$install_output" | while IFS= read -r line; do note "$line"; done
    case "$install_output" in
        *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
            die "The installed app has a different signature. Re-run with --uninstall (wipes app data)." ;;
        *) die "adb install failed." ;;
    esac
fi

if [ "$NO_LAUNCH" -eq 0 ]; then
    if "$ADB" -s "$SERIAL" shell am start -n "$LAUNCHER" >/dev/null; then
        step "Launched $LAUNCHER"
    else
        warn "Installed, but could not launch $LAUNCHER."
    fi
fi

printf '\033[32mDone.\033[0m\n'
