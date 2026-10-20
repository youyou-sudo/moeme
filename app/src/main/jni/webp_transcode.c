/*
 * Animated WebP encoding for the sticker transcoder.
 *
 * Streaming on purpose: a sticker can hold a couple of hundred 512px frames,
 * which is ~200MB of RGBA if the whole sequence is held at once. The Java side
 * decodes one frame, hands it over, and reuses its bitmap, so only a single
 * frame plus the encoder's own history is ever resident.
 *
 * Frame timestamps are milliseconds from the start of the animation; libwebp
 * derives each frame's duration from the delta to the next one, and the final
 * frame is flushed by adding a null frame past the end.
 */

#include <android/log.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "webp/demux.h"
#include "webp/encode.h"
#include "webp/mux.h"

#define TAG "MoemoWebp"
#define LOG_E(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

/** GIF delays are frequently 0 or 1cs; a zero-length frame would collapse. */
#define MIN_FRAME_MS 10

typedef struct {
  WebPAnimEncoder* encoder;
  WebPPicture picture;
  WebPConfig config;
  int width;
  int height;
  int picture_ready;
  int next_timestamp_ms;
  int frame_count;
  int failed;
} TranscodeState;

static void state_free(TranscodeState* state) {
  if (!state) return;
  if (state->encoder) WebPAnimEncoderDelete(state->encoder);
  if (state->picture_ready) WebPPictureFree(&state->picture);
  free(state);
}

/**
 * WebPAnimEncoder writing an animation the size of the stickers on screen.
 * `quality` is libwebp's 0..100 scale, `method` its speed/effort trade-off.
 */
JNIEXPORT jlong JNICALL
Java_com_moemo_app_media_AnimatedTranscoder_nativeCreate(JNIEnv* env, jclass clazz,
                                                  jint width, jint height,
                                                  jint quality, jint lossless,
                                                  jint method,
                                                  jint minimize_size) {
  if (width <= 0 || height <= 0) return 0;

  TranscodeState* state = (TranscodeState*)calloc(1, sizeof(TranscodeState));
  if (state == NULL) return 0;
  state->width = width;
  state->height = height;

  if (!WebPConfigInit(&state->config)) {
    state_free(state);
    return 0;
  }
  state->config.quality = (float)quality;
  state->config.lossless = lossless ? 1 : 0;
  state->config.method = method;
  state->config.thread_level = 1;
  if (!WebPValidateConfig(&state->config)) {
    state_free(state);
    return 0;
  }

  WebPAnimEncoderOptions options;
  if (!WebPAnimEncoderOptionsInit(&options)) {
    state_free(state);
    return 0;
  }
  // Small stickers compress better with the extra search, but the search also
  // re-decodes every frame, which is the bulk of the transcode time — so it is
  // the caller's call, not a hardcoded one.
  options.minimize_size = minimize_size ? 1 : 0;
  options.allow_mixed = 1;
  options.anim_params.loop_count = 0;

  state->encoder = WebPAnimEncoderNew(width, height, &options);
  if (state->encoder == NULL) {
    state_free(state);
    return 0;
  }

  if (!WebPPictureInit(&state->picture)) {
    state_free(state);
    return 0;
  }
  // The dimensions belong to the picture: importing RGBA only carries pixels,
  // and without a width and height the import has nothing to allocate for.
  state->picture.use_argb = 1;
  state->picture.width = width;
  state->picture.height = height;
  state->picture_ready = 1;

  return (jlong)(intptr_t)state;
}

JNIEXPORT jboolean JNICALL
Java_com_moemo_app_media_AnimatedTranscoder_nativeAddFrame(JNIEnv* env, jclass clazz,
                                                    jlong handle,
                                                    jbyteArray rgba,
                                                    jint duration_ms) {
  TranscodeState* state = (TranscodeState*)(intptr_t)handle;
  if (state == NULL || state->failed) return JNI_FALSE;

  const int stride = state->width * 4;
  if ((*env)->GetArrayLength(env, rgba) < stride * state->height) {
    LOG_E("frame too small for %dx%d", state->width, state->height);
    state->failed = 1;
    return JNI_FALSE;
  }

  jbyte* pixels = (*env)->GetPrimitiveArrayCritical(env, rgba, NULL);
  if (pixels == NULL) {
    state->failed = 1;
    return JNI_FALSE;
  }
  const int imported =
      WebPPictureImportRGBA(&state->picture, (const uint8_t*)pixels, stride);
  (*env)->ReleasePrimitiveArrayCritical(env, rgba, pixels, JNI_ABORT);
  if (!imported) {
    LOG_E("import failed");
    state->failed = 1;
    return JNI_FALSE;
  }

  const int duration = duration_ms < MIN_FRAME_MS ? MIN_FRAME_MS : duration_ms;
  if (!WebPAnimEncoderAdd(state->encoder, &state->picture,
                          state->next_timestamp_ms, &state->config)) {
    LOG_E("add frame failed: %s", WebPAnimEncoderGetError(state->encoder));
    state->failed = 1;
    return JNI_FALSE;
  }

  state->next_timestamp_ms += duration;
  state->frame_count += 1;
  return JNI_TRUE;
}

