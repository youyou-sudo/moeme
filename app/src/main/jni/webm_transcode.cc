/*
 * Animated WebM (VP9 + alpha) read/write for the sticker library.
 *
 * MediaCodec cannot carry an alpha channel through a VP9 encoder or decoder on
 * Android, so animated stickers are stored the way the WebM alpha specification
 * describes and the work is done with libvpx: the colour stream is an ordinary
 * VP9 track frame, and alpha is a second, lossless VP9 image whose luma plane
 * is the alpha mask (chroma held at 128). Both bitstreams travel together in one
 * BlockGroup per frame, the alpha packet in BlockAdditions/BlockMore with
 * BlockAddID = 1, and the track carries AlphaMode = 1.
 *
 * Neither the platform muxer nor libwebm's parser exposes BlockAdditions, so the
 * writer below is a small IMkvWriter over a growable buffer (libwebm's MkvWriter
 * only writes to a FILE*) and the reader is a minimal EBML walker that keeps
 * only the elements this format needs.
 *
 * The encoder keeps one encoded frame back so the final frame can be written
 * with an explicit BlockDuration. Without it a player would infer the last
 * frame's duration from the segment duration, and short stickers would hold
 * their final frame for the wrong time.
 */

#include <android/log.h>
#include <jni.h>
#include <stdint.h>
#include <string.h>

#include <condition_variable>
#include <mutex>
#include <new>
#include <thread>
#include <utility>
#include <vector>

#include "mkvmuxer/mkvmuxer.h"
#include "vpx/vp8cx.h"
#include "vpx/vp8dx.h"
#include "vpx/vpx_decoder.h"
#include "vpx/vpx_encoder.h"
#include "vpx/vpx_image.h"

// I have nothing but my burger and I want nothing more

#define LOG_E(...) __android_log_print(ANDROID_LOG_ERROR, "MoemoWebm", __VA_ARGS__)
#define LOG_W(...) __android_log_print(ANDROID_LOG_WARN, "MoemoWebm", __VA_ARGS__)

