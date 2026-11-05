#!/bin/bash
# Cross-compiles gifsicle for the app's Android ABI and installs it as the executable the app runs.
#
# gifsicle is GPL-2.0 and is shipped as its own program, not linked into the app: it is executed by
# the fill path as `gifsicle --batch -O2 --lossy=60`. The app is therefore not a gifsicle
# derivative, but the binary still has to carry its license — app/src/main/assets/licenses holds
# GPL-2.0, and this script is the reproducible build for the exact source tag.
#
# Requirements: ANDROID_NDK_ROOT pointing at NDK r27 (the app's own NDK), autotools (autoreconf,
# make), curl and tar on a Linux host (a ubuntu:24.04 container works).
#
# Version 1.94 is pinned on purpose. gifsicle 1.96 changed what --lossy measures (sRGB colour error
# instead of the old run-length heuristic), and with the bot's `-O2 --lossy=60` a 1.96+ binary emits
# ~66% more bytes for the same GIF (measured: 1,342,723 B on 1.94/1.95 vs 2,226,793 B on 1.97/1.98
# for the same 512x446 sticker). 1.94 is also what Ubuntu 24.04 ships, i.e. what the bot runs.
set -euo pipefail

VERSION="${GIFSICLE_VERSION:-1.94}"
ABI="${GIFSICLE_ABI:-arm64-v8a}"
TARGET="${GIFSICLE_TARGET:-aarch64-linux-android24}"
HOST="${GIFSICLE_HOST:-aarch64-linux-android}"
# Output name: AGP only packages files named lib*.so, and the app locates it by that name.
OUT_NAME="libgifsicle.so"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
: "${ANDROID_NDK_ROOT:?set ANDROID_NDK_ROOT to the NDK the app builds with}"

TOOLCHAIN="${ANDROID_NDK_ROOT}/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="${TOOLCHAIN}/${GIFSICLE_TARGET}-clang"
STRIP="${TOOLCHAIN}/llvm-strip"

WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT

echo "Fetching gifsicle ${VERSION}"
curl -fsSL -o "${WORK}/gifsicle.tar.gz" \
  "https://github.com/kohler/gifsicle/archive/refs/tags/v${VERSION}.tar.gz"
tar -xzf "${WORK}/gifsicle.tar.gz" -C "${WORK}"
cd "${WORK}/gifsicle-${VERSION}"

echo "Configuring for ${TARGET}"
autoreconf -fi
CC="${CC}" ./configure \
  --host="${HOST}" \
  --without-x --disable-gifview --disable-gifdiff \
  CFLAGS="-O2 -fPIE" LDFLAGS="-pie"

echo "Building"
make -j"$(nproc)"

DEST="${REPO_ROOT}/app/src/main/jniLibs/${ABI}"
mkdir -p "${DEST}"
cp src/gifsicle "${DEST}/${OUT_NAME}"
"${STRIP}" --strip-all "${DEST}/${OUT_NAME}"

echo "Installed ${DEST}/${OUT_NAME}"
file "${DEST}/${OUT_NAME}"
