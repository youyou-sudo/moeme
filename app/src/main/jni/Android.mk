# Native codecs for the sticker library.
#
# `webp`/`moemo_webp` are the vendored libwebp (animated WebP encoding and
# decoding, plus still WebP encoding). `vpx`/`webm` are the prebuilt libvpx
# archive (VP9 encode/decode) and the vendored libwebm muxer/demuxer, used by
# `moemo_webm` to read and write animated WebM stickers with an alpha channel.

LOCAL_PATH := $(call my-dir)

WEBP_ROOT := $(LOCAL_PATH)/libwebp

include $(CLEAR_VARS)
LOCAL_MODULE := webp
LOCAL_SRC_FILES := \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(WEBP_ROOT)/src/enc/*.c)) \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(WEBP_ROOT)/src/dec/*.c)) \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(WEBP_ROOT)/src/demux/*.c)) \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(WEBP_ROOT)/src/mux/*.c)) \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(WEBP_ROOT)/src/utils/*.c)) \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(WEBP_ROOT)/src/dsp/*.c)) \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(WEBP_ROOT)/sharpyuv/*.c))
LOCAL_C_INCLUDES := $(WEBP_ROOT)/src $(WEBP_ROOT)
LOCAL_EXPORT_C_INCLUDES := $(WEBP_ROOT)/src
LOCAL_CFLAGS := -O3 -DNDEBUG -ffunction-sections -fdata-sections
include $(BUILD_STATIC_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := moemo_webp
LOCAL_SRC_FILES := webp_transcode.c
LOCAL_C_INCLUDES := $(WEBP_ROOT)/src
LOCAL_STATIC_LIBRARIES := webp
LOCAL_CFLAGS := -O3 -DNDEBUG -ffunction-sections -fdata-sections
LOCAL_LDFLAGS := -Wl,--gc-sections
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)

# Prebuilt libvpx, arm64-v8a only. See scripts/build_libvpx.sh for provenance.
include $(CLEAR_VARS)
LOCAL_MODULE := vpx
LOCAL_SRC_FILES := libvpx/arm64-v8a/libvpx.a
LOCAL_EXPORT_C_INCLUDES := $(LOCAL_PATH)/libvpx/include
include $(PREBUILT_STATIC_LIBRARY)

# libwebm: Matroska/WebM muxer and parser, vendored from libvpx's third_party.
include $(CLEAR_VARS)
LOCAL_MODULE := webm
LOCAL_CPP_EXTENSION := .cc
LOCAL_C_INCLUDES := $(LOCAL_PATH)/libwebm
LOCAL_SRC_FILES := \
    libwebm/common/file_util.cc \
    libwebm/common/hdr_util.cc \
    libwebm/mkvparser/mkvparser.cc \
    libwebm/mkvparser/mkvreader.cc \
    libwebm/mkvmuxer/mkvmuxer.cc \
    libwebm/mkvmuxer/mkvmuxerutil.cc \
    libwebm/mkvmuxer/mkvwriter.cc
LOCAL_CPPFLAGS := -std=c++17 -D__STDC_CONSTANT_MACROS -D__STDC_FORMAT_MACROS -D__STDC_LIMIT_MACROS
include $(BUILD_STATIC_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := moemo_webm
LOCAL_SRC_FILES := webm_transcode.cc
LOCAL_C_INCLUDES := $(LOCAL_PATH)/libwebm
LOCAL_STATIC_LIBRARIES := vpx webm
LOCAL_CPPFLAGS := -std=c++17 -O2 -DNDEBUG
LOCAL_LDFLAGS := -Wl,--gc-sections
LOCAL_LDLIBS := -llog
include $(BUILD_SHARED_LIBRARY)
