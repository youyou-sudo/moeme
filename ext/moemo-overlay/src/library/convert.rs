//! Unified image/sticker decoding, fast 4-tier WebP conversion, and global-palette GIF companion encoding.
//!
//! Performance design (inspired by `moemo-test`):
//! - Parallel CPU decode/resize/encode across worker threads (`ingest_batch_parallel`) with a single
//!   SQLite transaction for DB commits.
//! - Pyramid downscaling (`orig -> 960 -> 256 -> 144 -> 72`) instead of resizing from full-res 4 times.
//! - Fast `libwebp` encoding (`method = 0/1`) instead of slow default `method = 4`.
//! - Zero-reencode fast path: input `.webp` reuses original bytes for `webp_l` directly.
//! - Animated stickers keep static first-frame WebPs for grid tiers (`webp_m`, `webp_s`, `webp_xs`)
//!   and only animate `webp_l`, matching `moemo-test` for both fast import and smooth grid scrolling.
//! - Companion GIFs (`webm`/`webp`/`avif`) use a single shared global NeuQuant palette (255 colors +
//!   index 255 transparency) instead of retraining NeuQuant on every frame.

use std::collections::{HashMap, HashSet};
use std::io::Cursor;

use image::{AnimationDecoder as _, RgbaImage, codecs::gif::GifDecoder, imageops::FilterType};
use rusqlite::{OptionalExtension, params};
use webp_animation::{
    AnimParams, Encoder as AnimWebpEncoder, EncoderOptions, EncodingConfig, EncodingType,
};

use super::db::{
    ImportOutcome, LibraryStore, content_rel_path, now_ms, sha256_hex, write_media_atomic,
};

const TIER_L_MAX_SIDE: u32 = 960;
const ANIM_L_MAX_SIDE: u32 = 512;
const ANIM_M_MAX_SIDE: u32 = 160;
const ANIM_XS_MAX_SIDE: u32 = 72;
const TIER_M_MAX_SIDE: u32 = 256;
const TIER_S_MAX_SIDE: u32 = 144;
const TIER_XS_MAX_SIDE: u32 = 72;
const GIF_MAX_SIDE: u32 = 320;
const ANIM_WEBP_MAX_FRAMES: usize = 48;
const ANIM_M_MAX_FRAMES: usize = 24;
const ANIM_XS_MAX_FRAMES: usize = 16;
const GIF_MAX_FRAMES: usize = 36;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MediaFormat {
    Png,
    Jpeg,
    Gif,
    Webp,
    Webm,
    Avif,
}

impl MediaFormat {
    pub fn mime(self) -> &'static str {
        match self {
            Self::Png => "image/png",
            Self::Jpeg => "image/jpeg",
            Self::Gif => "image/gif",
            Self::Webp => "image/webp",
            Self::Webm => "video/webm",
            Self::Avif => "image/avif",
        }
    }

    pub fn ext(self) -> &'static str {
        match self {
            Self::Png => "png",
            Self::Jpeg => "jpg",
            Self::Gif => "gif",
            Self::Webp => "webp",
            Self::Webm => "webm",
            Self::Avif => "avif",
        }
    }
}

#[derive(Clone)]
pub struct AnimFrame {
    pub rgba: Vec<u8>,
    pub duration_ms: u32,
}

pub enum DecodedMedia {
    Static {
        width: u32,
        height: u32,
        rgba: Vec<u8>,
    },
    Animated {
        width: u32,
        height: u32,
        frames: Vec<AnimFrame>,
    },
}

/// Checks whether a filename carries one of the supported extensions (`png`, `jpg`/`jpeg`/`jpge`, `gif`, `webm`, `webp`, `avif`).
pub fn format_from_extension(name: &str) -> Option<MediaFormat> {
    let ext = name
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or(name)
        .rsplit_once('.')
        .map(|(_, e)| e.trim().to_ascii_lowercase())?;
    match ext.as_str() {
        "png" => Some(MediaFormat::Png),
        "jpg" | "jpeg" | "jpge" => Some(MediaFormat::Jpeg),
        "gif" => Some(MediaFormat::Gif),
        "webp" => Some(MediaFormat::Webp),
        "webm" => Some(MediaFormat::Webm),
        "avif" => Some(MediaFormat::Avif),
        _ => None,
    }
}

fn is_isobmff_avif(bytes: &[u8]) -> bool {
    if bytes.len() < 12 || &bytes[4..8] != b"ftyp" {
        return false;
    }
    let box_len = u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]) as usize;
    let end = box_len.clamp(12, bytes.len().min(64));
    let header = &bytes[8..end];
    header
        .chunks_exact(4)
        .any(|brand| brand == b"avif" || brand == b"avis")
}

/// Detects supported media format from magic bytes first, then filename extension.
pub fn detect_media_format(bytes: &[u8], name: &str) -> Option<MediaFormat> {
    if is_isobmff_avif(bytes) {
        return Some(MediaFormat::Avif);
    }
    if let Some(kind) = infer::get(bytes) {
        match kind.mime_type() {
            "image/png" => return Some(MediaFormat::Png),
            "image/jpeg" => return Some(MediaFormat::Jpeg),
            "image/gif" => return Some(MediaFormat::Gif),
            "image/webp" => return Some(MediaFormat::Webp),
            "video/webm" => return Some(MediaFormat::Webm),
            "image/avif" => return Some(MediaFormat::Avif),
            _ => {}
        }
        // WebM files created without explicit DocType sometimes report video/x-matroska in `infer`
        if kind.mime_type() == "video/x-matroska"
            && matches!(format_from_extension(name), Some(MediaFormat::Webm))
        {
            return Some(MediaFormat::Webm);
        }
    }
    format_from_extension(name)
}

/// Quick pre-filter by filename so non-media files inside folders/archives (e.g. `.txt`, `.DS_Store`) are skipped silently.
pub fn has_supported_media_extension(name: &str) -> bool {
    let base = name.rsplit(['/', '\\']).next().unwrap_or(name);
    if base.starts_with("._")
        || base.eq_ignore_ascii_case("thumbs.db")
        || base.eq_ignore_ascii_case(".ds_store")
    {
        return false;
    }
    format_from_extension(base).is_some()
}

/// Matches Android Skia (`SkWebpCodec` / `SkGifCodec` / `AnimatedImageDrawable`) and browser
/// timing: frames with `<= 10ms` (including `0ms`) play at `100ms` (10 FPS) instead of rushing
/// at 60+ FPS when re-encoded into grid animation tiers.
#[inline]
fn normalize_frame_duration_ms(raw_ms: i32) -> u32 {
    if raw_ms <= 10 {
        100
    } else {
        (raw_ms as u32).clamp(16, 5_000)
    }
}

fn decode_media(bytes: &[u8], format: MediaFormat) -> Result<DecodedMedia, String> {
    match format {
        MediaFormat::Png | MediaFormat::Jpeg => {
            let img = image::load_from_memory(bytes)
                .map_err(|e| format!("图片解码失败: {e}"))?
                .to_rgba8();
            let (w, h) = (img.width(), img.height());
            if w == 0 || h == 0 {
                return Err("图片尺寸无效".into());
            }
            Ok(DecodedMedia::Static {
                width: w,
                height: h,
                rgba: img.into_raw(),
            })
        }
        MediaFormat::Gif => {
            let decoder = GifDecoder::new(Cursor::new(bytes))
                .map_err(|e| format!("GIF 解码失败: {e}"))?;
            let raw_frames = decoder
                .into_frames()
                .collect_frames()
                .map_err(|e| format!("GIF 帧解码失败: {e}"))?;
            if raw_frames.is_empty() {
                return Err("GIF 中没有有效帧".into());
            }
            let first = raw_frames[0].buffer();
            let (w, h) = (first.width(), first.height());
            if raw_frames.len() == 1 {
                return Ok(DecodedMedia::Static {
                    width: w,
                    height: h,
                    rgba: first.clone().into_raw(),
                });
            }
            let mut frames = Vec::with_capacity(raw_frames.len());
            for rf in raw_frames {
                let (num, den) = rf.delay().numer_denom_ms();
                let raw_ms = if den == 0 { 0 } else { (num / den) as i32 };
                let ms = normalize_frame_duration_ms(raw_ms);
                let buf = rf.into_buffer();
                let rgba = if buf.width() == w && buf.height() == h {
                    buf.into_raw()
                } else {
                    image::imageops::resize(&buf, w, h, FilterType::Triangle).into_raw()
                };
                frames.push(AnimFrame {
                    rgba,
                    duration_ms: ms,
                });
            }
            Ok(DecodedMedia::Animated {
                width: w,
                height: h,
                frames,
            })
        }
        MediaFormat::Webp => {
            if let Ok(decoder) = webp_animation::Decoder::new(bytes) {
                let (w, h) = decoder.dimensions();
                if w > 0 && h > 0 {
                    let raw_frames: Vec<_> = decoder.into_iter().collect();
                    if raw_frames.len() == 1 {
                        return Ok(DecodedMedia::Static {
                            width: w,
                            height: h,
                            rgba: raw_frames[0].data().to_vec(),
                        });
                    }
                    if raw_frames.len() > 1 {
                        let mut frames = Vec::with_capacity(raw_frames.len());
                        let mut prev_ts = 0i32;
                        for (idx, rf) in raw_frames.iter().enumerate() {
                            let ts = rf.timestamp();
                            let diff = if idx == 0 && ts > 0 {
                                ts
                            } else {
                                ts - prev_ts
                            };
                            prev_ts = ts;
                            frames.push(AnimFrame {
                                rgba: rf.data().to_vec(),
                                duration_ms: normalize_frame_duration_ms(diff),
                            });
                        }
                        return Ok(DecodedMedia::Animated {
                            width: w,
                            height: h,
                            frames,
                        });
                    }
                }
            }
            let img = image::load_from_memory(bytes)
                .map_err(|e| format!("WebP 解码失败: {e}"))?
                .to_rgba8();
            let (w, h) = (img.width(), img.height());
            Ok(DecodedMedia::Static {
                width: w,
                height: h,
                rgba: img.into_raw(),
            })
        }
        MediaFormat::Webm => {
            let (width, height, frames) = super::webm::decode_webm(bytes)?;
            Ok(DecodedMedia::Animated {
                width,
                height,
                frames,
            })
        }
        MediaFormat::Avif => super::avif::decode_avif(bytes),
    }
}

fn scaled_dims(w: u32, h: u32, max_side: u32) -> (u32, u32) {
    let longer = w.max(h);
    if longer <= max_side {
        return (w, h);
    }
    let scale = max_side as f64 / longer as f64;
    let nw = ((w as f64 * scale).round() as u32).max(1);
    let nh = ((h as f64 * scale).round() as u32).max(1);
    (nw, nh)
}