/** Flush the animation and hand back the encoded bytes. Frees the state. */
JNIEXPORT jbyteArray JNICALL
Java_com_moemo_app_media_AnimatedTranscoder_nativeFinish(JNIEnv* env, jclass clazz,
                                                  jlong handle) {
  TranscodeState* state = (TranscodeState*)(intptr_t)handle;
  if (state == NULL) return NULL;

  jbyteArray result = NULL;
  WebPData data;
  WebPDataInit(&data);

  if (!state->failed && state->frame_count > 0) {
    // A null frame carries no pixels; it only closes the last frame's duration.
    WebPAnimEncoderAdd(state->encoder, NULL, state->next_timestamp_ms, NULL);
    if (WebPAnimEncoderAssemble(state->encoder, &data) && data.size > 0) {
      result = (*env)->NewByteArray(env, (jsize)data.size);
      if (result != NULL) {
        (*env)->SetByteArrayRegion(env, result, 0, (jsize)data.size,
                                   (const jbyte*)data.bytes);
      }
    } else {
      LOG_E("assemble failed: %s", WebPAnimEncoderGetError(state->encoder));
    }
  }

  WebPDataClear(&data);
  state_free(state);
  return result;
}

/** Drop a half-built animation, e.g. when the source file is unreadable. */
JNIEXPORT void JNICALL
Java_com_moemo_app_media_AnimatedTranscoder_nativeRelease(JNIEnv* env, jclass clazz,
                                                   jlong handle) {
  state_free((TranscodeState*)(intptr_t)handle);
}

/*
 * ---------------------------------------------------------------------------
 * Animated WebP decoding.
 *
 * The save-format converter walks an animated WebP frame by frame and writes
 * the result as something else, so it needs the same two things WebPAnimDecoder
 * provides: a fully composited RGBA canvas and libwebp's display timestamp.
 * Compositing has to stay in native code because only the decoder keeps the
 * previous frame's pixels, which is what makes partial ANMF rectangles come out
 * whole; the caller just receives the canvas it asked for.
 *
 * The decoder keeps pointers into the bitstream, so the state owns a copy of
 * the caller's bytes and frees it together with the decoder. One decoder is
 * used by one thread at a time; the Kotlin wrapper serializes the calls.
 * ---------------------------------------------------------------------------
 */

typedef struct {
  WebPAnimDecoder* decoder;
  WebPData data;
  int width;
  int height;
  int frame_count;
  int ended;
} AnimDecodeState;

static void anim_state_free(AnimDecodeState* state) {
  if (!state) return;
  if (state->decoder) WebPAnimDecoderDelete(state->decoder);
  // WebPDataClear releases through WebPFree, so the copy must come from
  // WebPMalloc rather than calloc/malloc.
  WebPDataClear(&state->data);
  free(state);
}

/**
 * Copies the bitstream into native memory and starts a decoder on it. Returns 0
 * when the bytes are not a WebP, are only a still image, or the decoder cannot
 * be created; a still WebP is deliberately rejected because the converter has
 * nothing to convert.
 */