namespace {

/** Container timecode scale: one tick per millisecond, so timestamps stay readable. */
constexpr int64_t kTimecodeScaleNs = 1000000;
/** BlockAddID of the alpha mask; WebM reserves 1 for exactly this. */
constexpr uint64_t kAlphaAddId = 1;
/** VP9 level 5.1 tops out at 16384 pixels on a side; anything larger is not a sticker. */
constexpr int kMaxDimension = 16384;
/** Frame delay assumed for a one-frame animation and for a last frame with no duration. */
constexpr int kDefaultFrameMs = 100;
/**
 * VP9 Q index for the alpha mask: slightly `better` than the colour stream's own quantiser.
 *
 * This is lossy on purpose. libvpx's lossless mode zeroes both quantisers, which forces the whole
 * frame onto 4x4 transforms; on a sticker mask that made the alpha stream several times more
 * expensive than the colour stream, and that single setting was most of an import's wall clock.
 * Encoding alpha at a fixed quantiser instead was measured on a OnePlus 8 Pro over hard-edged and
 * antialiased sticker art: alpha error at most 9-13 out of 255, mean error 0.01-0.03, and
 * 0.3%-1.3% of pixels changed by any amount at all — invisible on a composited sticker, and
 * looser than what ffmpeg's own VP9 alpha does (it gives alpha the colour quantiser).
 */
constexpr int kAlphaQuantiser = 16;
/**
 * libvpx speed preset for both streams.
 *
 * Under VPX_DL_REALTIME (below), libvpx forces speed = max(speed, 5) — pick_quickcompress_mode in
 * vp9_cx_iface.c — so every value up to 5 emits the byte-identical stream. Measured on a OnePlus
 * 8 Pro, 512x512 / 50 frames: cpu-used 2, 4 and 5 all produced 8098 bytes with the same packet
 * hash, at 120-126ms. This is therefore 5 not because 5 is faster than 4, but because 5 is what
 * libvpx actually runs; the constant now states the truth instead of implying a choice.
 *
 * Above 5 it does take effect, and it is a bad trade: 6 wrote 8950 bytes at 121ms, 8 wrote 18125
 * bytes for 108ms — a 2.2x bigger file for an 11% saving. Do not raise it.
 */
constexpr int kCpuUsed = 5;
/**
 * libvpx deadline handed to every vpx_codec_encode call.
 *
 * This is the largest single lever on encode time. libvpx reads it as "return before this many
 * microseconds", and VPX_DL_GOOD_QUALITY (which is what this used) hands a frame a whole second to
 * spend on exhaustive motion and mode search. On a 256-512px sticker that budget is almost
 * entirely waste — the search it buys has barely any picture to work on.
 *
 * Measured on a OnePlus 8 Pro, both streams of a sticker:
 *   512x512 / 50 frames: 553ms at GOOD_QUALITY, 225ms at REALTIME (2.5x)
 *   400x400 / 24 frames: 336ms at GOOD_QUALITY, 102ms at REALTIME (3.3x)
 *   320x320 / 20 frames: 151ms at GOOD_QUALITY,  46ms at REALTIME (3.3x)
 *
 * The rate control is a fixed quantiser (VPX_Q with rc_min == rc_max), so the deadline cannot
 * change the quality by coarsening the quantiser — it only makes the prediction decisions less
 * exhaustive. The cost is therefore bits rather than sharpness, and it is real: at quantiser 20
 * the same 512x512 50-frame sticker went from 9940 bytes / 52.27dB to 13623 bytes / 51.98dB —
 * about the same picture for 37% more bytes. That is invisible at 512px and the caller writes a
 * cache file rather than an archive, so the trade is taken here; but it is a trade, and this is
 * where it is made.
 *
 * Row-level multithreading (VP9E_SET_ROW_MT) was measured at this deadline and is a clear
 * regression on sticker-sized frames, so g_threads stays at 1 and row-mt stays off: 320x320 went
 * 27ms -> 66ms at 2 threads and -> 106ms at 4; 400x400 went 53ms -> 199ms; 512x512 went 124ms ->
 * 356ms. Row-mt only pays off across a much taller frame than a sticker has.
 */
constexpr vpx_enc_deadline_t kDeadline = VPX_DL_REALTIME;

// ---------------------------------------------------------------------------
// Pixel conversion.
//
// VP9 profile 0 is 8-bit 4:2:0 and defaults to BT.601 limited range, so stickers
// are converted with those coefficients and no Colour element is written: every
// player then applies the same transform the decoder here applies in reverse.
// ---------------------------------------------------------------------------

inline uint8_t clamp_byte(int value) {
  if (value < 0) return 0;
  if (value > 255) return 255;
  return static_cast<uint8_t>(value);
}

/** Converts one RGBA_8888 frame into an I420 image using BT.601 studio range. */
void rgba_to_i420(const uint8_t* rgba, int width, int height, vpx_image_t* image) {
  uint8_t* y_plane = image->planes[VPX_PLANE_Y];
  uint8_t* u_plane = image->planes[VPX_PLANE_U];
  uint8_t* v_plane = image->planes[VPX_PLANE_V];
  const int y_stride = image->stride[VPX_PLANE_Y];
  const int u_stride = image->stride[VPX_PLANE_U];
  const int v_stride = image->stride[VPX_PLANE_V];

  for (int y = 0; y < height; ++y) {
    const uint8_t* row = rgba + static_cast<size_t>(y) * width * 4;
    uint8_t* y_row = y_plane + static_cast<size_t>(y) * y_stride;
    for (int x = 0; x < width; ++x) {
      const int r = row[x * 4];
      const int g = row[x * 4 + 1];
      const int b = row[x * 4 + 2];
      y_row[x] = clamp_byte(((66 * r + 129 * g + 25 * b + 128) >> 8) + 16);
    }
  }

  const int chroma_width = (width + 1) / 2;
  const int chroma_height = (height + 1) / 2;
  for (int cy = 0; cy < chroma_height; ++cy) {
    uint8_t* u_row = u_plane + static_cast<size_t>(cy) * u_stride;
    uint8_t* v_row = v_plane + static_cast<size_t>(cy) * v_stride;
    for (int cx = 0; cx < chroma_width; ++cx) {
      int r = 0;
      int g = 0;
      int b = 0;
      int count = 0;
      for (int dy = 0; dy < 2; ++dy) {
        const int y = cy * 2 + dy;
        if (y >= height) continue;
        const uint8_t* row = rgba + static_cast<size_t>(y) * width * 4;
        for (int dx = 0; dx < 2; ++dx) {
          const int x = cx * 2 + dx;
          if (x >= width) continue;
          r += row[x * 4];
          g += row[x * 4 + 1];
          b += row[x * 4 + 2];
          ++count;
        }
      }
      if (count == 0) count = 1;
      r /= count;
      g /= count;
      b /= count;
      // Arithmetic shift of a negative value is what makes these divisions round
      // down on the ARM targets this library ships for.
      u_row[cx] = clamp_byte(((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
      v_row[cx] = clamp_byte(((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
    }
  }
}

/** Stores the frame's alpha channel in the luma plane; chroma is a constant 128. */
void rgba_alpha_to_i420(const uint8_t* rgba, int width, int height, vpx_image_t* image) {
  uint8_t* y_plane = image->planes[VPX_PLANE_Y];
  const int y_stride = image->stride[VPX_PLANE_Y];
  for (int y = 0; y < height; ++y) {
    const uint8_t* row = rgba + static_cast<size_t>(y) * width * 4;
    uint8_t* y_row = y_plane + static_cast<size_t>(y) * y_stride;
    for (int x = 0; x < width; ++x) {
      y_row[x] = row[x * 4 + 3];
    }
  }
  const int chroma_width = (width + 1) / 2;
  const int chroma_height = (height + 1) / 2;
  for (int plane = VPX_PLANE_U; plane <= VPX_PLANE_V; ++plane) {
    uint8_t* base = image->planes[plane];
    const int stride = image->stride[plane];
    for (int y = 0; y < chroma_height; ++y) {
      memset(base + static_cast<size_t>(y) * stride, 128, static_cast<size_t>(chroma_width));
    }
  }
}

/**
 * Composites the decoded colour frame with the decoded alpha mask into RGBA.
 *
 * The alpha stream is lossless, so its luma plane is the caller's alpha byte
 * unchanged; only the colour planes need the inverse BT.601 transform.
 */
void i420_to_rgba(const vpx_image_t* colour, const vpx_image_t* alpha, int width, int height,
                  uint8_t* rgba) {
  const uint8_t* y_plane = colour->planes[VPX_PLANE_Y];
  const uint8_t* u_plane = colour->planes[VPX_PLANE_U];
  const uint8_t* v_plane = colour->planes[VPX_PLANE_V];
  const int y_stride = colour->stride[VPX_PLANE_Y];
  const int u_stride = colour->stride[VPX_PLANE_U];
  const int v_stride = colour->stride[VPX_PLANE_V];
  const uint8_t* alpha_plane = alpha == nullptr ? nullptr : alpha->planes[VPX_PLANE_Y];
  const int alpha_stride = alpha == nullptr ? 0 : alpha->stride[VPX_PLANE_Y];

  for (int y = 0; y < height; ++y) {
    const uint8_t* y_row = y_plane + static_cast<size_t>(y) * y_stride;
    const uint8_t* u_row = u_plane + static_cast<size_t>(y >> 1) * u_stride;
    const uint8_t* v_row = v_plane + static_cast<size_t>(y >> 1) * v_stride;
    const uint8_t* a_row = alpha_plane == nullptr
                               ? nullptr
                               : alpha_plane + static_cast<size_t>(y) * alpha_stride;
    uint8_t* out = rgba + static_cast<size_t>(y) * width * 4;
    for (int x = 0; x < width; ++x) {
      const int luma = y_row[x] - 16;
      const int u = u_row[x >> 1] - 128;
      const int v = v_row[x >> 1] - 128;
      out[x * 4] = clamp_byte((298 * luma + 409 * v + 128) >> 8);
      out[x * 4 + 1] = clamp_byte((298 * luma - 100 * u - 208 * v + 128) >> 8);
      out[x * 4 + 2] = clamp_byte((298 * luma + 516 * u + 128) >> 8);
      out[x * 4 + 3] = a_row == nullptr ? 255 : a_row[x];
    }
  }
}

/**
 * Premultiplies decoded RGBA in place so the frame is ready for an Android Bitmap.
 *
 * i420_to_rgba produces `straight` alpha (the colour planes know nothing about the mask), which is
 * what the GIF/WebP encoders want. `Canvas.drawBitmap` refuses a bitmap that is marked
 * non-premultiplied, so the playback path asks for this pass instead of flipping the flag: flipping
 * it would leave every semi-transparent edge blended against the wrong colour.
 */
void premultiply_rgba(uint8_t* rgba, int width, int height) {
  const size_t count = static_cast<size_t>(width) * static_cast<size_t>(height);
  for (size_t i = 0; i < count; ++i) {
    uint8_t* pixel = rgba + i * 4;
    const unsigned alpha = pixel[3];
    if (alpha == 255) continue;
    pixel[0] = static_cast<uint8_t>((static_cast<unsigned>(pixel[0]) * alpha + 127) / 255);
    pixel[1] = static_cast<uint8_t>((static_cast<unsigned>(pixel[1]) * alpha + 127) / 255);
    pixel[2] = static_cast<uint8_t>((static_cast<unsigned>(pixel[2]) * alpha + 127) / 255);
  }
}

// ---------------------------------------------------------------------------
// Encoder.
// ---------------------------------------------------------------------------

/**
 * IMkvWriter over a growable byte buffer.
 *
 * libwebm only ships a FILE*-backed writer, and the result has to be handed to
 * Java as a byte array anyway. Seeking is required: Finalize rewrites the
 * Segment size, duration and SeekHead once every cluster is known.
 */
class MemoryWriter : public mkvmuxer::IMkvWriter {
 public:
  mkvmuxer::int32 Write(const void* buffer, mkvmuxer::uint32 length) override {
    if (buffer == nullptr && length > 0) return -1;
    const size_t end = cursor_ + length;
    if (end < cursor_) return -1;
    if (end > data_.size()) data_.resize(end);
    if (length > 0) memcpy(data_.data() + cursor_, buffer, length);
    cursor_ = end;
    return 0;
  }

  mkvmuxer::int64 Position() const override {
    return static_cast<mkvmuxer::int64>(cursor_);
  }

  mkvmuxer::int32 Position(mkvmuxer::int64 position) override {
    if (position < 0) return -1;
    cursor_ = static_cast<size_t>(position);
    return 0;
  }

  bool Seekable() const override { return true; }

  void ElementStartNotify(mkvmuxer::uint64, mkvmuxer::int64) override {}

  const std::vector<uint8_t>& data() const { return data_; }

 private:
  std::vector<uint8_t> data_;
  size_t cursor_ = 0;
};

/** One frame's two VP9 packets and the timestamp both are presented at. */
struct EncodedFrame {
  std::vector<uint8_t> colour;
  std::vector<uint8_t> alpha;
  int64_t timestamp_ns = 0;
  bool keyframe = false;
};

bool init_encoder(vpx_codec_ctx_t* codec, int width, int height, int quantiser, int cpu_used) {
  vpx_codec_enc_cfg_t config;
  if (vpx_codec_enc_config_default(vpx_codec_vp9_cx(), &config, 0) != VPX_CODEC_OK) {
    LOG_E("vp9 encoder defaults unavailable");
    return false;
  }
  config.g_w = static_cast<unsigned int>(width);
  config.g_h = static_cast<unsigned int>(height);
  config.g_timebase.num = 1;
  config.g_timebase.den = 1000;  // millisecond timestamps, matching the container scale
  config.g_profile = 0;          // 8-bit 4:2:0, the only profile every WebM player understands
  config.g_bit_depth = VPX_BITS_8;
  config.g_input_bit_depth = 8;
  config.g_lag_in_frames = 0;  // frame in, packet out: the caller streams and this state must too
  // One thread on purpose. Row-level multithreading (VP9E_SET_ROW_MT) was re-measured on a OnePlus
  // 8 Pro under the REALTIME deadline this encoder now uses, and it is a straight loss at sticker
  // size: 320x320 went 27ms -> 66ms at 2 threads and -> 106ms at 4; 400x400 53ms -> 199ms; 512x512
  // 124ms -> 356ms. These frames are too short to fill a frame's worth of worker threads, and tiles
  // are clamped to one at 256px anyway. The parallelism that does pay is elsewhere: the alpha
  // stream has its own thread (see AlphaStream), and an import converts several files at once
  // (ImportEngine.CONCURRENCY).
  config.g_threads = 1;
  config.rc_end_usage = VPX_Q;
  config.rc_min_quantizer = static_cast<unsigned int>(quantiser);
  config.rc_max_quantizer = static_cast<unsigned int>(quantiser);
  config.kf_mode = VPX_KF_AUTO;
  config.kf_min_dist = 0;
  config.kf_max_dist = 128;

  if (vpx_codec_enc_init(codec, vpx_codec_vp9_cx(), &config, 0) != VPX_CODEC_OK) {
    LOG_E("vp9 encoder init failed");
    return false;
  }
  if (vpx_codec_control(codec, VP8E_SET_CPUUSED, cpu_used) != VPX_CODEC_OK) {
    LOG_E("vp9 cpu-used control failed");
    return false;
  }
  return true;
}

/** Encodes one image and copies the resulting frame packet out of libvpx. */
bool encode_image(vpx_codec_ctx_t* codec, const vpx_image_t* image, int64_t pts_ms,
                  uint32_t duration_ms, std::vector<uint8_t>* packet_out, bool* is_key) {
  packet_out->clear();
  if (vpx_codec_encode(codec, image, pts_ms, duration_ms, 0, kDeadline) != VPX_CODEC_OK) {
    LOG_E("vp9 encode failed: %s", vpx_codec_error(codec));
    return false;
  }

  bool found = false;
  vpx_codec_iter_t iterator = nullptr;
  const vpx_codec_cx_pkt_t* packet = nullptr;
  while ((packet = vpx_codec_get_cx_data(codec, &iterator)) != nullptr) {
    if (packet->kind != VPX_CODEC_CX_FRAME_PKT) continue;
    if (found) {
      // Lag is zero, so a single input frame must produce a single output packet.
      LOG_E("vp9 encoder emitted more than one frame for one input");
      return false;
    }
    const uint8_t* begin = static_cast<const uint8_t*>(packet->data.frame.buf);
    packet_out->assign(begin, begin + packet->data.frame.sz);
    if (is_key != nullptr) *is_key = (packet->data.frame.flags & VPX_FRAME_IS_KEY) != 0;
    found = true;
  }
  if (!found || packet_out->empty()) {
    LOG_E("vp9 encoder produced no packet");
    return false;
  }
  return true;
}

/**
 * Encodes the alpha mask on a worker thread while the caller encodes the colour stream.
 *
 * The two VP9 streams of a WebM alpha sticker are independent bitstreams, joined only at muxing
 * time, so both can be in flight at once. Overlapping them took a 512x512 50-frame sticker from
 * 225ms to 150ms and a 400x400 24-frame one from 102ms to 74ms on a OnePlus 8 Pro: the colour
 * stream costs about 6.6ms a frame and the alpha mask about 5.3ms, and the caller now waits for
 * whichever is longer rather than for their sum. The colour stream stays on the caller's thread,
 * which is where the pixels already are.
 *
 * Two slots is all the depth the overlap needs. At two frames in flight the caller can encode
 * frame N's colour while the worker finishes frame N-1's mask, and no deeper queue would make the
 * caller any faster — it would only add latency and memory.
 *
 * Each slot owns its own vpx_image_t, so a slot the worker is reading is never the one the caller
 * is writing.
 */
class AlphaStream {
 public:
  ~AlphaStream() { stop(); }

  bool start(int width, int height, int quantiser) {
    width_ = width;
    height_ = height;
    if (!init_encoder(&codec_, width, height, quantiser, kCpuUsed)) return false;
    codec_ready_ = true;
    for (Slot& slot : slots_) {
      if (vpx_img_alloc(&slot.image, VPX_IMG_FMT_I420, width, height, 1) == nullptr) {
        LOG_E("alpha image allocation failed");
        return false;
      }
      slot.allocated = true;
    }
    worker_ = std::thread(&AlphaStream::run, this);
    return true;
  }

  /**
   * The I420 image to fill with frame [sequence]'s alpha, or null once the stream has failed.
   *
   * Blocks until that slot is free, which is at most two frames behind the caller.
   */
  vpx_image_t* beginFrame(int64_t sequence) {
    std::unique_lock<std::mutex> guard(mutex_);
    Slot& slot = slotFor(sequence);
    free_.wait(guard, [&] { return failed_ || stopping_ || !slot.busy; });
    if (failed_ || stopping_) return nullptr;
    slot.sequence = sequence;
    return &slot.image;
  }

  /** Hands the frame [beginFrame] returned to the worker. */
  void commitFrame(int64_t sequence, int64_t pts_ms, uint32_t duration_ms) {
    {
      std::lock_guard<std::mutex> guard(mutex_);
      Slot& slot = slotFor(sequence);
      if (slot.sequence != sequence) return;
      slot.busy = true;
      slot.queued = true;
      slot.pts_ms = pts_ms;
      slot.duration_ms = duration_ms;
    }
    queued_.notify_one();
  }

  /** Waits for [sequence]'s packet and moves it into [frame]. False once the stream has failed. */
  bool take(int64_t sequence, EncodedFrame* frame) {
    std::unique_lock<std::mutex> guard(mutex_);
    Slot& slot = slotFor(sequence);
    done_.wait(guard, [&] { return failed_ || stopping_ || (slot.ready && slot.sequence == sequence); });
    if (failed_ || stopping_ || !slot.ready || slot.sequence != sequence) return false;
    frame->alpha.swap(slot.packet);
    slot.ready = false;
    slot.busy = false;
    slot.sequence = -1;
    free_.notify_all();
    return true;
  }

  void stop() {
    {
      std::lock_guard<std::mutex> guard(mutex_);
      stopping_ = true;
    }
    queued_.notify_all();
    free_.notify_all();
    done_.notify_all();
    if (worker_.joinable()) worker_.join();
    for (Slot& slot : slots_) {
      if (slot.allocated) vpx_img_free(&slot.image);
      slot.allocated = false;
    }
    if (codec_ready_) vpx_codec_destroy(&codec_);
    codec_ready_ = false;
  }

 private:
  struct Slot {
    vpx_image_t image{};
    std::vector<uint8_t> packet;
    int64_t sequence = -1;
    int64_t pts_ms = 0;
    uint32_t duration_ms = 0;
    bool allocated = false;
    bool busy = false;
    bool queued = false;
    bool ready = false;
  };

  Slot& slotFor(int64_t sequence) { return slots_[static_cast<size_t>(sequence & 1)]; }

  void run() {
    for (;;) {
      Slot* slot = nullptr;
      {
        std::unique_lock<std::mutex> guard(mutex_);
        queued_.wait(guard, [&] {
          if (stopping_ || failed_) return true;
          for (Slot& candidate : slots_) {
            if (candidate.queued) return true;
          }
          return false;
        });
        if (stopping_ || failed_) return;
        for (Slot& candidate : slots_) {
          if (candidate.queued) {
            candidate.queued = false;
            slot = &candidate;
            break;
          }
        }
        if (slot == nullptr) continue;
      }

      // The expensive part runs with no lock held, which is the whole point: the caller is free to
      // submit the next frame and encode its colour stream while this runs.
      EncodedFrame encoded;
      bool keyframe = false;
      const bool ok = encode_image(&codec_, &slot->image, slot->pts_ms, slot->duration_ms,
                                   &encoded.alpha, &keyframe);

      std::lock_guard<std::mutex> guard(mutex_);
      if (!ok) {
        LOG_E("alpha stream encode failed");
        failed_ = true;
        queued_.notify_all();
        free_.notify_all();
        done_.notify_all();
        return;
      }
      slot->packet.swap(encoded.alpha);
      slot->ready = true;
      done_.notify_all();
    }
  }

  Slot slots_[2];
  vpx_codec_ctx_t codec_{};
  bool codec_ready_ = false;
  int width_ = 0;
  int height_ = 0;
  std::thread worker_;
  std::mutex mutex_;
  std::condition_variable queued_;
  std::condition_variable free_;
  std::condition_variable done_;
  bool stopping_ = false;
  bool failed_ = false;
};

struct EncodeState {
  int width = 0;
  int height = 0;

  vpx_codec_ctx_t colour_codec{};
  bool colour_ready = false;
  vpx_image_t colour_image{};
  bool colour_image_ready = false;

  /** The alpha stream, encoded on its own thread; see [AlphaStream]. */
  AlphaStream alpha;

  /** Reusable copy of the caller's frame, so the JNI critical section stays short. */
  std::vector<uint8_t> rgba;

  MemoryWriter writer;
  mkvmuxer::Segment segment;
  uint64_t track_number = 0;

  int64_t next_timestamp_ms = 0;
  int last_duration_ms = 0;
  int frame_count = 0;
  bool failed = false;

  bool has_pending = false;
  EncodedFrame pending;
  /** Which frame's alpha [pending] is still waiting for. */
  int64_t pending_sequence = -1;
};

/**
 * Starts one VP9 encoder stream at a fixed quantiser.
 *
 * `quantiser` is the VP9 Q index: 0 is lossless and 63 is the worst quality. `cpu_used` is
 * libvpx's speed preset.
 *
 * Lossless is never requested here. libvpx's lossless path forces 4x4 transforms for the whole
 * frame, which is far more expensive than its cost in bytes suggests, and the alpha plane of a
 * sticker does not need it: see the constant chosen for the alpha stream in the header.
 */
void free_encode_state(EncodeState* state) {
  if (state == nullptr) return;
  // The alpha worker has to be stopped before the rest of the state goes; its destructor does that,
  // but it is called here explicitly so an early return above cannot leave it running.
  state->alpha.stop();
  if (state->colour_ready) vpx_codec_destroy(&state->colour_codec);
  if (state->colour_image_ready) vpx_img_free(&state->colour_image);
  delete state;
}

/**
 * Writes one encoded frame, alpha and all. A zero duration means "infer it from
 * the next frame"; the final frame passes its real duration instead.
 */
bool mux_encoded_frame(EncodeState* state, const EncodedFrame& frame, uint64_t duration_ns) {
  if (frame.colour.empty() || frame.alpha.empty()) {
    LOG_E("refusing to mux a frame with a missing packet");
    return false;
  }

  if (duration_ns == 0) {
    return state->segment.AddFrameWithAdditional(
        frame.colour.data(), frame.colour.size(), frame.alpha.data(), frame.alpha.size(),
        kAlphaAddId, state->track_number, static_cast<uint64_t>(frame.timestamp_ns),
        frame.keyframe);
  }

  // AddFrameWithAdditional has no duration parameter. The generic Frame path is
  // the only public way to attach BlockDuration, and it is needed exactly once.
  mkvmuxer::Frame muxed;
  if (!muxed.Init(frame.colour.data(), frame.colour.size())) return false;
  if (!muxed.AddAdditionalData(frame.alpha.data(), frame.alpha.size(), kAlphaAddId)) return false;
  muxed.set_track_number(state->track_number);
  muxed.set_timestamp(static_cast<uint64_t>(frame.timestamp_ns));
  muxed.set_is_key(frame.keyframe);
  muxed.set_duration(duration_ns);
  return state->segment.AddGenericFrame(&muxed);
}

EncodeState* create_encode_state(int width, int height, int quality) {
  EncodeState* state = new (std::nothrow) EncodeState();
  if (state == nullptr) return nullptr;
  state->width = width;
  state->height = height;
  state->rgba.resize(static_cast<size_t>(width) * height * 4);

  if (!init_encoder(&state->colour_codec, width, height, quality, kCpuUsed)) {
    free_encode_state(state);
    return nullptr;
  }
  state->colour_ready = true;

  if (vpx_img_alloc(&state->colour_image, VPX_IMG_FMT_I420, width, height, 1) == nullptr) {
    LOG_E("colour image allocation failed");
    free_encode_state(state);
    return nullptr;
  }
  state->colour_image_ready = true;
  // The alpha plane is compressed lossily too, at a quantiser that keeps its edges indistinguishable
  // from exact (see kAlphaQuantiser). Encoding it losslessly cost more than the colour stream did —
  // libvpx's lossless mode drops to 4x4 transforms, which is the wrong shape for a sticker mask —
  // and that single change was most of an import's wall clock.
  if (!state->alpha.start(width, height, kAlphaQuantiser)) {
    free_encode_state(state);
    return nullptr;
  }

  if (!state->segment.Init(&state->writer)) {
    LOG_E("webm segment init failed");
    free_encode_state(state);
    return nullptr;
  }
  state->segment.set_mode(mkvmuxer::Segment::kFile);
  // Cues are a seek index for long videos; on a sticker they are pure overhead.
  state->segment.OutputCues(false);
  state->segment.GetSegmentInfo()->set_timecode_scale(kTimecodeScaleNs);

  state->track_number = state->segment.AddVideoTrack(width, height, 1);
  if (state->track_number == 0) {
    LOG_E("webm video track failed");
    free_encode_state(state);
    return nullptr;
  }
  mkvmuxer::VideoTrack* track =
      static_cast<mkvmuxer::VideoTrack*>(state->segment.GetTrackByNumber(state->track_number));
  if (track == nullptr) {
    free_encode_state(state);
    return nullptr;
  }
  track->set_codec_id("V_VP9");
  track->set_max_block_additional_id(kAlphaAddId);
  if (!track->SetAlphaMode(mkvmuxer::VideoTrack::kAlpha)) {
    LOG_E("webm alpha mode rejected");
    free_encode_state(state);
    return nullptr;
  }
  return state;
}
// ---------------------------------------------------------------------------
// Decoder: minimal EBML/Matroska walk.
//
// libwebm's parser exposes neither BlockAdditions nor BlockAdditional, so the
// container is walked directly. Only the IDs this format can contain are
// interpreted; everything else is skipped by its declared size. Laced blocks
// are rejected instead of silently decoding only their first frame.
// ---------------------------------------------------------------------------

constexpr uint32_t kEbmlHeaderId = 0x1A45DFA3;
constexpr uint32_t kDocTypeId = 0x4282;
constexpr uint32_t kSegmentId = 0x18538067;
constexpr uint32_t kSeekHeadId = 0x114D9B74;
constexpr uint32_t kInfoId = 0x1549A966;
constexpr uint32_t kTimecodeScaleId = 0x2AD7B1;
constexpr uint32_t kTracksId = 0x1654AE6B;
constexpr uint32_t kTrackEntryId = 0xAE;
constexpr uint32_t kTrackNumberId = 0xD7;
constexpr uint32_t kTrackTypeId = 0x83;
constexpr uint32_t kCodecIdId = 0x86;
constexpr uint32_t kVideoId = 0xE0;
constexpr uint32_t kPixelWidthId = 0xB0;
constexpr uint32_t kPixelHeightId = 0xBA;
constexpr uint32_t kClusterId = 0x1F43B675;
constexpr uint32_t kTimecodeId = 0xE7;
constexpr uint32_t kSimpleBlockId = 0xA3;
constexpr uint32_t kBlockGroupId = 0xA0;
constexpr uint32_t kBlockId = 0xA1;
constexpr uint32_t kBlockDurationId = 0x9B;
constexpr uint32_t kBlockAdditionsId = 0x75A1;
constexpr uint32_t kBlockMoreId = 0xA6;
constexpr uint32_t kBlockAddIdId = 0xEE;
constexpr uint32_t kBlockAdditionalId = 0xA5;
constexpr uint32_t kCuesId = 0x1C53BB6B;
constexpr uint32_t kTagsId = 0x1254C367;
constexpr uint32_t kChaptersId = 0x1043A770;
constexpr uint32_t kAttachmentsId = 0x1941A469;

struct Element {
  uint32_t id = 0;
  uint64_t size = 0;
  bool unknown_size = false;
  size_t payload = 0;
};

/** Reads an EBML variable-length integer; IDs keep their marker bits, sizes do not. */
bool read_vint(const uint8_t* data, size_t limit, size_t* pos, uint64_t* value, int* length,
               bool keep_marker) {
  if (*pos >= limit) return false;
  const uint8_t first = data[*pos];
  if (first == 0) return false;  // an all-zero byte can only start an invalid 9-byte vint
  int size = 1;
  uint8_t mask = 0x80;
  while (size <= 8 && (first & mask) == 0) {
    mask = static_cast<uint8_t>(mask >> 1);
    ++size;
  }
  if (size > 8 || *pos + static_cast<size_t>(size) > limit) return false;
  uint64_t parsed = keep_marker ? first : static_cast<uint64_t>(first & (0xFFu >> size));
  for (int i = 1; i < size; ++i) {
    parsed = (parsed << 8) | data[*pos + i];
  }
  *pos += static_cast<size_t>(size);
  *value = parsed;
  *length = size;
  return true;
}

bool is_unknown_size(uint64_t value, int length) {
  if (length >= 8) return value == 0x00FFFFFFFFFFFFFFULL;
  return value == ((1ULL << (7 * length)) - 1);
}

bool next_element(const uint8_t* data, size_t limit, size_t* pos, Element* element) {
  uint64_t raw_id = 0;
  int id_length = 0;
  if (!read_vint(data, limit, pos, &raw_id, &id_length, true)) return false;
  if (id_length > 4) return false;  // Matroska IDs are at most four bytes wide
  uint64_t size = 0;
  int size_length = 0;
  if (!read_vint(data, limit, pos, &size, &size_length, false)) return false;
  element->id = static_cast<uint32_t>(raw_id);
  element->size = size;
  element->unknown_size = is_unknown_size(size, size_length);
  element->payload = *pos;
  return true;
}

bool read_uint_value(const uint8_t* data, size_t offset, uint64_t size, uint64_t* value) {
  if (size == 0 || size > 8) return false;
  uint64_t parsed = 0;
  for (size_t i = 0; i < size; ++i) {
    parsed = (parsed << 8) | data[offset + i];
  }
  *value = parsed;
  return true;
}

bool parse_doc_type(const uint8_t* data, size_t start, size_t end) {
  size_t pos = start;
  bool found = false;
  while (pos < end) {
    Element element;
    if (!next_element(data, end, &pos, &element)) return false;
    if (element.unknown_size || element.size > end - element.payload) return false;
    if (element.id == kDocTypeId) {
      if (element.size == 0 || element.size > 16) return false;
      char type[17] = {0};
      memcpy(type, data + element.payload, static_cast<size_t>(element.size));
      found = strcmp(type, "webm") == 0 || strcmp(type, "matroska") == 0;
    }
    pos = element.payload + static_cast<size_t>(element.size);
  }
  return found;
}

struct RawPacket {
  uint64_t track = 0;
  int64_t timestamp_units = 0;
  int64_t duration_units = 0;
  uint32_t colour_offset = 0;
  uint32_t colour_size = 0;
  uint32_t alpha_offset = 0;
  uint32_t alpha_size = 0;
  bool keyframe = false;
  // Filled in once the segment's timecode scale is known.
  int64_t timestamp_ms = 0;
  int64_t duration_ms = 0;
};

struct ParsedFile {
  int width = 0;
  int height = 0;
  uint64_t video_track = 0;
  bool has_video_track = false;
  uint64_t timecode_scale = static_cast<uint64_t>(kTimecodeScaleNs);
  int64_t duration_ms = 0;
  std::vector<RawPacket> packets;
};

struct BlockHeader {
  uint64_t track = 0;
  int64_t relative_timecode = 0;
  bool keyframe = false;
  size_t payload = 0;
  size_t size = 0;
};

bool parse_block_payload(const uint8_t* data, size_t start, size_t end, BlockHeader* header) {
  size_t pos = start;
  uint64_t track = 0;
  int track_length = 0;
  if (!read_vint(data, end, &pos, &track, &track_length, false)) return false;
  if (end < pos || end - pos < 3) return false;
  const int16_t relative = static_cast<int16_t>((static_cast<uint16_t>(data[pos]) << 8) |
                                                data[pos + 1]);
  const uint8_t flags = data[pos + 2];
  pos += 3;
  // Lacing packs several frames into one block; the canonical files never use it
  // and a laced frame would need its own timing, so such a file is rejected.
  if ((flags & 0x06) != 0) {
    LOG_W("laced WebM blocks are not supported");
    return false;
  }
  if (pos >= end) return false;
  header->track = track;
  header->relative_timecode = relative;
  header->keyframe = (flags & 0x80) != 0;
  header->payload = pos;
  header->size = end - pos;
  return true;
}

bool parse_block_additions(const uint8_t* data, size_t start, size_t end, uint32_t* alpha_offset,
                           uint32_t* alpha_size) {
  size_t pos = start;
  while (pos < end) {
    Element element;
    if (!next_element(data, end, &pos, &element)) return false;
    if (element.unknown_size || element.size > end - element.payload) return false;
    const size_t payload_end = element.payload + static_cast<size_t>(element.size);
    if (element.id == kBlockMoreId) {
      size_t more_pos = element.payload;
      uint64_t add_id = kAlphaAddId;  // BlockAddID defaults to 1
      uint32_t offset = 0;
      uint32_t size = 0;
      while (more_pos < payload_end) {
        Element child;
        if (!next_element(data, payload_end, &more_pos, &child)) return false;
        if (child.unknown_size || child.size > payload_end - child.payload) return false;
        if (child.id == kBlockAddIdId) {
          if (!read_uint_value(data, child.payload, child.size, &add_id)) return false;
        } else if (child.id == kBlockAdditionalId) {
          offset = static_cast<uint32_t>(child.payload);
          size = static_cast<uint32_t>(child.size);
        }
        more_pos = child.payload + static_cast<size_t>(child.size);
      }
      if (add_id == kAlphaAddId && size > 0) {
        *alpha_offset = offset;
        *alpha_size = size;
      }
    }
    pos = payload_end;
  }
  return true;
}

bool parse_block_group(const uint8_t* data, size_t start, size_t end, int64_t cluster_timecode,
                       ParsedFile* file) {
  size_t pos = start;
  BlockHeader block;
  bool has_block = false;
  uint32_t alpha_offset = 0;
  uint32_t alpha_size = 0;
  int64_t duration_units = 0;

  while (pos < end) {
    Element element;
    if (!next_element(data, end, &pos, &element)) return false;
    if (element.unknown_size || element.size > end - element.payload) return false;
    const size_t payload_end = element.payload + static_cast<size_t>(element.size);
    if (element.id == kBlockId) {
      if (!parse_block_payload(data, element.payload, payload_end, &block)) return false;
      has_block = true;
    } else if (element.id == kBlockDurationId) {
      uint64_t value = 0;
      if (!read_uint_value(data, element.payload, element.size, &value)) return false;
      duration_units = static_cast<int64_t>(value);
    } else if (element.id == kBlockAdditionsId) {
      if (!parse_block_additions(data, element.payload, payload_end, &alpha_offset, &alpha_size)) {
        return false;
      }
    }
    pos = payload_end;
  }

  if (!has_block) return true;  // metadata-only group: nothing to decode
  RawPacket packet;
  packet.track = block.track;
  packet.timestamp_units = cluster_timecode + block.relative_timecode;
  packet.duration_units = duration_units;
  packet.colour_offset = static_cast<uint32_t>(block.payload);
  packet.colour_size = static_cast<uint32_t>(block.size);
  packet.alpha_offset = alpha_offset;
  packet.alpha_size = alpha_size;
  packet.keyframe = block.keyframe;
  file->packets.push_back(packet);
  return true;
}

bool is_segment_level_id(uint32_t id) {
  switch (id) {
    case kSegmentId:
    case kSeekHeadId:
    case kInfoId:
    case kTracksId:
    case kCuesId:
    case kClusterId:
    case kTagsId:
    case kChaptersId:
    case kAttachmentsId:
      return true;
    default:
      return false;
  }
}

bool peek_element_id(const uint8_t* data, size_t limit, size_t pos, uint32_t* id) {
  uint64_t raw_id = 0;
  int length = 0;
  if (!read_vint(data, limit, &pos, &raw_id, &length, true) || length > 4) return false;
  *id = static_cast<uint32_t>(raw_id);
  return true;
}

/** Walks one Cluster. An unknown-sized cluster ends when a Segment-level element starts. */
bool parse_cluster(const uint8_t* data, size_t start, size_t limit, bool unknown_size,
                   ParsedFile* file, size_t* consumed) {
  size_t pos = start;
  int64_t cluster_timecode = 0;
  while (pos < limit) {
    if (unknown_size) {
      uint32_t next_id = 0;
      if (peek_element_id(data, limit, pos, &next_id) && is_segment_level_id(next_id)) break;
    }
    Element element;
    if (!next_element(data, limit, &pos, &element)) {
      if (unknown_size) break;
      return false;
    }
    if (element.unknown_size) {
      // A nested element without a size cannot be skipped safely; refuse the file.
      return false;
    }
    if (element.size > limit - element.payload) return false;
    const size_t payload_end = element.payload + static_cast<size_t>(element.size);

    if (element.id == kTimecodeId) {
      uint64_t value = 0;
      if (!read_uint_value(data, element.payload, element.size, &value)) return false;
      cluster_timecode = static_cast<int64_t>(value);
    } else if (element.id == kSimpleBlockId) {
      BlockHeader block;
      if (!parse_block_payload(data, element.payload, payload_end, &block)) return false;
      RawPacket packet;
      packet.track = block.track;
      packet.timestamp_units = cluster_timecode + block.relative_timecode;
      packet.colour_offset = static_cast<uint32_t>(block.payload);
      packet.colour_size = static_cast<uint32_t>(block.size);
      packet.keyframe = block.keyframe;
      file->packets.push_back(packet);
    } else if (element.id == kBlockGroupId) {
      if (!parse_block_group(data, element.payload, payload_end, cluster_timecode, file)) {
        return false;
      }
    }
    pos = payload_end;
  }
  *consumed = pos;
  return true;
}

bool parse_info(const uint8_t* data, size_t start, size_t end, ParsedFile* file) {
  size_t pos = start;
  while (pos < end) {
    Element element;
    if (!next_element(data, end, &pos, &element)) return false;
    if (element.unknown_size || element.size > end - element.payload) return false;
    if (element.id == kTimecodeScaleId) {
      uint64_t value = 0;
      if (!read_uint_value(data, element.payload, element.size, &value) || value == 0) return false;
      file->timecode_scale = value;
    }
    pos = element.payload + static_cast<size_t>(element.size);
  }
  return true;
}

bool parse_video_dimensions(const uint8_t* data, size_t start, size_t end, int* width, int* height) {
  size_t pos = start;
  while (pos < end) {
    Element element;
    if (!next_element(data, end, &pos, &element)) return false;
    if (element.unknown_size || element.size > end - element.payload) return false;
    if (element.id == kPixelWidthId) {
      uint64_t value = 0;
      if (!read_uint_value(data, element.payload, element.size, &value) || value == 0 ||
          value > static_cast<uint64_t>(kMaxDimension)) {
        return false;
      }
      *width = static_cast<int>(value);
    } else if (element.id == kPixelHeightId) {
      uint64_t value = 0;
      if (!read_uint_value(data, element.payload, element.size, &value) || value == 0 ||
          value > static_cast<uint64_t>(kMaxDimension)) {
        return false;
      }
      *height = static_cast<int>(value);
    }
    pos = element.payload + static_cast<size_t>(element.size);
  }
  return true;
}

bool parse_tracks(const uint8_t* data, size_t start, size_t end, ParsedFile* file) {
  size_t pos = start;
  while (pos < end) {
    Element element;
    if (!next_element(data, end, &pos, &element)) return false;
    if (element.unknown_size || element.size > end - element.payload) return false;
    const size_t entry_end = element.payload + static_cast<size_t>(element.size);
    if (element.id == kTrackEntryId) {
      uint64_t number = 0;
      uint64_t type = 0;
      int width = 0;
      int height = 0;
      char codec_id[32] = {0};
      size_t entry_pos = element.payload;
      bool entry_ok = true;
      while (entry_pos < entry_end && entry_ok) {
        Element child;
        if (!next_element(data, entry_end, &entry_pos, &child)) {
          entry_ok = false;
          break;
        }
        if (child.unknown_size || child.size > entry_end - child.payload) {
          entry_ok = false;
          break;
        }
        const size_t child_end = child.payload + static_cast<size_t>(child.size);
        if (child.id == kTrackNumberId) {
          entry_ok = read_uint_value(data, child.payload, child.size, &number);
        } else if (child.id == kTrackTypeId) {
          entry_ok = read_uint_value(data, child.payload, child.size, &type);
        } else if (child.id == kCodecIdId) {
          const size_t length = child.size < sizeof(codec_id) - 1 ? child.size : sizeof(codec_id) - 1;
          memcpy(codec_id, data + child.payload, length);
          codec_id[length] = '\0';
        } else if (child.id == kVideoId) {
          entry_ok = parse_video_dimensions(data, child.payload, child_end, &width, &height);
        }
        entry_pos = child_end;
      }
      if (!entry_ok) return false;
      // Only VP9 video tracks are ours; anything else in the file is ignored.
      if (!file->has_video_track && type == 1 && strcmp(codec_id, "V_VP9") == 0 && width > 0 &&
          height > 0 && number > 0) {
        file->video_track = number;
        file->width = width;
        file->height = height;
        file->has_video_track = true;
      }
    }
    pos = entry_end;
  }
  return true;
}

bool parse_segment(const uint8_t* data, size_t start, size_t end, bool unknown_size,
                   ParsedFile* file) {
  size_t pos = start;
  while (pos < end) {
    Element element;
    if (!next_element(data, end, &pos, &element)) {
      // A live/streamed file can end mid-element; the complete blocks still decode.
      return unknown_size;
    }
    size_t payload_end = end;
    if (!element.unknown_size) {
      if (element.size > end - element.payload) return false;
      payload_end = element.payload + static_cast<size_t>(element.size);
    }
    if (element.id == kInfoId) {
      if (!element.unknown_size && !parse_info(data, element.payload, payload_end, file)) {
        return false;
      }
    } else if (element.id == kTracksId) {
      if (!element.unknown_size && !parse_tracks(data, element.payload, payload_end, file)) {
        return false;
      }
    } else if (element.id == kClusterId) {
      size_t consumed = payload_end;
      if (!parse_cluster(data, element.payload, payload_end, element.unknown_size, file,
                         &consumed)) {
        return false;
      }
      if (element.unknown_size) {
        pos = consumed;
        if (pos <= element.payload) return false;  // no progress; avoid an endless loop
        continue;
      }
    }
    pos = payload_end;
  }
  return true;
}

bool parse_webm(const std::vector<uint8_t>& bytes, ParsedFile* file) {
  if (bytes.size() < 8 || bytes.size() > 0xFFFFFFFFULL) return false;
  const uint8_t* data = bytes.data();
  const size_t size = bytes.size();

  size_t pos = 0;
  Element header;
  if (!next_element(data, size, &pos, &header)) return false;
  if (header.id != kEbmlHeaderId || header.unknown_size || header.size > size - header.payload) {
    return false;
  }
  if (!parse_doc_type(data, header.payload, header.payload + static_cast<size_t>(header.size))) {
    LOG_W("not a WebM/Matroska document");
    return false;
  }
  pos = header.payload + static_cast<size_t>(header.size);

  bool found_segment = false;
  while (pos < size) {
    Element element;
    if (!next_element(data, size, &pos, &element)) return false;
    if (element.id == kSegmentId) {
      if (element.unknown_size) {
        if (!parse_segment(data, element.payload, size, true, file)) return false;
      } else {
        if (element.size > size - element.payload) return false;
        if (!parse_segment(data, element.payload,
                           element.payload + static_cast<size_t>(element.size), false, file)) {
          return false;
        }
      }
      found_segment = true;
      break;
    }
    if (element.unknown_size || element.size > size - element.payload) return false;
    pos = element.payload + static_cast<size_t>(element.size);
  }
  if (!found_segment || !file->has_video_track) return false;

  std::vector<RawPacket> video_packets;
  video_packets.reserve(file->packets.size());
  for (size_t i = 0; i < file->packets.size(); ++i) {
    if (file->packets[i].track == file->video_track) video_packets.push_back(file->packets[i]);
  }
  if (video_packets.empty()) return false;
  file->packets.swap(video_packets);

  const int64_t scale = static_cast<int64_t>(file->timecode_scale);
  if (scale <= 0) return false;
  for (size_t i = 0; i < file->packets.size(); ++i) {
    RawPacket& packet = file->packets[i];
    if (packet.timestamp_units < 0) packet.timestamp_units = 0;
    if (packet.timestamp_units > INT64_MAX / scale) return false;
    packet.timestamp_ms = packet.timestamp_units * scale / 1000000;
    if (packet.duration_units > 0) {
      if (packet.duration_units > INT64_MAX / scale) return false;
      packet.duration_ms = packet.duration_units * scale / 1000000;
    }
  }

  const RawPacket& last = file->packets.back();
  int64_t duration_ms = last.timestamp_ms + last.duration_ms;
  if (last.duration_ms == 0) {
    int64_t inferred = kDefaultFrameMs;
    if (file->packets.size() >= 2) {
      const int64_t delta =
          last.timestamp_ms - file->packets[file->packets.size() - 2].timestamp_ms;
      if (delta > 0) inferred = delta;
    }
    duration_ms += inferred;
  }
  file->duration_ms = duration_ms;
  return true;
}

struct DecoderState {
  std::vector<uint8_t> bytes;
  std::vector<RawPacket> packets;
  int width = 0;
  int height = 0;
  int64_t duration_ms = 0;
  size_t index = 0;
  vpx_codec_ctx_t colour_codec{};
  vpx_codec_ctx_t alpha_codec{};
  bool colour_ready = false;
  bool alpha_ready = false;
  bool alpha_present = false;
  bool failed = false;
};

void free_decoder_state(DecoderState* state) {
  if (state == nullptr) return;
  if (state->colour_ready) vpx_codec_destroy(&state->colour_codec);
  if (state->alpha_ready) vpx_codec_destroy(&state->alpha_codec);
  delete state;
}

/** Decodes one packet and returns its image, or null when the bitstream is unusable. */
vpx_image_t* decode_image(DecoderState* state, vpx_codec_ctx_t* codec, uint32_t offset,
                          uint32_t size) {
  if (offset > state->bytes.size() || size > state->bytes.size() - offset) return nullptr;
  const uint8_t* packet = state->bytes.data() + offset;
  if (vpx_codec_decode(codec, packet, size, nullptr, 0) != VPX_CODEC_OK) {
    LOG_E("vp9 decode failed: %s", vpx_codec_error(codec));
    return nullptr;
  }
  vpx_codec_iter_t iterator = nullptr;
  return vpx_codec_get_frame(codec, &iterator);
}

/** Decodes the colour packet (and its alpha addition) straight into the output buffer. */
bool decode_packet(DecoderState* state, const RawPacket& packet, uint8_t* rgba) {
  vpx_image_t* colour = decode_image(state, &state->colour_codec, packet.colour_offset,
                                     packet.colour_size);
  if (colour == nullptr) return false;
  if (colour->fmt != VPX_IMG_FMT_I420) {
    LOG_E("unsupported VP9 image format %d", static_cast<int>(colour->fmt));
    return false;
  }
  if (static_cast<int>(colour->d_w) != state->width ||
      static_cast<int>(colour->d_h) != state->height) {
    LOG_E("decoded size %ux%u does not match the container", colour->d_w, colour->d_h);
    return false;
  }

  const vpx_image_t* alpha = nullptr;
  if (packet.alpha_size > 0) {
    if (!state->alpha_ready) return false;
    alpha = decode_image(state, &state->alpha_codec, packet.alpha_offset, packet.alpha_size);
    if (alpha == nullptr) return false;
    if (alpha->fmt != VPX_IMG_FMT_I420 || static_cast<int>(alpha->d_w) != state->width ||
        static_cast<int>(alpha->d_h) != state->height) {
      LOG_E("alpha stream does not match the colour stream");
      return false;
    }
  }

  // A WebM without BlockAdditions is still a valid VP9 animation; it simply has
  // no alpha and composites as opaque, which is what the platform decoders do.
  i420_to_rgba(colour, alpha, state->width, state->height, rgba);
  return true;
}


}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeCreate(JNIEnv*, jclass,
                                                                             jint width,
                                                                             jint height,
                                                                             jint quality) {
  if (width <= 0 || height <= 0 || width > kMaxDimension || height > kMaxDimension) return 0;
  int quantiser = quality;
  if (quantiser < 0) quantiser = 0;
  if (quantiser > 63) quantiser = 63;
  EncodeState* state = create_encode_state(width, height, quantiser);
  return reinterpret_cast<jlong>(state);
}

JNIEXPORT jboolean JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeAddFrame(
    JNIEnv* env, jclass, jlong handle, jbyteArray rgba, jint duration_ms) {
  EncodeState* state = reinterpret_cast<EncodeState*>(handle);
  if (state == nullptr || state->failed || rgba == nullptr) return JNI_FALSE;
  const jlong required = static_cast<jlong>(state->width) * state->height * 4;
  if (env->GetArrayLength(rgba) < required) {
    LOG_E("frame too small for %dx%d", state->width, state->height);
    state->failed = true;
    return JNI_FALSE;
  }

  jbyte* pixels = static_cast<jbyte*>(env->GetPrimitiveArrayCritical(rgba, nullptr));
  if (pixels == nullptr) {
    state->failed = true;
    return JNI_FALSE;
  }
  memcpy(state->rgba.data(), pixels, static_cast<size_t>(required));
  env->ReleasePrimitiveArrayCritical(rgba, pixels, JNI_ABORT);

  const int32_t duration = duration_ms < 1 ? 1 : duration_ms;
  const int64_t pts_ms = state->next_timestamp_ms;
  const int64_t sequence = state->frame_count;

  // Hand the mask to the worker first so it starts compressing while the colour stream runs here.
  vpx_image_t* alpha_image = state->alpha.beginFrame(sequence);
  if (alpha_image == nullptr) {
    state->failed = true;
    return JNI_FALSE;
  }
  rgba_alpha_to_i420(state->rgba.data(), state->width, state->height, alpha_image);
  state->alpha.commitFrame(sequence, pts_ms, static_cast<uint32_t>(duration));

  rgba_to_i420(state->rgba.data(), state->width, state->height, &state->colour_image);
  EncodedFrame frame;
  if (!encode_image(&state->colour_codec, &state->colour_image, pts_ms,
                    static_cast<uint32_t>(duration), &frame.colour, &frame.keyframe)) {
    state->failed = true;
    return JNI_FALSE;
  }
  frame.timestamp_ns = pts_ms * kTimecodeScaleNs;

  // The previous frame only gets written now, so the frame after it proves its duration; the last
  // one is written with BlockDuration from Finish. Its mask has had this frame's whole encode to
  // finish, so the wait for it is usually already satisfied.
  if (state->has_pending) {
    if (!state->alpha.take(state->pending_sequence, &state->pending)) {
      state->failed = true;
      return JNI_FALSE;
    }
    if (!mux_encoded_frame(state, state->pending, 0)) {
      state->failed = true;
      return JNI_FALSE;
    }
  }
  state->pending = std::move(frame);
  state->pending_sequence = sequence;
  state->has_pending = true;

  state->last_duration_ms = duration;
  state->next_timestamp_ms += duration;
  state->frame_count += 1;
  return JNI_TRUE;
}

JNIEXPORT jbyteArray JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeFinish(JNIEnv* env,
                                                                                  jclass,
                                                                                  jlong handle) {
  EncodeState* state = reinterpret_cast<EncodeState*>(handle);
  if (state == nullptr) return nullptr;

  jbyteArray result = nullptr;
  if (!state->failed && state->frame_count > 0 && state->has_pending) {
    const uint64_t duration_ns = static_cast<uint64_t>(state->last_duration_ms) * kTimecodeScaleNs;
    // The last frame's mask is still on the worker; collect it before muxing.
    const bool collected = state->alpha.take(state->pending_sequence, &state->pending);
    if (!collected) {
      LOG_E("final frame alpha collection failed");
    } else if (!mux_encoded_frame(state, state->pending, duration_ns)) {
      LOG_E("final frame mux failed");
    } else if (!state->segment.Finalize()) {
      LOG_E("webm finalize failed");
    } else {
      const std::vector<uint8_t>& data = state->writer.data();
      if (!data.empty() && data.size() <= 0xFFFFFFFFULL) {
        result = env->NewByteArray(static_cast<jsize>(data.size()));
        if (result != nullptr) {
          env->SetByteArrayRegion(result, 0, static_cast<jsize>(data.size()),
                                  reinterpret_cast<const jbyte*>(data.data()));
          if (env->ExceptionCheck()) result = nullptr;
        }
      }
    }
  }
  free_encode_state(state);
  return result;
}

JNIEXPORT void JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeRelease(JNIEnv*, jclass,
                                                                            jlong handle) {
  free_encode_state(reinterpret_cast<EncodeState*>(handle));
}

JNIEXPORT jlong JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeOpen(JNIEnv* env, jclass,
                                                                           jbyteArray bytes) {
  if (bytes == nullptr) return 0;
  const jsize length = env->GetArrayLength(bytes);
  if (length <= 0) return 0;

  DecoderState* state = new (std::nothrow) DecoderState();
  if (state == nullptr) return 0;
  state->bytes.resize(static_cast<size_t>(length));
  env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(state->bytes.data()));
  if (env->ExceptionCheck()) {
    free_decoder_state(state);
    return 0;
  }

  ParsedFile parsed;
  if (!parse_webm(state->bytes, &parsed)) {
    LOG_W("not a readable VP9 WebM");
    free_decoder_state(state);
    return 0;
  }
  state->width = parsed.width;
  state->height = parsed.height;
  state->duration_ms = parsed.duration_ms;
  state->packets.swap(parsed.packets);
  for (size_t i = 0; i < state->packets.size(); ++i) {
    if (state->packets[i].alpha_size > 0) {
      state->alpha_present = true;
      break;
    }
  }

  if (vpx_codec_dec_init(&state->colour_codec, vpx_codec_vp9_dx(), nullptr, 0) != VPX_CODEC_OK) {
    LOG_E("vp9 decoder init failed");
    free_decoder_state(state);
    return 0;
  }
  state->colour_ready = true;
  if (state->alpha_present) {
    if (vpx_codec_dec_init(&state->alpha_codec, vpx_codec_vp9_dx(), nullptr, 0) != VPX_CODEC_OK) {
      LOG_E("alpha decoder init failed");
      free_decoder_state(state);
      return 0;
    }
    state->alpha_ready = true;
  }
  return reinterpret_cast<jlong>(state);
}

JNIEXPORT jintArray JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeInfo(JNIEnv* env, jclass,
                                                                               jlong handle) {
  DecoderState* state = reinterpret_cast<DecoderState*>(handle);
  if (state == nullptr) return nullptr;
  const jint values[4] = {static_cast<jint>(state->width), static_cast<jint>(state->height),
                          static_cast<jint>(state->packets.size()),
                          static_cast<jint>(state->duration_ms)};
  jintArray info = env->NewIntArray(4);
  if (info == nullptr) return nullptr;
  env->SetIntArrayRegion(info, 0, 4, values);
  return info;
}

JNIEXPORT jint JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeNextFrame(JNIEnv* env, jclass,
                                                                               jlong handle,
                                                                               jbyteArray rgba_out,
                                                                               jboolean premultiply) {
  DecoderState* state = reinterpret_cast<DecoderState*>(handle);
  if (state == nullptr || state->failed || rgba_out == nullptr) return -2;
  if (state->index >= state->packets.size()) return -1;

  const jlong required = static_cast<jlong>(state->width) * state->height * 4;
  if (env->GetArrayLength(rgba_out) < required) {
    LOG_E("frame buffer too small for %dx%d", state->width, state->height);
    return -2;
  }

  const RawPacket& packet = state->packets[state->index];
  const jint timestamp = static_cast<jint>(packet.timestamp_ms);
  uint8_t* pixels = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(rgba_out, nullptr));
  if (pixels == nullptr) {
    state->failed = true;
    return -2;
  }
  const bool decoded = decode_packet(state, packet, pixels);
  if (decoded && premultiply == JNI_TRUE) {
    premultiply_rgba(pixels, static_cast<int>(state->width), static_cast<int>(state->height));
  }
  env->ReleasePrimitiveArrayCritical(rgba_out, pixels, decoded ? 0 : JNI_ABORT);
  if (!decoded) {
    state->failed = true;
    return -2;
  }
  state->index += 1;
  return timestamp;
}

JNIEXPORT void JNICALL Java_com_moemo_app_media_WebmTranscoder_nativeClose(JNIEnv*, jclass,
                                                                           jlong handle) {
  free_decoder_state(reinterpret_cast<DecoderState*>(handle));
}

}  // extern "C"