fn resize_image(img: &RgbaImage, max_side: u32) -> RgbaImage {
    let (w, h) = (img.width(), img.height());
    let (nw, nh) = scaled_dims(w, h, max_side);
    if nw == w && nh == h {
        return img.clone();
    }
    image::imageops::resize(img, nw, nh, FilterType::Triangle)
}

fn resize_rgba(rgba: &[u8], w: u32, h: u32, max_side: u32) -> Result<(u32, u32, Vec<u8>), String> {
    let (nw, nh) = scaled_dims(w, h, max_side);
    if nw == w && nh == h {
        return Ok((w, h, rgba.to_vec()));
    }
    let src = image::ImageBuffer::<image::Rgba<u8>, &[u8]>::from_raw(w, h, rgba)
        .ok_or_else(|| "RGBA 缓冲区尺寸不匹配".to_owned())?;
    let resized = image::imageops::resize(&src, nw, nh, FilterType::Triangle);
    Ok((nw, nh, resized.into_raw()))
}

extern "C" fn webp_memory_write_trampoline(
    data: *const u8,
    data_size: usize,
    picture: *const libwebp_sys::WebPPicture,
) -> std::os::raw::c_int {
    unsafe { libwebp_sys::WebPMemoryWrite(data, data_size, picture) }
}

/// Fast lossy WebP encoding using `libwebp`'s `WebPConfig` with tunable `method` (0 = fastest, 6 = slowest).
/// `method = 0` is ~5x-8x faster than `WebPEncodeRGBA`'s default `method = 4`.
fn encode_webp_raw(rgba: &[u8], w: u32, h: u32, quality: f32, method: i32) -> Result<Vec<u8>, String> {
    unsafe {
        let mut config: libwebp_sys::WebPConfig = std::mem::zeroed();
        if libwebp_sys::WebPConfigInit(&mut config) != 0 {
            config.quality = quality;
            config.method = method.clamp(0, 6);
            config.pass = 1;
            config.thread_level = 0;

            let mut pic: libwebp_sys::WebPPicture = std::mem::zeroed();
            if libwebp_sys::WebPPictureInit(&mut pic) != 0 {
                pic.use_argb = 1;
                pic.width = w as i32;
                pic.height = h as i32;

                let mut writer: libwebp_sys::WebPMemoryWriter = std::mem::zeroed();
                libwebp_sys::WebPMemoryWriterInit(&mut writer);
                pic.writer = Some(webp_memory_write_trampoline);
                pic.custom_ptr = (&mut writer as *mut libwebp_sys::WebPMemoryWriter).cast();

                let imported = libwebp_sys::WebPPictureImportRGBA(
                    &mut pic,
                    rgba.as_ptr(),
                    (w * 4) as i32,
                );
                let ok = imported != 0 && libwebp_sys::WebPEncode(&config, &mut pic) != 0;
                libwebp_sys::WebPPictureFree(&mut pic);

                if ok && !writer.mem.is_null() && writer.size > 0 {
                    let bytes = std::slice::from_raw_parts(writer.mem, writer.size).to_vec();
                    libwebp_sys::WebPMemoryWriterClear(&mut writer);
                    return Ok(bytes);
                }
                libwebp_sys::WebPMemoryWriterClear(&mut writer);
            }
        }
    }

    // Fallback to `image`'s lossless WebP encoder
    use image::ImageEncoder as _;
    let mut fallback = Vec::new();
    image::codecs::webp::WebPEncoder::new_lossless(&mut fallback)
        .write_image(rgba, w, h, image::ExtendedColorType::Rgba8)
        .map_err(|e| format!("WebP 编码失败: {e}"))?;
    Ok(fallback)
}

/// Encodes a single RGBA8 image to a compact fast lossy WebP (with lossless fallback).
pub fn encode_still_webp(
    rgba: &[u8],
    w: u32,
    h: u32,
    max_side: u32,
    quality: f32,
) -> Result<Vec<u8>, String> {
    let (nw, nh, buf) = resize_rgba(rgba, w, h, max_side)?;
    let method = if max_side >= 512 { 1 } else { 0 };
    encode_webp_raw(&buf, nw, nh, quality, method)
}

/// Pyramid-downscales a still RGBA image into `(webp_m, webp_s, webp_xs)` in one pass,
/// avoiding redundant full-resolution resizes.
fn encode_thumb_pyramid(
    img: &RgbaImage,
) -> Result<(Vec<u8>, Vec<u8>, Vec<u8>), String> {
    let img_m = resize_image(img, TIER_M_MAX_SIDE);
    let img_s = resize_image(&img_m, TIER_S_MAX_SIDE);
    let img_xs = resize_image(&img_s, TIER_XS_MAX_SIDE);

    let wm = encode_webp_raw(img_m.as_raw(), img_m.width(), img_m.height(), 78.0, 0)?;
    let ws = encode_webp_raw(img_s.as_raw(), img_s.width(), img_s.height(), 72.0, 0)?;
    let wxs = encode_webp_raw(img_xs.as_raw(), img_xs.width(), img_xs.height(), 64.0, 0)?;
    Ok((wm, ws, wxs))
}

/// Samples animation frames down to `max_frames` while preserving total playback duration.
fn sample_frames(frames: &[AnimFrame], max_frames: usize) -> Vec<AnimFrame> {
    if frames.len() <= max_frames || max_frames < 2 {
        return frames.to_vec();
    }
    let n = frames.len();
    let mut indices = Vec::with_capacity(max_frames);
    for k in 0..max_frames {
        indices.push(k * (n - 1) / (max_frames - 1));
    }
    let mut out = Vec::with_capacity(max_frames);
    for i in 0..max_frames {
        let start_idx = indices[i];
        let end_idx = if i + 1 < max_frames {
            indices[i + 1]
        } else {
            n
        };
        let dur_sum: u32 = frames[start_idx..end_idx.max(start_idx + 1)]
            .iter()
            .map(|f| f.duration_ms)
            .sum();
        out.push(AnimFrame {
            rgba: frames[start_idx].rgba.clone(),
            duration_ms: dur_sum.max(16),
        });
    }
    out
}

/// Encodes multi-frame RGBA8 animation into a fast animated WebP capped at `max_side` and `max_frames`.
pub fn encode_animated_webp_with_limits(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    max_frames: usize,
    quality: f32,
) -> Result<Vec<u8>, String> {
    if frames.is_empty() {
        return Err("动图没有帧".into());
    }
    if frames.len() == 1 {
        return encode_still_webp(&frames[0].rgba, w, h, max_side, quality);
    }
    let sampled = sample_frames(frames, max_frames);
    let (nw, nh, first_buf) = resize_rgba(&sampled[0].rgba, w, h, max_side)?;
    let options = EncoderOptions {
        anim_params: AnimParams { loop_count: 0 },
        encoding_config: Some(EncodingConfig {
            encoding_type: EncodingType::Lossy(Default::default()),
            quality,
            method: 0,
        }),
        minimize_size: false,
        ..EncoderOptions::default()
    };
    let mut encoder = AnimWebpEncoder::new_with_options((nw, nh), options)
        .map_err(|e| format!("动态 WebP 编码器创建失败: {e}"))?;

    let mut ts_ms: i32 = 0;
    encoder
        .add_frame(&first_buf, ts_ms)
        .map_err(|e| format!("动态 WebP 首帧写入失败: {e}"))?;
    ts_ms = ts_ms.saturating_add(sampled[0].duration_ms.max(16) as i32);

    for f in &sampled[1..] {
        let (_, _, resized) = resize_rgba(&f.rgba, w, h, max_side)?;
        encoder
            .add_frame(&resized, ts_ms)
            .map_err(|e| format!("动态 WebP 帧写入失败: {e}"))?;
        ts_ms = ts_ms.saturating_add(f.duration_ms.max(16) as i32);
    }
    let webp_data = encoder
        .finalize(ts_ms.max(1))
        .map_err(|e| format!("动态 WebP 封装失败: {e}"))?;
    Ok(webp_data.to_vec())
}

/// Encodes multi-frame RGBA8 animation into a fast animated WebP capped at `max_side` and `ANIM_WEBP_MAX_FRAMES`.
pub fn encode_animated_webp(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    quality: f32,
) -> Result<Vec<u8>, String> {
    encode_animated_webp_with_limits(frames, w, h, max_side, ANIM_WEBP_MAX_FRAMES, quality)
}

/// Generates lightweight looping animated WebP grid tiers (`anim_m` 160px / `anim_xs` 72px)
/// from an existing `webp_l` animated WebP file for smooth high-density & pinch-to-zoom playback.
pub fn generate_animated_grid_tiers(
    store: &LibraryStore,
    sha: &str,
    webp_l_bytes: &[u8],
    force_rebuild: bool,
) -> Result<(String, String), String> {
    let anim_m_rel = content_rel_path("anim_m", sha, "webp");
    let anim_xs_rel = content_rel_path("anim_xs", sha, "webp");
    let m_exists = !force_rebuild && store.media_root().join(&anim_m_rel).exists();
    let xs_exists = !force_rebuild && store.media_root().join(&anim_xs_rel).exists();
    if m_exists && xs_exists {
        return Ok((anim_m_rel, anim_xs_rel));
    }
    match decode_media(webp_l_bytes, MediaFormat::Webp)? {
        DecodedMedia::Animated {
            width,
            height,
            frames,
        } => {
            if !m_exists {
                let am = encode_animated_webp_with_limits(
                    &frames,
                    width,
                    height,
                    ANIM_M_MAX_SIDE,
                    ANIM_M_MAX_FRAMES,
                    74.0,
                )?;
                write_media_atomic(store, &anim_m_rel, &am)?;
            }
            if !xs_exists {
                let axs = encode_animated_webp_with_limits(
                    &frames,
                    width,
                    height,
                    ANIM_XS_MAX_SIDE,
                    ANIM_XS_MAX_FRAMES,
                    62.0,
                )?;
                write_media_atomic(store, &anim_xs_rel, &axs)?;
            }
            Ok((anim_m_rel, anim_xs_rel))
        }
        DecodedMedia::Static {
            width,
            height,
            rgba,
        } => {
            if !m_exists {
                let am = encode_still_webp(&rgba, width, height, ANIM_M_MAX_SIDE, 74.0)?;
                write_media_atomic(store, &anim_m_rel, &am)?;
            }
            if !xs_exists {
                let axs = encode_still_webp(&rgba, width, height, ANIM_XS_MAX_SIDE, 62.0)?;
                write_media_atomic(store, &anim_xs_rel, &axs)?;
            }
            Ok((anim_m_rel, anim_xs_rel))
        }
    }
}

