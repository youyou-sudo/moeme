#!/usr/bin/env bash
#
# Rebuilds app/src/main/jni/libvpx/arm64-v8a/libvpx.a.
#
# The archive is committed because the app's normal Gradle build must not need
# libvpx's autotools/perl build on every machine. Run this script only when
# bumping libvpx or changing the configuration below; it re-downloads the
# upstream source, builds it with the NDK, strips it, and copies the archive
# plus the public headers into the jni folder.
#
# Requirements: bash, curl, tar, perl, and the Android NDK (30.0.15729638 by
# default). On Windows, run it from Git Bash. The NDK's own make.exe and
# clang are used, so no Unix toolchain is needed.
#
# Configuration notes:
# - VP9 only (VP8 disabled): the app needs VP9 for the WebM alpha format.
# - neon-dotprod / neon-i8mm / sve / sve2 are disabled. libvpx 1.17 emits
#   per-file target attributes for those extensions that ndk-build's generated
#   Android.mk does not pass through, so the build otherwise fails on the
#   i8mm encoder files with clang 21. NEON remains enabled.
# - --enable-external-build makes configure write the file lists that
#   libvpx/build/make/Android.mk consumes; ndk-build then compiles them.

set -euo pipefail

VERSION="${LIBVPX_VERSION:-v1.17.0}"
NDK="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-${ANDROID_HOME:-}}/ndk/30.0.15729638}"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 4)}"

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_DIR="$(cd "$HERE/.." && pwd)"
JNI_DIR="$APP_DIR/app/src/main/jni"
WORK="${LIBVPX_WORK:-${TMPDIR:-/tmp}/moemo-libvpx-build}"

if [ ! -x "$NDK/ndk-build.cmd" ] && [ ! -x "$NDK/ndk-build" ]; then
  echo "NDK not found at $NDK (set ANDROID_NDK_ROOT)" >&2
  exit 1
fi

BIN="$NDK/toolchains/llvm/prebuilt"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) HOST=windows-x86_64 ;;
  Darwin) HOST=darwin-x86_64 ;;
  *) HOST=linux-x86_64 ;;
esac
TOOLCHAIN="$BIN/$HOST/bin"

rm -rf "$WORK"
mkdir -p "$WORK/jni"
cd "$WORK"

echo "==> downloading libvpx $VERSION"
curl -sSL --fail "https://codeload.github.com/webmproject/libvpx/tar.gz/refs/tags/$VERSION" -o libvpx.tar.gz
tar xzf libvpx.tar.gz
mv "libvpx-${VERSION#v}" jni/libvpx

echo "==> configuring"
cd jni
export CC="$TOOLCHAIN/aarch64-linux-android24-clang"
export CXX="$TOOLCHAIN/aarch64-linux-android24-clang++"
export AR="$TOOLCHAIN/llvm-ar"
export AS="$CC"
export LD="$CC"
export STRIP="$TOOLCHAIN/llvm-strip"
export NM="$TOOLCHAIN/llvm-nm"
export RANLIB="$TOOLCHAIN/llvm-ranlib"
PATH="$NDK/prebuilt/$HOST/bin:$TOOLCHAIN:$PATH" ./libvpx/configure \
  --target=arm64-android-gcc \
  --enable-external-build \
  --disable-examples --disable-tools --disable-docs --disable-unit-tests \
  --disable-webm-io --disable-libyuv \
  --disable-vp8 --enable-vp9 \
  --enable-pic \
  --disable-neon-dotprod --disable-neon-i8mm --disable-sve --disable-sve2

# ndk-build's generated makefile still evaluates two shell recipes through the
# native make, which has no sh on Windows. Generate their outputs here instead;
# make then finds them up to date. The recipes are reproduced verbatim from
# libvpx's libs.mk/version.sh so the headers match the configuration.
cd "$WORK"
echo "==> generating version and rtcd headers"
bash jni/libvpx/build/make/version.sh jni/libvpx vpx_version.h
perl jni/libvpx/build/make/rtcd.pl --arch=arm64 --sym=vp9_rtcd \
  --config=jni/libs-arm64-android-gcc.mk jni/libvpx/vp9/common/vp9_rtcd_defs.pl > vp9_rtcd.h
perl jni/libvpx/build/make/rtcd.pl --arch=arm64 --sym=vpx_scale_rtcd \
  --config=jni/libs-arm64-android-gcc.mk jni/libvpx/vpx_scale/vpx_scale_rtcd.pl > vpx_scale_rtcd.h
perl jni/libvpx/build/make/rtcd.pl --arch=arm64 --sym=vpx_dsp_rtcd \
  --config=jni/libs-arm64-android-gcc.mk jni/libvpx/vpx_dsp/vpx_dsp_rtcd_defs.pl > vpx_dsp_rtcd.h
cp vpx_version.h vp9_rtcd.h vpx_scale_rtcd.h vpx_dsp_rtcd.h jni/

cat > jni/Android.mk <<'EOF'
LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
include $(LOCAL_PATH)/libvpx/build/make/Android.mk
EOF
cat > jni/Application.mk <<'EOF'
APP_ABI := arm64-v8a
APP_PLATFORM := android-24
APP_OPTIM := release
EOF

echo "==> building (ndk-build)"
if [ -x "$NDK/ndk-build.cmd" ]; then
  # Call the .cmd through cmd.exe: invoking it straight from Git Bash mangles
  # the NDK_PROJECT_PATH paths.
  NDK_WIN="$(cygpath -w "$NDK" 2>/dev/null || echo "$NDK")"
  WORK_WIN="$(cygpath -w "$WORK" 2>/dev/null || echo "$WORK")"
  cmd.exe //c "cd /d \"$WORK_WIN\" && \"$NDK_WIN\\ndk-build.cmd\" NDK_PROJECT_PATH=. -j$JOBS"
else
  "$NDK/ndk-build" NDK_PROJECT_PATH=. -j"$JOBS"
fi

ARCHIVE="$WORK/obj/local/arm64-v8a/libvpx.a"
[ -f "$ARCHIVE" ] || { echo "build produced no libvpx.a" >&2; exit 1; }

echo "==> installing into $JNI_DIR"
"$TOOLCHAIN/llvm-strip" --strip-debug "$ARCHIVE"
mkdir -p "$JNI_DIR/libvpx/arm64-v8a" "$JNI_DIR/libvpx/include"
cp "$ARCHIVE" "$JNI_DIR/libvpx/arm64-v8a/libvpx.a"
rm -rf "$JNI_DIR/libvpx/include/vpx"
cp -r "$WORK/jni/libvpx/vpx" "$JNI_DIR/libvpx/include/"
cp "$WORK/jni/libvpx/LICENSE" "$WORK/jni/libvpx/PATENTS" "$WORK/jni/libvpx/README" "$JNI_DIR/libvpx/"

echo "==> done: $(du -h "$JNI_DIR/libvpx/arm64-v8a/libvpx.a" | cut -f1)"