JNIEXPORT jlong JNICALL
Java_com_moemo_app_media_AnimatedWebpDecoderKt_nativeOpenAnim(JNIEnv* env, jclass clazz,
                                                             jbyteArray bytes) {
  if (bytes == NULL) return 0;
  const jsize length = (*env)->GetArrayLength(env, bytes);
  if (length <= 0) return 0;

  AnimDecodeState* state = (AnimDecodeState*)calloc(1, sizeof(AnimDecodeState));
  if (state == NULL) {
    LOG_E("decoder state allocation failed");
    return 0;
  }
  WebPDataInit(&state->data);

  state->data.bytes = (const uint8_t*)WebPMalloc((size_t)length);
  if (state->data.bytes == NULL) {
    LOG_E("bitstream copy allocation failed");
    anim_state_free(state);
    return 0;
  }
  state->data.size = (size_t)length;
  (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte*)state->data.bytes);
  if ((*env)->ExceptionCheck(env)) {
    anim_state_free(state);
    return 0;
  }

  WebPAnimDecoderOptions options;
  if (!WebPAnimDecoderOptionsInit(&options)) {
    LOG_E("decoder options init failed");
    anim_state_free(state);
    return 0;
  }
  options.color_mode = MODE_RGBA;
  // The frames of a large sticker decode independently, so the worker pool is
  // free speed; it does not change the canvas layout the caller receives.
  options.use_threads = 1;

  state->decoder = WebPAnimDecoderNew(&state->data, &options);
  if (state->decoder == NULL) {
    LOG_E("not a decodable webp");
    anim_state_free(state);
    return 0;
  }

  WebPAnimInfo info;
  if (!WebPAnimDecoderGetInfo(state->decoder, &info)) {
    LOG_E("animation info unavailable");
    anim_state_free(state);
    return 0;
  }
  if (info.frame_count < 2 || info.canvas_width == 0 || info.canvas_height == 0) {
    anim_state_free(state);
    return 0;
  }

  state->width = (int)info.canvas_width;
  state->height = (int)info.canvas_height;
  state->frame_count = (int)info.frame_count;
  return (jlong)(intptr_t)state;
}

/** Canvas width, canvas height and frame count, in that order. */
JNIEXPORT jintArray JNICALL
Java_com_moemo_app_media_AnimatedWebpDecoderKt_nativeAnimInfo(JNIEnv* env, jclass clazz,
                                                             jlong handle) {
  AnimDecodeState* state = (AnimDecodeState*)(intptr_t)handle;
  if (state == NULL || state->decoder == NULL) return NULL;

  const jint values[3] = {(jint)state->width, (jint)state->height,
                          (jint)state->frame_count};
  jintArray info = (*env)->NewIntArray(env, 3);
  if (info == NULL) return NULL;
  (*env)->SetIntArrayRegion(env, info, 0, 3, values);
  return info;
}

/**
 * Decodes the next frame into rgbaOut, which must hold width * height * 4 bytes
 * of RGBA_8888. Returns the frame's timestamp in milliseconds, -1 once the
 * animation is finished (also on a second call past the end), or -2 when the
 * decoder or the buffer is unusable. The end and error cases are distinct so
 * the caller can stop quietly instead of treating a truncated file as success.
 */
JNIEXPORT jint JNICALL
Java_com_moemo_app_media_AnimatedWebpDecoderKt_nativeAnimNextFrame(JNIEnv* env, jclass clazz,
                                                                  jlong handle,
                                                                  jbyteArray rgba_out) {
  AnimDecodeState* state = (AnimDecodeState*)(intptr_t)handle;
  if (state == NULL || state->decoder == NULL || rgba_out == NULL) return -2;
  if (state->ended) return -1;

  // libwebp caps canvas dimensions at WEBP_MAX_DIMENSION (16383), so the byte
  // count cannot overflow a signed 32-bit jsize.
  const jsize required = (jsize)state->width * 4 * (jsize)state->height;
  if ((*env)->GetArrayLength(env, rgba_out) < required) {
    LOG_E("frame buffer too small for %dx%d", state->width, state->height);
    return -2;
  }

  if (!WebPAnimDecoderHasMoreFrames(state->decoder)) {
    state->ended = 1;
    return -1;
  }

  uint8_t* pixels = NULL;
  int timestamp = 0;
  if (!WebPAnimDecoderGetNext(state->decoder, &pixels, &timestamp) || pixels == NULL) {
    LOG_E("frame decode failed");
    // The decoder's state is no longer trustworthy after a failed next-frame,
    // so a later call reports the same error instead of decoding garbage.
    state->ended = 1;
    return -2;
  }

  (*env)->SetByteArrayRegion(env, rgba_out, 0, required, (const jbyte*)pixels);
  if ((*env)->ExceptionCheck(env)) return -2;
  return (jint)timestamp;
}