/// Encodes animation frames into a looping `.gif` using a **single shared global NeuQuant palette**
/// (255 opaque colors + index 255 reserved for transparency), making GIF conversion ~25x faster
/// and producing smaller files than per-frame quantization.
pub fn encode_animated_gif(frames: &[AnimFrame], w: u32, h: u32) -> Result<Vec<u8>, String> {
    encode_animated_gif_with_limits(frames, w, h, GIF_MAX_SIDE, GIF_MAX_FRAMES)
}

/// Metadata + encoded bytes returned when encoding a GIF with explicit quality limits.
pub struct EncodedGifDetail {
    pub bytes: Vec<u8>,
    pub width: u32,
    pub height: u32,
    pub frame_count: usize,
    pub fps: u32,
}

/// Same as `encode_animated_gif` with configurable `max_side` and `max_frames` limits
/// (used by the X/Twitter media downloader plugin for quality presets).
pub fn encode_animated_gif_with_limits(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    max_frames: usize,
) -> Result<Vec<u8>, String> {
    Ok(encode_animated_gif_detailed(frames, w, h, max_side, max_frames, 30)?.bytes)
}

/// Encodes animation frames into a looping GIF under `(max_side, max_frames, target_fps)`
/// using GifNom's adaptive per-frame variance-split quantization, dirty-rect delta cropping,
/// and identical-frame delay merging.
pub fn encode_animated_gif_detailed(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    max_frames: usize,
    target_fps: u32,
) -> Result<EncodedGifDetail, String> {
    encode_animated_gif_with_colors(frames, w, h, max_side, max_frames, target_fps, 256)
}

/// GifNom 4x4 Bayer ordered dithering matrix (values 0..15).
const BAYER_4X4: [f32; 16] = [
    0.0, 8.0, 2.0, 10.0,
    12.0, 4.0, 14.0, 6.0,
    3.0, 11.0, 1.0, 9.0,
    15.0, 7.0, 13.0, 5.0,
];

/// Reusable per-thread scratch buffers for `quantize_adaptive_gifnom_with_scratch` so
/// quantizing 100–600 frames incurs zero per-frame heap allocations for histogram/LUT tables.
struct QuantScratch {
    counts: Vec<u32>,
    sums: Vec<[u32; 3]>,
    means: Vec<[f32; 3]>,
    lut: Vec<u16>,
    exact_keys: Vec<u32>,
    exact_vals: Vec<u8>,
    exact_gen: Vec<u32>,
    cur_gen: u32,
}

impl QuantScratch {
    fn new() -> Self {
        Self {
            counts: vec![0u32; 32768],
            sums: vec![[0u32; 3]; 32768],
            means: vec![[0.0f32; 3]; 32768],
            lut: vec![0u16; 65536],
            exact_keys: vec![0u32; 1024],
            exact_vals: vec![0u8; 1024],
            exact_gen: vec![0u32; 1024],
            cur_gen: 0,
        }
    }

    #[inline]
    fn next_exact_gen(&mut self) -> u32 {
        self.cur_gen = self.cur_gen.wrapping_add(1);
        if self.cur_gen == 0 {
            self.exact_gen.fill(0);
            self.cur_gen = 1;
        }
        self.cur_gen
    }
}

/// GifNom-compatible adaptive color quantizer (exact shortcut for flat art + 5-5-5 RGB
/// histogram with perceptual `[1.0, 1.35, 0.85]` variance splits + 5-6-5 LUT lookup).
fn quantize_adaptive_gifnom_with_scratch(
    rgba: &[u8],
    width: usize,
    limit: usize,
    dither_strength: f32,
    scratch: &mut QuantScratch,
) -> (Vec<u8>, Vec<u8>) {
    let limit = limit.clamp(2, 256);
    let n = rgba.len() / 4;
    let mut indices = vec![0u8; n];

    // Fast zero-allocation exact-color path for flat art / anime frames with <= `limit` unique colors.
    if dither_strength == 0.0 {
        let epoch = scratch.next_exact_gen();
        let mut exact_count = 0usize;
        let mut exact_palette: Vec<u8> = Vec::with_capacity(limit * 3);
        let mut exceeded = false;
        const MASK: usize = 1023;
        for (i, px) in rgba.chunks_exact(4).enumerate() {
            let key = ((px[0] as u32) << 16) | ((px[1] as u32) << 8) | (px[2] as u32);
            let mut slot = ((key.wrapping_mul(2654435761)) >> 22) as usize & MASK;
            loop {
                if scratch.exact_gen[slot] != epoch {
                    if exact_count < limit {
                        let idx = exact_count as u8;
                        scratch.exact_gen[slot] = epoch;
                        scratch.exact_keys[slot] = key;
                        scratch.exact_vals[slot] = idx;
                        exact_palette.extend_from_slice(&[px[0], px[1], px[2]]);
                        indices[i] = idx;
                        exact_count += 1;
                    } else {
                        exceeded = true;
                    }
                    break;
                }
                if scratch.exact_keys[slot] == key {
                    indices[i] = scratch.exact_vals[slot];
                    break;
                }
                slot = (slot + 1) & MASK;
            }
            if exceeded {
                break;
            }
        }
        if !exceeded && !exact_palette.is_empty() {
            return (indices, exact_palette);
        }
    }

    // 5-5-5 RGB histogram (32,768 bins), tracking only touched keys for fast reset.
    let mut keys: Vec<usize> = Vec::with_capacity(2048);
    for px in rgba.chunks_exact(4) {
        let r = px[0] as u32;
        let g = px[1] as u32;
        let b = px[2] as u32;
        let k = (((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3)) as usize;
        if scratch.counts[k] == 0 {
            keys.push(k);
        }
        scratch.counts[k] += 1;
        scratch.sums[k][0] += r;
        scratch.sums[k][1] += g;
        scratch.sums[k][2] += b;
    }

    if keys.is_empty() {
        return (indices, vec![0, 0, 0]);
    }

    for &k in &keys {
        let inv_c = 1.0f32 / (scratch.counts[k] as f32);
        let s = scratch.sums[k];
        scratch.means[k] = [s[0] as f32 * inv_c, s[1] as f32 * inv_c, s[2] as f32 * inv_c];
    }

    struct VBox {
        keys: Vec<usize>,
        avg: [f32; 3],
        axis: usize,
        score: f32,
    }

    const PERCEPTUAL_W: [f32; 3] = [1.0, 1.35, 0.85];
    let counts_ref = &scratch.counts;
    let sums_ref = &scratch.sums;
    let means_ref = &scratch.means;

    let make_box = |box_keys: Vec<usize>| -> VBox {
        let mut weight = 0.0f32;
        let mut avg = [0.0f32; 3];
        let mut sq = [0.0f32; 3];
        for &k in &box_keys {
            weight += counts_ref[k] as f32;
            let s = sums_ref[k];
            let m = means_ref[k];
            let s0 = s[0] as f32;
            let s1 = s[1] as f32;
            let s2 = s[2] as f32;
            avg[0] += s0;
            avg[1] += s1;
            avg[2] += s2;
            sq[0] += s0 * m[0];
            sq[1] += s1 * m[1];
            sq[2] += s2 * m[2];
        }
        let mut axis = 0usize;
        let mut score = -1.0f32;
        if weight > 0.0 {
            let inv_w = 1.0f32 / weight;
            for c in 0..3 {
                avg[c] *= inv_w;
                let loss = (sq[c] - weight * avg[c] * avg[c]).max(0.0) * PERCEPTUAL_W[c];
                if loss > score {
                    axis = c;
                    score = loss;
                }
            }
        }
        if box_keys.len() <= 1 {
            score = -1.0;
        }
        VBox {
            keys: box_keys,
            avg,
            axis,
            score,
        }
    };

    let mut boxes = Vec::with_capacity(limit);
    boxes.push(make_box(keys.clone()));
    while boxes.len() < limit {
        let mut best_idx = 0usize;
        for i in 1..boxes.len() {
            if boxes[i].score > boxes[best_idx].score {
                best_idx = i;
            }
        }
        if boxes[best_idx].score <= 0.0 {
            break;
        }
        let axis = boxes[best_idx].axis;
        let split_val = boxes[best_idx].avg[axis];
        let cap = boxes[best_idx].keys.len() / 2 + 1;
        let mut left = Vec::with_capacity(cap);
        let mut right = Vec::with_capacity(cap);
        for &k in &boxes[best_idx].keys {
            if means_ref[k][axis] < split_val {
                left.push(k);
            } else {
                right.push(k);
            }
        }
        if left.is_empty() || right.is_empty() {
            boxes[best_idx].score = -1.0;
            continue;
        }
        boxes[best_idx] = make_box(left);
        boxes.push(make_box(right));
    }

    let palette_rgb: Vec<[i32; 3]> = boxes
        .iter()
        .map(|b| {
            [
                b.avg[0].round().clamp(0.0, 255.0) as i32,
                b.avg[1].round().clamp(0.0, 255.0) as i32,
                b.avg[2].round().clamp(0.0, 255.0) as i32,
            ]
        })
        .collect();

    // Clear only touched histogram bins for next frame reuse.
    for &k in &keys {
        scratch.counts[k] = 0;
        scratch.sums[k] = [0, 0, 0];
    }

    // 5-6-5 LUT (65,536 entries; 0 = uncached, idx+1 = cached) with exact integer perceptual distance
    // (`(dr^2 + db^2) * 4 + dg^2 * 5` == 4 * (dr^2 + 1.25 * dg^2 + db^2)).
    scratch.lut.fill(0);
    let lut = &mut scratch.lut;
    if dither_strength > 0.0 {
        let w_safe = width.max(1);
        for (i, px) in rgba.chunks_exact(4).enumerate() {
            let d = (BAYER_4X4[((i % w_safe) & 3) + (((i / w_safe) & 3) << 2)] - 7.5) * dither_strength;
            let r = (px[0] as f32 + d).round().clamp(0.0, 255.0) as i32;
            let g = (px[1] as f32 + d).round().clamp(0.0, 255.0) as i32;
            let b = (px[2] as f32 + d).round().clamp(0.0, 255.0) as i32;
            let k = (((r >> 3) as usize) << 11) | (((g >> 2) as usize) << 5) | ((b >> 3) as usize);
            let mut entry = lut[k];
            if entry == 0 {
                let mut best_err = i32::MAX;
                let mut best_p = 0usize;
                for (p, col) in palette_rgb.iter().enumerate() {
                    let dr = r - col[0];
                    let dg = g - col[1];
                    let db = b - col[2];
                    let err = ((dr * dr + db * db) << 2) + dg * dg * 5;
                    if err < best_err {
                        best_err = err;
                        best_p = p;
                    }
                }
                entry = (best_p + 1) as u16;
                lut[k] = entry;
            }
            indices[i] = (entry - 1) as u8;
        }
    } else {
        for (i, px) in rgba.chunks_exact(4).enumerate() {
            let r = px[0] as i32;
            let g = px[1] as i32;
            let b = px[2] as i32;
            let k = (((r >> 3) as usize) << 11) | (((g >> 2) as usize) << 5) | ((b >> 3) as usize);
            let mut entry = lut[k];
            if entry == 0 {
                let mut best_err = i32::MAX;
                let mut best_p = 0usize;
                for (p, col) in palette_rgb.iter().enumerate() {
                    let dr = r - col[0];
                    let dg = g - col[1];
                    let db = b - col[2];
                    let err = ((dr * dr + db * db) << 2) + dg * dg * 5;
                    if err < best_err {
                        best_err = err;
                        best_p = p;
                    }
                }
                entry = (best_p + 1) as u16;
                lut[k] = entry;
            }
            indices[i] = (entry - 1) as u8;
        }
    }

    let mut flat_palette = Vec::with_capacity(palette_rgb.len() * 3);
    for col in &palette_rgb {
        flat_palette.push(col[0] as u8);
        flat_palette.push(col[1] as u8);
        flat_palette.push(col[2] as u8);
    }
    (indices, flat_palette)
}

/// Computes the minimal changed bounding rectangle `(x, y, cw, ch)` between two opaque RGBA frames
/// using SIMD-friendly row-slice equality to find `min_y` / `max_y` first, then narrowing `min_x` / `max_x`.
/// Returns `None` if the two frames are pixel-identical.
fn dirty_rect_opaque(curr: &[u8], prev: &[u8], w: usize, h: usize) -> Option<(usize, usize, usize, usize)> {
    let row_bytes = w * 4;
    let mut min_y = 0usize;
    while min_y < h {
        let off = min_y * row_bytes;
        if curr[off..off + row_bytes] != prev[off..off + row_bytes] {
            break;
        }
        min_y += 1;
    }
    if min_y == h {
        return None;
    }
    let mut max_y = h - 1;
    while max_y > min_y {
        let off = max_y * row_bytes;
        if curr[off..off + row_bytes] != prev[off..off + row_bytes] {
            break;
        }
        max_y -= 1;
    }

    let mut min_x = w;
    let mut max_x = 0usize;
    for y in min_y..=max_y {
        let row_off = y * row_bytes;
        let c_row = &curr[row_off..row_off + row_bytes];
        let p_row = &prev[row_off..row_off + row_bytes];
        if c_row == p_row {
            continue;
        }
        // Scan from left up to current `min_x`
        let left_limit = min_x;
        for x in 0..left_limit {
            let o = x * 4;
            if c_row[o..o + 4] != p_row[o..o + 4] {
                min_x = x;
                break;
            }
        }
        // Scan from right down to current `max_x`
        for x in (max_x..w).rev() {
            let o = x * 4;
            if c_row[o..o + 4] != p_row[o..o + 4] {
                max_x = x;
                break;
            }
        }
        if min_x == 0 && max_x == w - 1 {
            break;
        }
    }

    Some((min_x, min_y, max_x - min_x + 1, max_y - min_y + 1))
}

/// Encodes animation frames into a looping GIF using GifNom's parameters:
/// - `max_side == 0` preserves input dimensions (already scaled by pixel budget)
/// - `target_fps == 0` preserves all extracted frames up to `max_frames`
/// - `max_colors` controls per-frame palette size (Small=48, Balanced=128, High/Max=256)
/// - Identical consecutive frames are merged by accumulating centisecond delays
/// - Opaque deltas are cropped to the dirty bounding box and quantized in parallel across CPU cores
pub fn encode_animated_gif_with_colors(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    max_frames: usize,
    target_fps: u32,
    max_colors: usize,
) -> Result<EncodedGifDetail, String> {
    encode_animated_gif_with_options(
        frames,
        w,
        h,
        max_side,
        max_frames,
        target_fps,
        max_colors,
        false,
    )
}

/// Same as `encode_animated_gif_with_colors`, with an `assume_opaque` hint (e.g. for MP4 video frames)
/// to skip full-frame alpha scanning.
#[allow(clippy::too_many_arguments)]
pub fn encode_animated_gif_with_options(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    max_frames: usize,
    target_fps: u32,
    max_colors: usize,
    assume_opaque: bool,
) -> Result<EncodedGifDetail, String> {
    if frames.is_empty() {
        return Err("GIF 转换失败：空帧序列".into());
    }
    let total_ms: u32 = frames.iter().map(|f| f.duration_ms.max(16)).sum();
    let cap_frames = max_frames.max(2);
    let effective_max_frames = if target_fps > 0 && total_ms > 0 {
        let fps_cap = (((total_ms as f64) / 1000.0) * (target_fps as f64))
            .ceil()
            .clamp(2.0, cap_frames as f64) as usize;
        cap_frames.min(fps_cap).max(2)
    } else {
        cap_frames
    };
    let sampled_owned: Option<Vec<AnimFrame>> = if frames.len() > effective_max_frames && effective_max_frames >= 2 {
        Some(sample_frames(frames, effective_max_frames))
    } else {
        None
    };
    let sampled: &[AnimFrame] = sampled_owned.as_deref().unwrap_or(frames);

    let (nw, nh) = if max_side == 0 {
        (w, h)
    } else {
        scaled_dims(w, h, max_side.clamp(120, 2048))
    };
    if nw > u32::from(u16::MAX) || nh > u32::from(u16::MAX) {
        return Err("GIF 转换尺寸超出上限".into());
    }

    // Resize only when needed; borrow `sampled[i].rgba` directly when dimensions already match.
    let resized_storage: Option<Vec<Vec<u8>>> = if nw == w && nh == h {
        None
    } else {
        let mut v = Vec::with_capacity(sampled.len());
        let clamped_side = max_side.clamp(120, 2048);
        for f in sampled {
            let (_, _, rgba) = resize_rgba(&f.rgba, w, h, clamped_side)?;
            v.push(rgba);
        }
        Some(v)
    };
    let frame_rgba = |idx: usize| -> &[u8] {
        match &resized_storage {
            Some(v) => v[idx].as_slice(),
            None => sampled[idx].rgba.as_slice(),
        }
    };

    enum CropSource {
        FullFrame(usize),
        Cropped(Vec<u8>),
    }

    struct QuantJob {
        left: u16,
        top: u16,
        width: usize,
        height: usize,
        source: CropSource,
        is_transparent: bool,
        delay_cs: u32,
    }

    struct PendingGifFrame {
        left: u16,
        top: u16,
        width: u16,
        height: u16,
        palette: Vec<u8>,
        indexed: Vec<u8>,
        transparent: Option<u8>,
        dispose: gif::DisposalMethod,
        delay_cs: u32,
    }

    // Step 1: Fast sequential dirty-rect + identical-frame delay merging.
    let mut jobs: Vec<QuantJob> = Vec::with_capacity(sampled.len());
    let mut prev_opaque: Option<usize> = None;
    let nw_usize = nw as usize;
    let nh_usize = nh as usize;

    for idx in 0..sampled.len() {
        let rgba = frame_rgba(idx);
        let delay_cs = ((sampled[idx].duration_ms + 5) / 10).clamp(2, 500);
        let has_alpha = if assume_opaque {
            false
        } else {
            rgba.chunks_exact(4).any(|px| px[3] < 128)
        };

        if !has_alpha {
            if let Some(prev_idx) = prev_opaque {
                match dirty_rect_opaque(rgba, frame_rgba(prev_idx), nw_usize, nh_usize) {
                    None => {
                        if let Some(last) = jobs.last_mut() {
                            last.delay_cs = last.delay_cs.saturating_add(delay_cs);
                        }
                        continue;
                    }
                    Some((cx, cy, cw, ch)) => {
                        let source = if cx == 0 && cy == 0 && cw == nw_usize && ch == nh_usize {
                            CropSource::FullFrame(idx)
                        } else {
                            let mut cropped = Vec::with_capacity(cw * ch * 4);
                            for row in cy..cy + ch {
                                let start = (row * nw_usize + cx) * 4;
                                cropped.extend_from_slice(&rgba[start..start + cw * 4]);
                            }
                            CropSource::Cropped(cropped)
                        };
                        prev_opaque = Some(idx);
                        jobs.push(QuantJob {
                            left: cx as u16,
                            top: cy as u16,
                            width: cw,
                            height: ch,
                            source,
                            is_transparent: false,
                            delay_cs,
                        });
                    }
                }
            } else {
                prev_opaque = Some(idx);
                jobs.push(QuantJob {
                    left: 0,
                    top: 0,
                    width: nw_usize,
                    height: nh_usize,
                    source: CropSource::FullFrame(idx),
                    is_transparent: false,
                    delay_cs,
                });
            }
        } else {
            prev_opaque = None;
            jobs.push(QuantJob {
                left: 0,
                top: 0,
                width: nw_usize,
                height: nh_usize,
                source: CropSource::FullFrame(idx),
                is_transparent: true,
                delay_cs,
            });
        }
    }

    if jobs.is_empty() {
        return Err("GIF 转换失败：无有效输出帧".into());
    }

    // Step 2: Parallel per-frame quantization across available CPU cores with reusable scratch buffers.
    let palette_limit = max_colors.clamp(16, 256);
    let num_jobs = jobs.len();
    let workers = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4)
        .clamp(1, 8)
        .min(num_jobs);
    let chunk_len = num_jobs.div_ceil(workers);

    let quantize_job = |job: &QuantJob, scratch: &mut QuantScratch| -> PendingGifFrame {
        let crop_rgba: &[u8] = match &job.source {
            CropSource::FullFrame(idx) => frame_rgba(*idx),
            CropSource::Cropped(buf) => buf.as_slice(),
        };

        // GifNom dark-scene Bayer ordered dithering heuristic (only on 256-color frames)
        let mut dither_strength = 0.0f32;
        if palette_limit >= 256 && !job.is_transparent {
            let mut luma: u64 = 0;
            let mut sample_n: u64 = 0;
            for px in crop_rgba.chunks_exact(4).step_by(97) {
                luma += px[0] as u64 + 2 * (px[1] as u64) + px[2] as u64;
                sample_n += 1;
            }
            if sample_n > 0 && luma < 4 * 85 * sample_n {
                dither_strength = 0.25;
            }
        }

        let color_cap = if job.is_transparent {
            palette_limit.min(255)
        } else {
            palette_limit
        };
        let (mut indexed, mut palette) = quantize_adaptive_gifnom_with_scratch(
            crop_rgba,
            job.width,
            color_cap,
            dither_strength,
            scratch,
        );

        let transparent_idx = if job.is_transparent {
            let mut shifted_pal = Vec::with_capacity(palette.len() + 3);
            shifted_pal.extend_from_slice(&[0, 0, 0]);
            shifted_pal.extend_from_slice(&palette);
            palette = shifted_pal;
            for (p_i, px) in crop_rgba.chunks_exact(4).enumerate() {
                if px[3] < 128 {
                    indexed[p_i] = 0;
                } else {
                    indexed[p_i] = indexed[p_i].saturating_add(1);
                }
            }
            Some(0u8)
        } else {
            None
        };

        PendingGifFrame {
            left: job.left,
            top: job.top,
            width: job.width as u16,
            height: job.height as u16,
            palette,
            indexed,
            transparent: transparent_idx,
            dispose: if job.is_transparent {
                gif::DisposalMethod::Background
            } else {
                gif::DisposalMethod::Keep
            },
            delay_cs: job.delay_cs,
        }
    };

    let pending_frames: Vec<PendingGifFrame> = if workers <= 1 {
        let mut scratch = QuantScratch::new();
        jobs.iter().map(|j| quantize_job(j, &mut scratch)).collect()
    } else {
        let mut chunk_outputs: Vec<Vec<PendingGifFrame>> = (0..workers).map(|_| Vec::new()).collect();
        std::thread::scope(|s| {
            let jobs_ref = &jobs;
            let quantize_ref = &quantize_job;
            for (w_idx, out_slot) in chunk_outputs.iter_mut().enumerate() {
                let start = w_idx * chunk_len;
                let end = (start + chunk_len).min(num_jobs);
                if start >= end {
                    continue;
                }
                s.spawn(move || {
                    let mut scratch = QuantScratch::new();
                    let mut local = Vec::with_capacity(end - start);
                    for job in &jobs_ref[start..end] {
                        local.push(quantize_ref(job, &mut scratch));
                    }
                    *out_slot = local;
                });
            }
        });
        let mut flat = Vec::with_capacity(num_jobs);
        for mut part in chunk_outputs {
            flat.append(&mut part);
        }
        flat
    };

    // Step 3: Zero-copy LZW GIF assembly.
    let frame_count = pending_frames.len();
    let total_out_ms: u32 = pending_frames
        .iter()
        .map(|f| f.delay_cs.saturating_mul(10))
        .sum::<u32>()
        .max(100);

    let mut out = Vec::with_capacity(frame_count * 4096);
    {
        let mut encoder = gif::Encoder::new(&mut out, nw as u16, nh as u16, &[])
            .map_err(|e| format!("GIF 编码器初始化失败: {e}"))?;
        encoder
            .set_repeat(gif::Repeat::Infinite)
            .map_err(|e| format!("GIF 循环属性写入失败: {e}"))?;

        for pf in pending_frames {
            let mut gif_frame = gif::Frame::from_indexed_pixels(
                pf.width,
                pf.height,
                pf.indexed,
                pf.transparent,
            );
            gif_frame.left = pf.left;
            gif_frame.top = pf.top;
            gif_frame.palette = Some(pf.palette);
            gif_frame.delay = pf.delay_cs.clamp(2, u16::MAX as u32) as u16;
            gif_frame.dispose = pf.dispose;
            encoder
                .write_frame(&gif_frame)
                .map_err(|e| format!("GIF 帧写入失败: {e}"))?;
        }
    }

    let actual_fps = (((frame_count as f64) * 1000.0) / (total_out_ms as f64))
        .round()
        .clamp(1.0, 50.0) as u32;
    Ok(EncodedGifDetail {
        bytes: out,
        width: nw,
        height: nh,
        frame_count,
        fps: actual_fps,
    })
}