/** Frees the decoder and the bitstream copy. Safe on 0 and on a freed handle. */
JNIEXPORT void JNICALL
Java_com_moemo_app_media_AnimatedWebpDecoderKt_nativeCloseAnim(JNIEnv* env, jclass clazz,
                                                               jlong handle) {
  anim_state_free((AnimDecodeState*)(intptr_t)handle);
}

/*
 * ---------------------------------------------------------------------------
 * Still WebP encoding.
 *
 * The canonical still sticker is a WebP, so every imported still picture has to
 * become one. Bitmap.compress only grew a WEBP_LOSSLESS mode on API 30, and its
 * older lossy WebP encoder drops the alpha channel's precision on some devices,
 * so the still encode goes through the same vendored libwebp as the animations.
 *
 * `lossless` is the caller's call, made from what the source was: a PNG or BMP
 * is re-encoded losslessly so its pixels come out exactly the same, while a
 * JPEG was already lossy and encoding it losslessly would only inflate the file
 * without recovering any detail. `quality` is libwebp's 0..100 lossy scale, or
 * its effort level (0 fast .. 100 best) for a lossless encode.
 * ---------------------------------------------------------------------------
 */

JNIEXPORT jbyteArray JNICALL
Java_com_moemo_app_media_StillWebpEncoder_nativeEncode(JNIEnv* env, jobject thiz,
                                                       jbyteArray rgba, jint width,
                                                       jint height, jboolean lossless,
                                                       jint quality) {
  if (rgba == NULL || width <= 0 || height <= 0) return NULL;
  // libwebp refuses anything past this; failing here keeps the reason in the log.
  if (width > WEBP_MAX_DIMENSION || height > WEBP_MAX_DIMENSION) {
    LOG_E("still frame too large: %dx%d", width, height);
    return NULL;
  }
  const jsize required = (jsize)width * 4 * (jsize)height;
  if ((*env)->GetArrayLength(env, rgba) < required) {
    LOG_E("still frame too small for %dx%d", width, height);
    return NULL;
  }

  WebPConfig config;
  if (!WebPConfigInit(&config)) {
    LOG_E("still config init failed");
    return NULL;
  }
  config.lossless = lossless ? 1 : 0;
  config.quality = (float)quality;
  // Imports are background work, not a live preview, so libwebp's balanced
  // default is the right effort; the caller decides lossless or near-lossless.
  config.method = 4;
  config.thread_level = 1;
  // A sticker is composited over another app's background, so the colours of
  // fully transparent pixels have to survive the round trip: without `exact`
  // libwebp rewrites them and a scaled sticker shows a coloured fringe.
  config.exact = lossless ? 1 : 0;
  if (!WebPValidateConfig(&config)) {
    LOG_E("still config rejected (quality %d)", quality);
    return NULL;
  }

  WebPPicture picture;
  if (!WebPPictureInit(&picture)) {
    LOG_E("still picture init failed");
    return NULL;
  }
  picture.use_argb = 1;
  picture.width = width;
  picture.height = height;

  WebPMemoryWriter writer;
  WebPMemoryWriterInit(&writer);
  picture.writer = WebPMemoryWrite;
  picture.custom_ptr = &writer;

  jbyteArray result = NULL;
  jbyte* pixels = (*env)->GetPrimitiveArrayCritical(env, rgba, NULL);
  if (pixels == NULL) {
    LOG_E("still frame locked");
    return NULL;
  }
  const int imported =
      WebPPictureImportRGBA(&picture, (const uint8_t*)pixels, width * 4);
  (*env)->ReleasePrimitiveArrayCritical(env, rgba, pixels, JNI_ABORT);

  if (!imported) {
    LOG_E("still picture import failed");
  } else if (!WebPEncode(&config, &picture)) {
    LOG_E("still webp encode failed: %d", picture.error_code);
  } else if (writer.size > 0) {
    result = (*env)->NewByteArray(env, (jsize)writer.size);
    if (result != NULL) {
      (*env)->SetByteArrayRegion(env, result, 0, (jsize)writer.size,
                                 (const jbyte*)writer.mem);
      if ((*env)->ExceptionCheck(env)) {
        result = NULL;
      }
    }
  }

  WebPPictureFree(&picture);
  WebPMemoryWriterClear(&writer);
  return result;
}