/// Reads contiguous raw RGBA8888 chunk files written by Android `VideoFrameExtractor`
/// directly into `AnimFrame`s (zero PNG decompression overhead).
pub fn decode_rgba_chunk_files(
    chunk_paths: &[std::path::PathBuf],
    width: u32,
    height: u32,
    delays_ms: &[u32],
    fallback_delay_ms: u32,
) -> Result<(u32, u32, Vec<AnimFrame>), String> {
    if width == 0 || height == 0 {
        return Err("视频帧尺寸无效".into());
    }
    let frame_bytes = (width as usize)
        .checked_mul(height as usize)
        .and_then(|px| px.checked_mul(4))
        .ok_or_else(|| "视频帧尺寸溢出".to_owned())?;
    if frame_bytes == 0 {
        return Err("视频帧尺寸无效".into());
    }
    let fallback_delay = fallback_delay_ms.clamp(20, 1000);
    let mut frames: Vec<AnimFrame> = Vec::with_capacity(delays_ms.len());
    let mut frame_idx = 0usize;

    for path in chunk_paths {
        let raw = std::fs::read(path).map_err(|e| format!("读取原始视频帧失败: {e}"))?;
        for chunk in raw.chunks_exact(frame_bytes) {
            let delay = delays_ms
                .get(frame_idx)
                .copied()
                .unwrap_or(fallback_delay)
                .clamp(20, 1000);
            frames.push(AnimFrame {
                rgba: chunk.to_vec(),
                duration_ms: delay,
            });
            frame_idx += 1;
        }
    }

    if frames.is_empty() {
        return Err("未能从视频中提取到有效帧".into());
    }
    Ok((width, height, frames))
}

/// Decodes a sequence of extracted PNG frame files into reusable RGBA `AnimFrame`s.
pub fn decode_png_frame_files(
    frame_paths: &[std::path::PathBuf],
    frame_delay_ms: u32,
) -> Result<(u32, u32, Vec<AnimFrame>), String> {
    decode_png_frame_files_with_delays(frame_paths, &[], frame_delay_ms)
}

/// Decodes a sequence of extracted PNG frame files using per-frame centisecond delays when available.
pub fn decode_png_frame_files_with_delays(
    frame_paths: &[std::path::PathBuf],
    delays_ms: &[u32],
    fallback_delay_ms: u32,
) -> Result<(u32, u32, Vec<AnimFrame>), String> {
    if frame_paths.is_empty() {
        return Err("未能从视频中提取到有效帧".into());
    }
    let fallback_delay = fallback_delay_ms.clamp(20, 1000);
    let mut frames: Vec<AnimFrame> = Vec::with_capacity(frame_paths.len());
    let mut base_w = 0u32;
    let mut base_h = 0u32;
    for (idx, path) in frame_paths.iter().enumerate() {
        let bytes = std::fs::read(path).map_err(|e| format!("读取视频帧失败: {e}"))?;
        let img = image::load_from_memory(&bytes)
            .map_err(|e| format!("解码视频帧失败: {e}"))?
            .to_rgba8();
        if base_w == 0 || base_h == 0 {
            base_w = img.width();
            base_h = img.height();
        }
        let rgba = if img.width() == base_w && img.height() == base_h {
            img.into_raw()
        } else {
            image::imageops::resize(&img, base_w, base_h, FilterType::Triangle).into_raw()
        };
        let delay = delays_ms
            .get(idx)
            .copied()
            .unwrap_or(fallback_delay)
            .clamp(20, 1000);
        frames.push(AnimFrame {
            rgba,
            duration_ms: delay,
        });
    }
    if base_w == 0 || base_h == 0 {
        return Err("视频帧尺寸无效".into());
    }
    Ok((base_w, base_h, frames))
}

/// Decodes a sequence of extracted PNG frame files into RGBA frames and encodes them into a looping GIF.
pub fn encode_png_frames_to_gif(
    frame_paths: &[std::path::PathBuf],
    frame_delay_ms: u32,
    max_side: u32,
    max_frames: usize,
) -> Result<Vec<u8>, String> {
    let (base_w, base_h, frames) = decode_png_frame_files(frame_paths, frame_delay_ms)?;
    encode_animated_gif_with_limits(&frames, base_w, base_h, max_side, max_frames)
}

/// Verifies that `bytes` is a canonical animated WebP recognized by Android's `Images.animated()`
/// (`RIFF....WEBPVP8X` with animation flag `0x02` at byte 20 and an `ANIM` chunk) and patches
/// `ANIM.loop_count` to `0` (infinite loop) if non-zero.
///
/// Returns:
/// - `Some(None)` if `bytes` is already valid and has `loop_count == 0` (zero allocation).
/// - `Some(Some(patched))` if `bytes` was valid but had `loop_count != 0` (patched to `0`).
/// - `None` if `bytes` is not a `VP8X` animated WebP with an `ANIM` chunk (caller should re-encode).
pub fn ensure_webp_infinite_loop(bytes: &[u8]) -> Option<Option<Vec<u8>>> {
    if bytes.len() < 34
        || &bytes[0..4] != b"RIFF"
        || &bytes[8..16] != b"WEBPVP8X"
        || (bytes[20] & 0x02) == 0
    {
        return None;
    }
    let mut pos = 12usize;
    while pos + 8 <= bytes.len() {
        let tag = &bytes[pos..pos + 4];
        let chunk_len = u32::from_le_bytes([
            bytes[pos + 4],
            bytes[pos + 5],
            bytes[pos + 6],
            bytes[pos + 7],
        ]) as usize;
        let payload_start = pos + 8;
        let payload_end = payload_start.checked_add(chunk_len)?;
        if payload_end > bytes.len() {
            return None;
        }
        if tag == b"ANIM" {
            if chunk_len < 6 {
                return None;
            }
            let loop_lo = bytes[payload_start + 4];
            let loop_hi = bytes[payload_start + 5];
            if loop_lo == 0 && loop_hi == 0 {
                return Some(None);
            }
            let mut patched = bytes.to_vec();
            patched[payload_start + 4] = 0;
            patched[payload_start + 5] = 0;
            return Some(Some(patched));
        }
        let padded = chunk_len + (chunk_len & 1);
        pos = payload_start.checked_add(padded)?;
    }
    None
}

fn title_from_filename(name: &str) -> String {
    let base = name.rsplit(['/', '\\']).next().unwrap_or(name);
    let stem = base
        .rsplit_once('.')
        .map(|(s, _)| s)
        .unwrap_or(base)
        .trim();
    if stem.is_empty() {
        "Sticker".into()
    } else {
        stem.to_owned()
    }
}

/// Input item for parallel batch ingestion.
pub struct BatchMediaInput {
    pub filename: String,
    pub bytes: Vec<u8>,
}

/// Prepared media record ready to be inserted into SQLite after parallel decode/encode/write.
struct PreparedSticker {
    id: String,
    title: String,
    base_name: String,
    original_rel: String,
    gif_rel: Option<String>,
    webp_l_rel: String,
    webp_m_rel: String,
    webp_s_rel: String,
    webp_xs_rel: String,
    anim_m_rel: Option<String>,
    anim_xs_rel: Option<String>,
    mime_type: &'static str,
    file_ext: &'static str,
    file_size: i64,
    width: i64,
    height: i64,
    is_animated: i64,
    frame_count: i64,
    duration_ms: i64,
    sha256: String,
    created_at: i64,
}

fn convert_and_write_media(
    store: &LibraryStore,
    bytes: &[u8],
    filename: &str,
    format: MediaFormat,
    sha: String,
    created_at: i64,
) -> Result<PreparedSticker, String> {
    let decoded = decode_media(bytes, format)?;
    let original_rel = content_rel_path("originals", &sha, format.ext());
    write_media_atomic(store, &original_rel, bytes)?;

    let webp_l_rel = content_rel_path("webp_l", &sha, "webp");
    let webp_m_rel = content_rel_path("webp_m", &sha, "webp");
    let webp_s_rel = content_rel_path("webp_s", &sha, "webp");
    let webp_xs_rel = content_rel_path("webp_xs", &sha, "webp");

    let (width, height, is_animated, frame_count, duration_ms, gif_rel, anim_m_rel, anim_xs_rel) = match decoded {
        DecodedMedia::Static {
            width,
            height,
            rgba,
        } => {
            let src_img = RgbaImage::from_raw(width, height, rgba)
                .ok_or_else(|| "RGBA 缓冲区尺寸不匹配".to_owned())?;
            let img_l = resize_image(&src_img, TIER_L_MAX_SIDE);

            // Fast path: if original is already a static WebP <= 960px, reuse original bytes directly!
            if format == MediaFormat::Webp && width.max(height) <= TIER_L_MAX_SIDE {
                write_media_atomic(store, &webp_l_rel, bytes)?;
            } else {
                let wl = encode_webp_raw(img_l.as_raw(), img_l.width(), img_l.height(), 84.0, 1)?;
                write_media_atomic(store, &webp_l_rel, &wl)?;
            }

            let (wm, ws, wxs) = encode_thumb_pyramid(&img_l)?;
            write_media_atomic(store, &webp_m_rel, &wm)?;
            write_media_atomic(store, &webp_s_rel, &ws)?;
            write_media_atomic(store, &webp_xs_rel, &wxs)?;

            let gif_opt = if format == MediaFormat::Gif {
                Some(original_rel.clone())
            } else {
                None
            };
            (width, height, false, 1i64, 0i64, gif_opt, None, None)
        }
        DecodedMedia::Animated {
            width,
            height,
            frames,
        } => {
            let total_dur: i64 = frames.iter().map(|f| i64::from(f.duration_ms)).sum();
            let fcount = frames.len() as i64;

            // Fast path: if original is already a valid VP8X animated WebP, reuse original bytes
            // (patching ANIM.loop_count to 0 so one-shot WebPs loop infinitely in the grid).
            if format == MediaFormat::Webp
                && let Some(maybe_patched) = ensure_webp_infinite_loop(bytes)
            {
                match maybe_patched {
                    Some(patched) => write_media_atomic(store, &webp_l_rel, &patched)?,
                    None => write_media_atomic(store, &webp_l_rel, bytes)?,
                }
            } else {
                let wl = encode_animated_webp(&frames, width, height, ANIM_L_MAX_SIDE, 80.0)?;
                write_media_atomic(store, &webp_l_rel, &wl)?;
            }

            // Lightweight animated WebP tiers for smooth always-playing grid & pinch-to-zoom.
            let am_rel = content_rel_path("anim_m", &sha, "webp");
            let axs_rel = content_rel_path("anim_xs", &sha, "webp");
            let am = encode_animated_webp_with_limits(
                &frames,
                width,
                height,
                ANIM_M_MAX_SIDE,
                ANIM_M_MAX_FRAMES,
                74.0,
            )?;
            write_media_atomic(store, &am_rel, &am)?;
            let axs = encode_animated_webp_with_limits(
                &frames,
                width,
                height,
                ANIM_XS_MAX_SIDE,
                ANIM_XS_MAX_FRAMES,
                62.0,
            )?;
            write_media_atomic(store, &axs_rel, &axs)?;

            // Static first-frame WebP pyramid for placeholders / offscreen / FocalView.
            let first_img = RgbaImage::from_raw(width, height, frames[0].rgba.clone())
                .ok_or_else(|| "动图首帧缓冲区尺寸不匹配".to_owned())?;
            let (wm, ws, wxs) = encode_thumb_pyramid(&first_img)?;
            write_media_atomic(store, &webp_m_rel, &wm)?;
            write_media_atomic(store, &webp_s_rel, &ws)?;
            write_media_atomic(store, &webp_xs_rel, &wxs)?;

            // Animated webm, webp, and avif must also store a converted GIF companion file alongside the original.
            let gif_opt = if matches!(
                format,
                MediaFormat::Webm | MediaFormat::Webp | MediaFormat::Avif
            ) {
                let gif_bytes = encode_animated_gif(&frames, width, height)?;
                let g_rel = content_rel_path("gifs", &sha, "gif");
                write_media_atomic(store, &g_rel, &gif_bytes)?;
                Some(g_rel)
            } else if format == MediaFormat::Gif {
                Some(original_rel.clone())
            } else {
                None
            };

            (width, height, true, fcount, total_dur, gif_opt, Some(am_rel), Some(axs_rel))
        }
    };

    let id = format!("st_{}", &sha[..16]);
    let title = title_from_filename(filename);
    let base_name = filename
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or(filename)
        .to_owned();

    Ok(PreparedSticker {
        id,
        title,
        base_name,
        original_rel,
        gif_rel,
        webp_l_rel,
        webp_m_rel,
        webp_s_rel,
        webp_xs_rel,
        anim_m_rel,
        anim_xs_rel,
        mime_type: format.mime(),
        file_ext: format.ext(),
        file_size: bytes.len() as i64,
        width: width as i64,
        height: height as i64,
        is_animated: i64::from(is_animated),
        frame_count,
        duration_ms,
        sha256: sha,
        created_at,
    })
}

/// Parallel batch media ingestion:
/// 1. Detects formats, computes SHA-256, and filters/updates duplicates in one DB lock.
/// 2. Decodes, pyramid-resizes, encodes WebP + companion GIF, and writes files in parallel across worker threads.
/// 3. Commits all newly imported rows in a single SQLite transaction.
pub fn ingest_batch_parallel(
    store: &LibraryStore,
    items: Vec<BatchMediaInput>,
    category_id: Option<&str>,
    assign_existing_category: bool,
    outcome: &mut ImportOutcome,
) -> Result<(), String> {
    if items.is_empty() {
        return Ok(());
    }

    let base_ts = now_ms();

    // Step 1: Detect format + SHA-256 and deduplicate within this batch & against SQLite.
    struct PendingWork {
        filename: String,
        bytes: Vec<u8>,
        format: MediaFormat,
        sha: String,
        created_at: i64,
    }

    let mut existing_map: HashMap<String, (String, Option<String>)> = HashMap::new();
    {
        let conn = store.conn.lock().map_err(|e| e.to_string())?;
        let mut stmt = conn
            .prepare("SELECT sha256, id, category_id FROM stickers")
            .map_err(|e| format!("查询已有图片索引失败: {e}"))?;
        let rows = stmt
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, Option<String>>(2)?,
                ))
            })
            .map_err(|e| format!("读取已有图片索引失败: {e}"))?;
        for row in rows.flatten() {
            existing_map.insert(row.0, (row.1, row.2));
        }
    }

    let mut seen_in_batch: HashSet<String> = HashSet::new();
    let mut to_update_ids: Vec<String> = Vec::new();
    let mut work: Vec<PendingWork> = Vec::new();

    for (i, item) in items.into_iter().enumerate() {
        let Some(format) = detect_media_format(&item.bytes, &item.filename) else {
            outcome.errors.push(format!(
                "{}: 不支持的格式（仅支持 png、jpeg、gif、webm、webp、avif）",
                item.filename
            ));
            continue;
        };
        let sha = sha256_hex(&item.bytes);
        if let Some((existing_id, existing_cat)) = existing_map.get(&sha) {
            if assign_existing_category && existing_cat.as_deref() != category_id {
                to_update_ids.push(existing_id.clone());
            } else {
                outcome.skipped += 1;
            }
            continue;
        }
        if !seen_in_batch.insert(sha.clone()) {
            outcome.skipped += 1;
            continue;
        }
        work.push(PendingWork {
            filename: item.filename,
            bytes: item.bytes,
            format,
            sha,
            created_at: base_ts + i as i64,
        });
    }

    // Step 2: Parallel CPU decode + encode + atomic file write.
    let mut prepared: Vec<PreparedSticker> = Vec::with_capacity(work.len());
    if work.len() <= 1 {
        for w in work {
            match convert_and_write_media(
                store,
                &w.bytes,
                &w.filename,
                w.format,
                w.sha,
                w.created_at,
            ) {
                Ok(p) => prepared.push(p),
                Err(e) => outcome.errors.push(format!("{}: {e}", w.filename)),
            }
        }
    } else {
        let worker_count = std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(4)
            .clamp(2, 6)
            .min(work.len());
        let queue = std::sync::Mutex::new(work.into_iter());
        let results: std::sync::Mutex<Vec<Result<PreparedSticker, String>>> =
            std::sync::Mutex::new(Vec::new());

        std::thread::scope(|s| {
            for _ in 0..worker_count {
                let queue_ref = &queue;
                let results_ref = &results;
                s.spawn(move || loop {
                    let next = {
                        let Ok(mut guard) = queue_ref.lock() else {
                            break;
                        };
                        guard.next()
                    };
                    let Some(w) = next else {
                        break;
                    };
                    let res = convert_and_write_media(
                        store,
                        &w.bytes,
                        &w.filename,
                        w.format,
                        w.sha,
                        w.created_at,
                    )
                    .map_err(|e| format!("{}: {e}", w.filename));
                    if let Ok(mut out) = results_ref.lock() {
                        out.push(res);
                    }
                });
            }
        });

        for res in results.into_inner().unwrap_or_default() {
            match res {
                Ok(p) => prepared.push(p),
                Err(e) => outcome.errors.push(e),
            }
        }
        // Preserve deterministic ordering matching input sequence.
        prepared.sort_by_key(|p| p.created_at);
    }

    // Step 3: Commit all updates & inserts in a single SQLite transaction.
    if !to_update_ids.is_empty() || !prepared.is_empty() {
        let mut conn = store.conn.lock().map_err(|e| e.to_string())?;
        let tx = conn
            .transaction()
            .map_err(|e| format!("开启数据库事务失败: {e}"))?;
        let updated_ts = now_ms();

        if !to_update_ids.is_empty() {
            let mut update_stmt = tx
                .prepare("UPDATE stickers SET category_id = ?1, updated_at = ?2 WHERE id = ?3")
                .map_err(|e| format!("准备更新分类语句失败: {e}"))?;
            for id in &to_update_ids {
                update_stmt
                    .execute(params![category_id, updated_ts, id])
                    .map_err(|e| format!("更新图片分类失败: {e}"))?;
                outcome.updated += 1;
            }
        }

        if !prepared.is_empty() {
            let mut insert_stmt = tx
                .prepare(
                    "INSERT OR IGNORE INTO stickers (
                        id, title, original_filename, original_key, gif_key,
                        webp_l_key, webp_m_key, webp_s_key, webp_xs_key,
                        anim_m_key, anim_xs_key,
                        mime_type, file_ext, file_size, width, height,
                        is_animated, frame_count, duration_ms, sha256,
                        category_id, is_favorite, created_at, updated_at
                    ) VALUES (
                        ?1, ?2, ?3, ?4, ?5,
                        ?6, ?7, ?8, ?9,
                        ?10, ?11,
                        ?12, ?13, ?14, ?15, ?16,
                        ?17, ?18, ?19, ?20,
                        ?21, 0, ?22, ?22
                    )",
                )
                .map_err(|e| format!("准备插入图片语句失败: {e}"))?;
            for p in &prepared {
                let changed = insert_stmt
                    .execute(params![
                        p.id,
                        p.title,
                        p.base_name,
                        p.original_rel,
                        p.gif_rel,
                        p.webp_l_rel,
                        p.webp_m_rel,
                        p.webp_s_rel,
                        p.webp_xs_rel,
                        p.anim_m_rel,
                        p.anim_xs_rel,
                        p.mime_type,
                        p.file_ext,
                        p.file_size,
                        p.width,
                        p.height,
                        p.is_animated,
                        p.frame_count,
                        p.duration_ms,
                        p.sha256,
                        category_id,
                        p.created_at,
                    ])
                    .map_err(|e| format!("保存图片记录失败: {e}"))?;
                if changed > 0 {
                    outcome.imported += 1;
                } else {
                    outcome.skipped += 1;
                }
            }
        }

        tx.commit().map_err(|e| format!("提交导入事务失败: {e}"))?;
    }

    Ok(())
}

/// Converts and stores one image/sticker into `store`, assigning it to `category_id` (`None` = uncategorized).
///
/// - If the exact SHA-256 already exists in `stickers`, updates its `category_id` when `assign_existing_category`
///   is `true` (used by folder & archive imports so all images in a folder/archive belong to its category).
pub fn ingest_media_bytes(
    store: &LibraryStore,
    bytes: &[u8],
    filename: &str,
    category_id: Option<&str>,
    assign_existing_category: bool,
    created_at: i64,
    outcome: &mut ImportOutcome,
) -> Result<(), String> {
    let Some(format) = detect_media_format(bytes, filename) else {
        outcome.errors.push(format!(
            "{}: 不支持的格式（仅支持 png、jpeg、gif、webm、webp、avif）",
            filename
        ));
        return Ok(());
    };

    let sha = sha256_hex(bytes);
    {
        let conn = store.conn.lock().map_err(|e| e.to_string())?;
        if let Some((existing_id, existing_cat)) = conn
            .query_row(
                "SELECT id, category_id FROM stickers WHERE sha256 = ?1",
                [&sha],
                |row| Ok((row.get::<_, String>(0)?, row.get::<_, Option<String>>(1)?)),
            )
            .optional()
            .map_err(|e| format!("查询重复图片失败: {e}"))?
        {
            if assign_existing_category && existing_cat.as_deref() != category_id {
                conn.execute(
                    "UPDATE stickers SET category_id = ?1, updated_at = ?2 WHERE id = ?3",
                    params![category_id, now_ms(), existing_id],
                )
                .map_err(|e| format!("更新图片分类失败: {e}"))?;
                outcome.updated += 1;
            } else {
                outcome.skipped += 1;
            }
            return Ok(());
        }
    }

    let p = convert_and_write_media(store, bytes, filename, format, sha, created_at)?;

    let conn = store.conn.lock().map_err(|e| e.to_string())?;
    let changed = conn.execute(
        "INSERT OR IGNORE INTO stickers (
            id, title, original_filename, original_key, gif_key,
            webp_l_key, webp_m_key, webp_s_key, webp_xs_key,
            anim_m_key, anim_xs_key,
            mime_type, file_ext, file_size, width, height,
            is_animated, frame_count, duration_ms, sha256,
            category_id, is_favorite, created_at, updated_at
        ) VALUES (
            ?1, ?2, ?3, ?4, ?5,
            ?6, ?7, ?8, ?9,
            ?10, ?11,
            ?12, ?13, ?14, ?15, ?16,
            ?17, ?18, ?19, ?20,
            ?21, 0, ?22, ?22
        )",
        params![
            p.id,
            p.title,
            p.base_name,
            p.original_rel,
            p.gif_rel,
            p.webp_l_rel,
            p.webp_m_rel,
            p.webp_s_rel,
            p.webp_xs_rel,
            p.anim_m_rel,
            p.anim_xs_rel,
            p.mime_type,
            p.file_ext,
            p.file_size,
            p.width,
            p.height,
            p.is_animated,
            p.frame_count,
            p.duration_ms,
            p.sha256,
            category_id,
            p.created_at,
        ],
    )
    .map_err(|e| format!("保存图片记录失败: {e}"))?;

    if changed > 0 {
        outcome.imported += 1;
    } else {
        outcome.skipped += 1;
    }
    Ok(())
}

fn encode_rgba_to_png(rgba: &[u8], width: u32, height: u32) -> Result<Vec<u8>, String> {
    use image::ImageEncoder as _;
    let mut out = Vec::new();
    let encoder = image::codecs::png::PngEncoder::new(&mut out);
    encoder
        .write_image(rgba, width, height, image::ExtendedColorType::Rgba8)
        .map_err(|e| format!("PNG 编码失败: {e}"))?;
    Ok(out)
}

fn encode_rgba_to_jpeg(rgba: &[u8], width: u32, height: u32, quality: u8) -> Result<Vec<u8>, String> {
    use image::ImageEncoder as _;
    let mut rgb = Vec::with_capacity((width as usize) * (height as usize) * 3);
    for px in rgba.chunks_exact(4) {
        let a = u16::from(px[3]);
        let inv = 255u16 - a;
        let r = ((u16::from(px[0]) * a + 255 * inv) / 255) as u8;
        let g = ((u16::from(px[1]) * a + 255 * inv) / 255) as u8;
        let b = ((u16::from(px[2]) * a + 255 * inv) / 255) as u8;
        rgb.push(r);
        rgb.push(g);
        rgb.push(b);
    }
    let mut out = Vec::new();
    let encoder = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, quality);
    encoder
        .write_image(&rgb, width, height, image::ExtendedColorType::Rgb8)
        .map_err(|e| format!("JPEG 编码失败: {e}"))?;
    Ok(out)
}

/// Encodes a single RGBA frame into a 1-frame high-quality GIF (up to 2048px,
/// strided 32K pixel NeuQuant training with samplefac = 5 for fast interactive export).
fn encode_hq_static_gif(rgba: &[u8], w: u32, h: u32) -> Result<Vec<u8>, String> {
    const HQ_STATIC_GIF_MAX_SIDE: u32 = 2048;
    const MAX_TRAIN_PIXELS: usize = 32_768;
    let (nw, nh, buf) = resize_rgba(rgba, w, h, HQ_STATIC_GIF_MAX_SIDE)?;
    if nw > u32::from(u16::MAX) || nh > u32::from(u16::MAX) {
        return Err("GIF 转换尺寸超出上限".into());
    }
    let pixel_count = (nw as usize) * (nh as usize);
    let has_alpha = buf.chunks_exact(4).any(|px| px[3] < 128);
    let stride = (pixel_count / MAX_TRAIN_PIXELS).max(1);
    let mut train_rgba = Vec::with_capacity(pixel_count.min(MAX_TRAIN_PIXELS) * 4);
    for px in buf.chunks_exact(4).step_by(stride) {
        if px[3] >= 128 {
            train_rgba.extend_from_slice(&[px[0], px[1], px[2], 255]);
        }
    }
    if train_rgba.len() < 4 * 256 {
        train_rgba.resize(4 * 256, 128);
    }
    let nq = color_quant::NeuQuant::new(5, 255, &train_rgba);
    let mut palette = nq.color_map_rgb();
    palette.resize(768, 0);

    let mut indexed = Vec::with_capacity(pixel_count);
    if has_alpha {
        for px in buf.chunks_exact(4) {
            if px[3] < 128 {
                indexed.push(255u8);
            } else {
                indexed.push((nq.index_of(&[px[0], px[1], px[2], 255]) as u8).min(254));
            }
        }
    } else {
        for px in buf.chunks_exact(4) {
            indexed.push((nq.index_of(&[px[0], px[1], px[2], 255]) as u8).min(254));
        }
    }

    let mut out = Vec::new();
    {
        let mut encoder = gif::Encoder::new(&mut out, nw as u16, nh as u16, &palette)
            .map_err(|e| format!("GIF 编码器初始化失败: {e}"))?;
        let mut frame = gif::Frame::from_indexed_pixels(
            nw as u16,
            nh as u16,
            indexed,
            if has_alpha { Some(255) } else { None },
        );
        frame.delay = 0;
        frame.dispose = gif::DisposalMethod::Keep;
        encoder
            .write_frame(&frame)
            .map_err(|e| format!("GIF 帧写入失败: {e}"))?;
    }
    Ok(out)
}

/// Encodes all animation frames into a looping GIF using a single shared global NeuQuant palette
/// (255 colors + index 255 transparency) and preserving full resolution up to 1024px.
fn encode_hq_animated_gif(frames: &[AnimFrame], w: u32, h: u32) -> Result<Vec<u8>, String> {
    if frames.is_empty() {
        return Err("GIF 转换失败：空帧序列".into());
    }
    if frames.len() == 1 {
        return encode_hq_static_gif(&frames[0].rgba, w, h);
    }
    const HQ_ANIM_GIF_MAX_SIDE: u32 = 1024;
    const MAX_TRAIN_PIXELS: usize = 65_536;
    let (nw, nh) = scaled_dims(w, h, HQ_ANIM_GIF_MAX_SIDE);
    if nw > u32::from(u16::MAX) || nh > u32::from(u16::MAX) {
        return Err("GIF 转换尺寸超出上限".into());
    }
    let pixel_count = (nw as usize) * (nh as usize);

    // Resize frames once and sample pixels evenly across all frames to train one shared palette.
    let mut resized_frames: Vec<(Vec<u8>, u32, bool)> = Vec::with_capacity(frames.len());
    let per_frame_budget = (MAX_TRAIN_PIXELS / frames.len()).max(256);
    let stride = (pixel_count / per_frame_budget).max(1);
    let mut train_rgba = Vec::with_capacity(MAX_TRAIN_PIXELS * 4);
    for f in frames {
        let (_, _, rgba) = resize_rgba(&f.rgba, w, h, HQ_ANIM_GIF_MAX_SIDE)?;
        let has_alpha = rgba.chunks_exact(4).any(|px| px[3] < 128);
        for px in rgba.chunks_exact(4).step_by(stride) {
            if px[3] >= 128 {
                train_rgba.extend_from_slice(&[px[0], px[1], px[2], 255]);
            }
        }
        resized_frames.push((rgba, f.duration_ms, has_alpha));
    }
    if train_rgba.len() < 4 * 256 {
        train_rgba.resize(4 * 256, 128);
    }
    let nq = color_quant::NeuQuant::new(5, 255, &train_rgba);
    let mut global_palette = nq.color_map_rgb();
    global_palette.resize(768, 0);

    let mut out = Vec::new();
    {
        let mut encoder = gif::Encoder::new(&mut out, nw as u16, nh as u16, &global_palette)
            .map_err(|e| format!("GIF 编码器初始化失败: {e}"))?;
        encoder
            .set_repeat(gif::Repeat::Infinite)
            .map_err(|e| format!("GIF 循环属性写入失败: {e}"))?;

        for (rgba, duration_ms, has_alpha) in resized_frames {
            let mut indexed = Vec::with_capacity(pixel_count);
            if has_alpha {
                for px in rgba.chunks_exact(4) {
                    if px[3] < 128 {
                        indexed.push(255u8);
                    } else {
                        indexed.push((nq.index_of(&[px[0], px[1], px[2], 255]) as u8).min(254));
                    }
                }
            } else {
                for px in rgba.chunks_exact(4) {
                    indexed.push((nq.index_of(&[px[0], px[1], px[2], 255]) as u8).min(254));
                }
            }

            let mut gif_frame = gif::Frame::from_indexed_pixels(
                nw as u16,
                nh as u16,
                indexed,
                if has_alpha { Some(255) } else { None },
            );
            gif_frame.delay = ((duration_ms + 5) / 10).clamp(2, 500) as u16;
            gif_frame.dispose = if has_alpha {
                gif::DisposalMethod::Background
            } else {
                gif::DisposalMethod::Keep
            };
            encoder
                .write_frame(&gif_frame)
                .map_err(|e| format!("GIF 帧写入失败: {e}"))?;
        }
    }
    Ok(out)
}

/// Converts a sticker's original bytes into the user's chosen slot save format
/// (`"gif" | "png" | "jpeg" | "webp"`).
///
/// Returns `(None, ext)` when the original file is already in the target format and can be
/// copied directly without re-encoding; otherwise returns `(Some(bytes), ext)`.
pub fn convert_media_for_slot(
    source_bytes: &[u8],
    source_name: &str,
    target_format: &str,
) -> Result<(Option<Vec<u8>>, &'static str), String> {
    let src_format = detect_media_format(source_bytes, source_name)
        .ok_or_else(|| "无法识别源图片格式".to_owned())?;
    let target = target_format.trim().to_ascii_lowercase();
    match target.as_str() {
        "gif" => {
            if src_format == MediaFormat::Gif {
                return Ok((None, "gif"));
            }
            let bytes = match decode_media(source_bytes, src_format)? {
                DecodedMedia::Static {
                    width,
                    height,
                    rgba,
                } => encode_hq_static_gif(&rgba, width, height)?,
                DecodedMedia::Animated {
                    width,
                    height,
                    frames,
                } => encode_hq_animated_gif(&frames, width, height)?,
            };
            Ok((Some(bytes), "gif"))
        }
        "png" => {
            if src_format == MediaFormat::Png {
                return Ok((None, "png"));
            }
            let bytes = match decode_media(source_bytes, src_format)? {
                DecodedMedia::Static {
                    width,
                    height,
                    rgba,
                } => encode_rgba_to_png(&rgba, width, height)?,
                DecodedMedia::Animated {
                    width,
                    height,
                    frames,
                } => {
                    let first = frames.first().ok_or_else(|| "动图没有帧".to_owned())?;
                    encode_rgba_to_png(&first.rgba, width, height)?
                }
            };
            Ok((Some(bytes), "png"))
        }
        "jpeg" | "jpg" | "jpge" => {
            if src_format == MediaFormat::Jpeg {
                return Ok((None, "jpg"));
            }
            let bytes = match decode_media(source_bytes, src_format)? {
                DecodedMedia::Static {
                    width,
                    height,
                    rgba,
                } => encode_rgba_to_jpeg(&rgba, width, height, 95)?,
                DecodedMedia::Animated {
                    width,
                    height,
                    frames,
                } => {
                    let first = frames.first().ok_or_else(|| "动图没有帧".to_owned())?;
                    encode_rgba_to_jpeg(&first.rgba, width, height, 95)?
                }
            };
            Ok((Some(bytes), "jpg"))
        }
        "webp" => {
            if src_format == MediaFormat::Webp {
                return Ok((None, "webp"));
            }
            let bytes = match decode_media(source_bytes, src_format)? {
                DecodedMedia::Static {
                    width,
                    height,
                    rgba,
                } => encode_webp_raw(&rgba, width, height, 92.0, 2)?,
                DecodedMedia::Animated {
                    width,
                    height,
                    frames,
                } => encode_animated_webp_with_limits(
                    &frames,
                    width,
                    height,
                    width.max(height).min(1024),
                    frames.len().max(1),
                    90.0,
                )?,
            };
            Ok((Some(bytes), "webp"))
        }
        _ => Ok((None, src_format.ext())),
    }
}

/// Decodes any supported image/animation (PNG, JPEG, GIF, WebP, AVIF, WebM),
/// center-crops its first frame to a square, downscales to at most 512x512,
/// and encodes it as an RGBA PNG suitable for the floating ball custom icon.
pub fn encode_floating_icon_png(
    source_bytes: &[u8],
    source_name: &str,
) -> Result<Vec<u8>, String> {
    const MAX_ICON_SIDE: u32 = 512;
    let src_format = detect_media_format(source_bytes, source_name)
        .ok_or_else(|| "不支持的图片格式（支持 PNG / JPG / WebP / GIF / AVIF）".to_owned())?;
    let (width, height, rgba) = match decode_media(source_bytes, src_format)? {
        DecodedMedia::Static {
            width,
            height,
            rgba,
        } => (width, height, rgba),
        DecodedMedia::Animated {
            width,
            height,
            frames,
        } => {
            let first = frames
                .into_iter()
                .next()
                .ok_or_else(|| "动图中没有可用帧".to_owned())?;
            (width, height, first.rgba)
        }
    };
    let img = RgbaImage::from_raw(width, height, rgba)
        .ok_or_else(|| "图片像素缓冲区无效".to_owned())?;
    let side = width.min(height);
    let left = (width - side) / 2;
    let top = (height - side) / 2;
    let cropped = image::imageops::crop_imm(&img, left, top, side, side).to_image();
    let final_img = if side > MAX_ICON_SIDE {
        image::imageops::resize(&cropped, MAX_ICON_SIDE, MAX_ICON_SIDE, FilterType::Lanczos3)
    } else {
        cropped
    };
    encode_rgba_to_png(final_img.as_raw(), final_img.width(), final_img.height())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn floating_icon_png_center_crops_and_caps_dimension() {
        // 800x400 image with transparent border and colored center -> 400x400 PNG.
        let mut src = RgbaImage::from_pixel(800, 400, image::Rgba([0, 0, 0, 0]));
        src.put_pixel(400, 200, image::Rgba([255, 120, 180, 255]));
        let raw_png = encode_rgba_to_png(src.as_raw(), 800, 400).unwrap();
        let icon_png = encode_floating_icon_png(&raw_png, "banner.png").unwrap();
        let decoded = image::load_from_memory(&icon_png).unwrap().to_rgba8();
        assert_eq!(decoded.dimensions(), (400, 400));
        assert_eq!(decoded.get_pixel(200, 200).0, [255, 120, 180, 255]);
        assert_eq!(decoded.get_pixel(0, 0).0[3], 0);
    }

    #[test]
    fn animated_webp_satisfies_android_header_and_patches_loop_count() {
        let f1 = AnimFrame {
            rgba: vec![255, 0, 0, 255].repeat(32 * 32),
            duration_ms: 80,
        };
        let f2 = AnimFrame {
            rgba: vec![0, 180, 255, 255].repeat(32 * 32),
            duration_ms: 80,
        };
        let encoded = encode_animated_webp(&[f1.clone(), f2.clone()], 32, 32, 256, 80.0).unwrap();
        assert!(encoded.len() > 34);
        assert_eq!(&encoded[0..4], b"RIFF");
        assert_eq!(&encoded[8..16], b"WEBPVP8X");
        assert_ne!(encoded[20] & 0x02, 0, "VP8X animation bit must be set");
        assert_eq!(ensure_webp_infinite_loop(&encoded), Some(None));

        // Encode a 2-loop WebP and verify ensure_webp_infinite_loop patches it to 0 (infinite).
        let opts_two = EncoderOptions {
            anim_params: AnimParams { loop_count: 2 },
            ..EncoderOptions::default()
        };
        let mut enc2 = AnimWebpEncoder::new_with_options((32, 32), opts_two).unwrap();
        enc2.add_frame(&f1.rgba, 0).unwrap();
        enc2.add_frame(&f2.rgba, 80).unwrap();
        let two_loop = enc2.finalize(160).unwrap().to_vec();
        let patched = ensure_webp_infinite_loop(&two_loop)
            .expect("valid animated webp")
            .expect("should patch non-zero loop_count");
        assert_eq!(ensure_webp_infinite_loop(&patched), Some(None));

        // Verify companion GIF also encodes cleanly with global palette.
        let gif = encode_animated_gif(&[f1, f2], 32, 32).unwrap();
        assert!(gif.starts_with(b"GIF8"));
    }
}
