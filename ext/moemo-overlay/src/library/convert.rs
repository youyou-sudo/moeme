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

use image::{RgbaImage, imageops::FilterType};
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

/// Fast indexed GIF decoder (`gif::ColorOutput::Indexed`) that composites dirty-rect sub-frames
/// directly onto a single RGBA8888 canvas buffer (`4x–8x` faster than `image::codecs::gif::GifDecoder`).
fn decode_gif_fast(bytes: &[u8]) -> Result<DecodedMedia, String> {
    let mut opts = gif::DecodeOptions::new();
    opts.set_color_output(gif::ColorOutput::Indexed);
    let mut decoder = opts
        .read_info(Cursor::new(bytes))
        .map_err(|e| format!("GIF 解码失败: {e}"))?;

    let w = u32::from(decoder.width());
    let h = u32::from(decoder.height());
    if w == 0 || h == 0 {
        return Err("GIF 尺寸无效".into());
    }
    let w_usize = w as usize;
    let h_usize = h as usize;
    let canvas_bytes = w_usize
        .checked_mul(h_usize)
        .and_then(|px| px.checked_mul(4))
        .ok_or_else(|| "GIF 画布尺寸溢出".to_owned())?;

    fn build_rgba_lut(pal: &[u8]) -> [[u8; 4]; 256] {
        let mut lut = [[0u8, 0u8, 0u8, 255u8]; 256];
        for (idx, rgb) in pal.chunks_exact(3).take(256).enumerate() {
            lut[idx] = [rgb[0], rgb[1], rgb[2], 255];
        }
        lut
    }

    let global_lut = decoder
        .global_palette()
        .map(build_rgba_lut)
        .unwrap_or([[0u8, 0u8, 0u8, 255u8]; 256]);

    let mut canvas = vec![0u8; canvas_bytes];
    let mut prev_rect_backup: Vec<u8> = Vec::new();
    let mut frames: Vec<AnimFrame> = Vec::new();

    while let Some(frame) = decoder
        .read_next_frame()
        .map_err(|e| format!("GIF 帧解码失败: {e}"))?
    {
        let local_lut;
        let pal_lut: &[[u8; 4]; 256] = if let Some(ref lp) = frame.palette {
            local_lut = build_rgba_lut(lp);
            &local_lut
        } else {
            &global_lut
        };

        let fx = usize::from(frame.left);
        let fy = usize::from(frame.top);
        let fw = usize::from(frame.width);
        let fh = usize::from(frame.height);
        let eff_w = fw.min(w_usize.saturating_sub(fx));
        let eff_h = fh.min(h_usize.saturating_sub(fy));

        let dispose = frame.dispose;
        if dispose == gif::DisposalMethod::Previous && eff_w > 0 && eff_h > 0 {
            prev_rect_backup.clear();
            prev_rect_backup.reserve(eff_w * eff_h * 4);
            for ry in 0..eff_h {
                let start = ((fy + ry) * w_usize + fx) * 4;
                prev_rect_backup.extend_from_slice(&canvas[start..start + eff_w * 4]);
            }
        }

        let buf = frame.buffer.as_ref();
        if eff_w > 0 && eff_h > 0 {
            if let Some(tr_idx) = frame.transparent {
                for ry in 0..eff_h {
                    let src_off = ry * fw;
                    if src_off + eff_w > buf.len() {
                        break;
                    }
                    let src_row = &buf[src_off..src_off + eff_w];
                    let dst_off = ((fy + ry) * w_usize + fx) * 4;
                    let dst_row = &mut canvas[dst_off..dst_off + eff_w * 4];
                    for (&ci, dst_px) in src_row.iter().zip(dst_row.chunks_exact_mut(4)) {
                        if ci != tr_idx {
                            dst_px.copy_from_slice(&pal_lut[ci as usize]);
                        }
                    }
                }
            } else {
                for ry in 0..eff_h {
                    let src_off = ry * fw;
                    if src_off + eff_w > buf.len() {
                        break;
                    }
                    let src_row = &buf[src_off..src_off + eff_w];
                    let dst_off = ((fy + ry) * w_usize + fx) * 4;
                    let dst_row = &mut canvas[dst_off..dst_off + eff_w * 4];
                    for (&ci, dst_px) in src_row.iter().zip(dst_row.chunks_exact_mut(4)) {
                        dst_px.copy_from_slice(&pal_lut[ci as usize]);
                    }
                }
            }
        }

        let raw_ms = i32::from(frame.delay) * 10;
        let ms = normalize_frame_duration_ms(raw_ms);
        frames.push(AnimFrame {
            rgba: canvas.clone(),
            duration_ms: ms,
        });

        match dispose {
            gif::DisposalMethod::Background => {
                if eff_w > 0 && eff_h > 0 {
                    for ry in 0..eff_h {
                        let dst_off = ((fy + ry) * w_usize + fx) * 4;
                        canvas[dst_off..dst_off + eff_w * 4].fill(0);
                    }
                }
            }
            gif::DisposalMethod::Previous => {
                if eff_w > 0 && eff_h > 0 && prev_rect_backup.len() == eff_w * eff_h * 4 {
                    for ry in 0..eff_h {
                        let dst_off = ((fy + ry) * w_usize + fx) * 4;
                        let bak_off = ry * eff_w * 4;
                        canvas[dst_off..dst_off + eff_w * 4]
                            .copy_from_slice(&prev_rect_backup[bak_off..bak_off + eff_w * 4]);
                    }
                }
            }
            gif::DisposalMethod::Any | gif::DisposalMethod::Keep => {}
        }
    }

    if frames.is_empty() {
        return Err("GIF 中没有有效帧".into());
    }
    if frames.len() == 1 {
        let only = frames.into_iter().next().unwrap();
        return Ok(DecodedMedia::Static {
            width: w,
            height: h,
            rgba: only.rgba,
        });
    }
    Ok(DecodedMedia::Animated {
        width: w,
        height: h,
        frames,
    })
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
        MediaFormat::Gif => decode_gif_fast(bytes),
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

#[derive(Clone, Copy)]
struct TapSpan {
    start: u32,
    weight_offset: u32,
    len: u16,
}

struct Tap1DTable {
    spans: Vec<TapSpan>,
    weights: Vec<i16>,
}

impl Tap1DTable {
    /// Precomputes normalized Q14 (`16384 == 1.0`) 1D `FilterType::Triangle` resampling taps
    /// once per `(src_len -> dst_len)` dimension so multi-frame animations and high-res photos
    /// avoid per-pixel floating-point weight recomputation while preserving anti-aliased quality.
    fn build_triangle(src_len: u32, dst_len: u32) -> Self {
        const FP_ONE: i32 = 1 << 14;
        let src_n = src_len.max(1) as usize;
        let dst_n = dst_len.max(1) as usize;
        let ratio = (src_n as f32) / (dst_n as f32);
        let scale = ratio.max(1.0);
        let support = scale;

        let approx_taps = ((support.ceil() as usize) * 2 + 2).max(2);
        let mut spans = Vec::with_capacity(dst_n);
        let mut weights = Vec::with_capacity(dst_n * approx_taps);
        let mut raw_w: Vec<f32> = Vec::with_capacity(approx_taps);

        for out_i in 0..dst_n {
            let center = (out_i as f32 + 0.5) * ratio;
            let left = ((center - support).floor() as isize).clamp(0, src_n as isize - 1) as usize;
            let right = ((center + support).ceil() as isize).clamp(left as isize + 1, src_n as isize) as usize;

            raw_w.clear();
            let mut sum_f = 0.0f32;
            for k in left..right {
                let x = ((k as f32 + 0.5) - center) / scale;
                let w = (1.0 - x.abs()).max(0.0);
                raw_w.push(w);
                sum_f += w;
            }

            let weight_offset = weights.len() as u32;
            if sum_f <= 1e-7 {
                let fallback = ((center - 0.5).round() as isize).clamp(0, src_n as isize - 1) as u32;
                weights.push(FP_ONE as i16);
                spans.push(TapSpan {
                    start: fallback,
                    weight_offset,
                    len: 1,
                });
                continue;
            }

            // Trim leading/trailing zero taps so inner loops touch only active pixels.
            let inv = (FP_ONE as f32) / sum_f;
            let mut q_vals: Vec<i16> = raw_w
                .iter()
                .map(|&w| (w * inv).round().clamp(0.0, FP_ONE as f32) as i16)
                .collect();

            let first_nz = q_vals.iter().position(|&q| q > 0).unwrap_or(0);
            let last_nz = q_vals.iter().rposition(|&q| q > 0).unwrap_or(first_nz);
            let trimmed = &mut q_vals[first_nz..=last_nz];
            let q_sum: i32 = trimmed.iter().map(|&q| q as i32).sum();
            let diff = FP_ONE - q_sum;
            if diff != 0 {
                if let Some(max_slot) = trimmed.iter_mut().max_by_key(|q| **q) {
                    *max_slot = (*max_slot as i32 + diff).clamp(0, FP_ONE) as i16;
                }
            }
            let len = trimmed.len() as u16;
            weights.extend_from_slice(trimmed);
            spans.push(TapSpan {
                start: (left + first_nz) as u32,
                weight_offset,
                len,
            });
        }

        Self { spans, weights }
    }
}

#[inline]
fn resize_horiz_row(src_row: &[u8], dst_row: &mut [u8], x_table: &Tap1DTable) {
    let weights_all = x_table.weights.as_slice();
    for (out_x, span) in x_table.spans.iter().enumerate() {
        let mut r_acc: i32 = 1 << 13;
        let mut g_acc: i32 = 1 << 13;
        let mut b_acc: i32 = 1 << 13;
        let mut a_acc: i32 = 1 << 13;

        let len = span.len as usize;
        let w_off = span.weight_offset as usize;
        let tap_w = &weights_all[w_off..w_off + len];
        let src_start = (span.start as usize) * 4;
        let src_slice = &src_row[src_start..src_start + len * 4];

        for (px, &w_i16) in src_slice.chunks_exact(4).zip(tap_w.iter()) {
            let w = w_i16 as i32;
            r_acc += (px[0] as i32) * w;
            g_acc += (px[1] as i32) * w;
            b_acc += (px[2] as i32) * w;
            a_acc += (px[3] as i32) * w;
        }

        let dst_off = out_x * 4;
        dst_row[dst_off] = (r_acc >> 14).clamp(0, 255) as u8;
        dst_row[dst_off + 1] = (g_acc >> 14).clamp(0, 255) as u8;
        dst_row[dst_off + 2] = (b_acc >> 14).clamp(0, 255) as u8;
        dst_row[dst_off + 3] = (a_acc >> 14).clamp(0, 255) as u8;
    }
}

fn resize_rgba_with_tables(
    rgba: &[u8],
    w: u32,
    h: u32,
    nw: u32,
    nh: u32,
    x_table: &Tap1DTable,
    y_table: &Tap1DTable,
    horiz_scratch: &mut Vec<u8>,
    acc_scratch: &mut Vec<i32>,
) -> Vec<u8> {
    let src_row_bytes = (w as usize) * 4;
    let dst_row_bytes = (nw as usize) * 4;
    let h_usize = h as usize;
    let nh_usize = nh as usize;

    let horiz_needed = h_usize * dst_row_bytes;
    if horiz_scratch.len() < horiz_needed {
        horiz_scratch.resize(horiz_needed, 0);
    }
    let horiz_buf = &mut horiz_scratch[..horiz_needed];

    for y in 0..h_usize {
        let s_row = &rgba[y * src_row_bytes..(y + 1) * src_row_bytes];
        let d_row = &mut horiz_buf[y * dst_row_bytes..(y + 1) * dst_row_bytes];
        resize_horiz_row(s_row, d_row, x_table);
    }

    if acc_scratch.len() < dst_row_bytes {
        acc_scratch.resize(dst_row_bytes, 0);
    }
    let acc_row = &mut acc_scratch[..dst_row_bytes];

    let mut out = vec![0u8; nh_usize * dst_row_bytes];
    let y_weights_all = y_table.weights.as_slice();

    for (out_y, span) in y_table.spans.iter().enumerate() {
        acc_row.fill(1 << 13);
        let len = span.len as usize;
        let w_off = span.weight_offset as usize;
        let tap_w = &y_weights_all[w_off..w_off + len];
        let start_y = span.start as usize;

        for (t, &w_i16) in tap_w.iter().enumerate() {
            let w_val = w_i16 as i32;
            let h_row = &horiz_buf[(start_y + t) * dst_row_bytes..(start_y + t + 1) * dst_row_bytes];
            for (acc, &v) in acc_row.iter_mut().zip(h_row.iter()) {
                *acc += (v as i32) * w_val;
            }
        }

        let dst_row = &mut out[out_y * dst_row_bytes..(out_y + 1) * dst_row_bytes];
        for (d, &acc) in dst_row.iter_mut().zip(acc_row.iter()) {
            *d = (acc >> 14).clamp(0, 255) as u8;
        }
    }

    out
}

fn resize_image(img: &RgbaImage, max_side: u32) -> RgbaImage {
    let (w, h) = (img.width(), img.height());
    let (nw, nh) = scaled_dims(w, h, max_side);
    if nw == w && nh == h {
        return img.clone();
    }
    if let Ok((_, _, raw)) = resize_rgba(img.as_raw(), w, h, max_side)
        && let Some(buf) = RgbaImage::from_raw(nw, nh, raw)
    {
        return buf;
    }
    image::imageops::resize(img, nw, nh, FilterType::Triangle)
}

fn resize_rgba(rgba: &[u8], w: u32, h: u32, max_side: u32) -> Result<(u32, u32, Vec<u8>), String> {
    let expected = (w as usize)
        .checked_mul(h as usize)
        .and_then(|px| px.checked_mul(4))
        .ok_or_else(|| "RGBA 缓冲区尺寸溢出".to_owned())?;
    if rgba.len() < expected {
        return Err("RGBA 缓冲区尺寸不匹配".to_owned());
    }
    let (nw, nh) = scaled_dims(w, h, max_side);
    if nw == w && nh == h {
        return Ok((w, h, rgba[..expected].to_vec()));
    }
    let x_table = Tap1DTable::build_triangle(w, nw);
    let y_table = Tap1DTable::build_triangle(h, nh);

    // Multi-thread large static photos (>= 1 MP, e.g. 4K X photos) across cores.
    if (w as usize) * (h as usize) >= 1_000_000 {
        let src_row_bytes = (w as usize) * 4;
        let dst_row_bytes = (nw as usize) * 4;
        let h_usize = h as usize;
        let nh_usize = nh as usize;
        let workers = std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(4)
            .clamp(1, 8);

        if workers > 1 {
            let mut horiz_buf = vec![0u8; h_usize * dst_row_bytes];
            let h_chunk_rows = h_usize.div_ceil(workers).max(1);
            std::thread::scope(|s| {
                for (c_idx, dst_chunk) in horiz_buf.chunks_mut(h_chunk_rows * dst_row_bytes).enumerate() {
                    let row_start = c_idx * h_chunk_rows;
                    let rows = dst_chunk.len() / dst_row_bytes;
                    let src_chunk = &rgba[row_start * src_row_bytes..(row_start + rows) * src_row_bytes];
                    let xt = &x_table;
                    s.spawn(move || {
                        for r in 0..rows {
                            resize_horiz_row(
                                &src_chunk[r * src_row_bytes..(r + 1) * src_row_bytes],
                                &mut dst_chunk[r * dst_row_bytes..(r + 1) * dst_row_bytes],
                                xt,
                            );
                        }
                    });
                }
            });

            let mut out = vec![0u8; nh_usize * dst_row_bytes];
            let v_chunk_rows = nh_usize.div_ceil(workers).max(1);
            std::thread::scope(|s| {
                let hb = horiz_buf.as_slice();
                let yt = &y_table;
                for (c_idx, out_chunk) in out.chunks_mut(v_chunk_rows * dst_row_bytes).enumerate() {
                    let out_y_start = c_idx * v_chunk_rows;
                    let rows = out_chunk.len() / dst_row_bytes;
                    s.spawn(move || {
                        let mut acc_row = vec![0i32; dst_row_bytes];
                        let yw = yt.weights.as_slice();
                        for r in 0..rows {
                            let span = &yt.spans[out_y_start + r];
                            acc_row.fill(1 << 13);
                            let len = span.len as usize;
                            let w_off = span.weight_offset as usize;
                            let tap_w = &yw[w_off..w_off + len];
                            let start_y = span.start as usize;
                            for (t, &w_i16) in tap_w.iter().enumerate() {
                                let w_val = w_i16 as i32;
                                let h_row = &hb[(start_y + t) * dst_row_bytes..(start_y + t + 1) * dst_row_bytes];
                                for (acc, &v) in acc_row.iter_mut().zip(h_row.iter()) {
                                    *acc += (v as i32) * w_val;
                                }
                            }
                            let dst_row = &mut out_chunk[r * dst_row_bytes..(r + 1) * dst_row_bytes];
                            for (d, &acc) in dst_row.iter_mut().zip(acc_row.iter()) {
                                *d = (acc >> 14).clamp(0, 255) as u8;
                            }
                        }
                    });
                }
            });
            return Ok((nw, nh, out));
        }
    }

    let mut horiz_scratch = Vec::new();
    let mut acc_scratch = Vec::new();
    let out = resize_rgba_with_tables(
        &rgba[..expected],
        w,
        h,
        nw,
        nh,
        &x_table,
        &y_table,
        &mut horiz_scratch,
        &mut acc_scratch,
    );
    Ok((nw, nh, out))
}

/// Resizes a slice of animation frames sharing `(w, h) -> (nw, nh)` using one precomputed
/// separable Triangle tap table, optionally across worker threads.
fn resize_anim_frames_batch(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    allow_parallel: bool,
) -> Result<(u32, u32, Vec<Vec<u8>>), String> {
    let expected = (w as usize)
        .checked_mul(h as usize)
        .and_then(|px| px.checked_mul(4))
        .ok_or_else(|| "RGBA 缓冲区尺寸溢出".to_owned())?;
    for f in frames {
        if f.rgba.len() < expected {
            return Err("RGBA 缓冲区尺寸不匹配".to_owned());
        }
    }
    let (nw, nh) = scaled_dims(w, h, max_side);
    if nw == w && nh == h {
        return Ok((w, h, frames.iter().map(|f| f.rgba[..expected].to_vec()).collect()));
    }

    let x_table = Tap1DTable::build_triangle(w, nw);
    let y_table = Tap1DTable::build_triangle(h, nh);
    let n = frames.len();
    let workers = if allow_parallel && n >= 4 {
        std::thread::available_parallelism()
            .map(|c| c.get())
            .unwrap_or(4)
            .clamp(1, 8)
            .min(n)
    } else {
        1
    };

    if workers <= 1 {
        let mut horiz_scratch = Vec::new();
        let mut acc_scratch = Vec::new();
        let mut out = Vec::with_capacity(n);
        for f in frames {
            out.push(resize_rgba_with_tables(
                &f.rgba[..expected],
                w,
                h,
                nw,
                nh,
                &x_table,
                &y_table,
                &mut horiz_scratch,
                &mut acc_scratch,
            ));
        }
        return Ok((nw, nh, out));
    }

    let mut slots: Vec<Vec<u8>> = (0..n).map(|_| Vec::new()).collect();
    let cursor = std::sync::atomic::AtomicUsize::new(0);
    let slots_ptr_addr = slots.as_mut_ptr() as usize;

    std::thread::scope(|s| {
        let xt = &x_table;
        let yt = &y_table;
        let cursor_ref = &cursor;
        for _ in 0..workers {
            s.spawn(move || {
                let mut horiz_scratch = Vec::new();
                let mut acc_scratch = Vec::new();
                loop {
                    let idx = cursor_ref.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    if idx >= n {
                        break;
                    }
                    let resized = resize_rgba_with_tables(
                        &frames[idx].rgba[..expected],
                        w,
                        h,
                        nw,
                        nh,
                        xt,
                        yt,
                        &mut horiz_scratch,
                        &mut acc_scratch,
                    );
                    // SAFETY: each `idx < n` is claimed uniquely via `fetch_add(1)`.
                    unsafe {
                        let slot = &mut *(slots_ptr_addr as *mut Vec<u8>).add(idx);
                        *slot = resized;
                    }
                }
            });
        }
    });

    Ok((nw, nh, slots))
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
            config.thread_level = i32::from(w.max(h) >= 512);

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

/// Samples animation frames down to `max_frames` by borrowing pixel slices (zero `Vec<u8>` clones)
/// while preserving total playback duration.
fn sample_frame_refs(frames: &[AnimFrame], max_frames: usize) -> Vec<(&[u8], u32)> {
    if frames.len() <= max_frames || max_frames < 2 {
        return frames
            .iter()
            .map(|f| (f.rgba.as_slice(), f.duration_ms.max(16)))
            .collect();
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
        out.push((frames[start_idx].rgba.as_slice(), dur_sum.max(16)));
    }
    out
}

/// Samples animation frames down to `max_frames` while preserving total playback duration.
fn sample_frames(frames: &[AnimFrame], max_frames: usize) -> Vec<AnimFrame> {
    sample_frame_refs(frames, max_frames)
        .into_iter()
        .map(|(rgba, duration_ms)| AnimFrame {
            rgba: rgba.to_vec(),
            duration_ms,
        })
        .collect()
}

#[inline]
fn put_u24_le(out: &mut Vec<u8>, val: u32) {
    out.push((val & 0xFF) as u8);
    out.push(((val >> 8) & 0xFF) as u8);
    out.push(((val >> 16) & 0xFF) as u8);
}

/// Extracts raw `VP8 ` / `VP8L` / `ALPH` image subchunks (with RIFF even padding preserved)
/// from a single-frame `RIFF....WEBP` buffer for embedding inside an RFC 9649 `ANMF` chunk.
fn extract_anmf_bitstream_chunks(single_webp: &[u8]) -> Option<Vec<u8>> {
    if single_webp.len() < 20
        || &single_webp[0..4] != b"RIFF"
        || &single_webp[8..12] != b"WEBP"
    {
        return None;
    }
    let mut out = Vec::with_capacity(single_webp.len() - 12);
    let mut pos = 12usize;
    let mut saw_image = false;
    while pos + 8 <= single_webp.len() {
        let tag = &single_webp[pos..pos + 4];
        let chunk_len = u32::from_le_bytes([
            single_webp[pos + 4],
            single_webp[pos + 5],
            single_webp[pos + 6],
            single_webp[pos + 7],
        ]) as usize;
        let payload_start = pos + 8;
        let payload_end = payload_start.checked_add(chunk_len)?;
        if payload_end > single_webp.len() {
            return None;
        }
        let padded = chunk_len + (chunk_len & 1);
        if matches!(tag, b"VP8 " | b"VP8L" | b"ALPH") {
            out.extend_from_slice(&single_webp[pos..payload_end]);
            if (chunk_len & 1) != 0 {
                out.push(0);
            }
            if matches!(tag, b"VP8 " | b"VP8L") {
                saw_image = true;
            }
        }
        pos = payload_start.checked_add(padded)?;
    }
    if saw_image { Some(out) } else { None }
}

/// Multi-core RFC 9649 animated WebP encoder for fully opaque animations:
/// - Merges identical consecutive frames and crops changed regions to even-aligned dirty rects
/// - Encodes every `ANMF` frame's `VP8 ` bitstream concurrently across worker threads (`method = 0`)
/// - Writes canonical `RIFF..WEBPVP8X` + `ANIM(loop_count=0)` + `ANMF` container recognized natively
///   by Android `SkWebpCodec` / `AnimatedImageDrawable` and `webp_animation::Decoder`.
fn try_encode_opaque_animated_webp_parallel(
    frame_bufs: &[&[u8]],
    durations_ms: &[u32],
    nw: u32,
    nh: u32,
    quality: f32,
    allow_parallel: bool,
) -> Option<Vec<u8>> {
    if frame_bufs.len() < 2
        || frame_bufs.len() != durations_ms.len()
        || nw < 2
        || nh < 2
        || nw > 16_383
        || nh > 16_383
    {
        return None;
    }
    let nw_usize = nw as usize;
    let nh_usize = nh as usize;
    let expected = nw_usize.checked_mul(nh_usize)?.checked_mul(4)?;

    // Fast alpha check: only take the opaque parallel ANMF path when all pixels have alpha == 255.
    for buf in frame_bufs {
        if buf.len() < expected {
            return None;
        }
        if buf[..expected].chunks_exact(4).any(|px| px[3] < 255) {
            return None;
        }
    }

    struct AnmfJob {
        frame_idx: usize,
        x: usize,
        y: usize,
        w: usize,
        h: usize,
        duration_ms: u32,
    }

    let mut jobs: Vec<AnmfJob> = Vec::with_capacity(frame_bufs.len());
    jobs.push(AnmfJob {
        frame_idx: 0,
        x: 0,
        y: 0,
        w: nw_usize,
        h: nh_usize,
        duration_ms: durations_ms[0].max(16),
    });

    for idx in 1..frame_bufs.len() {
        let dur = durations_ms[idx].max(16);
        match dirty_rect_opaque(frame_bufs[idx], frame_bufs[idx - 1], nw_usize, nh_usize) {
            None => {
                if let Some(last) = jobs.last_mut() {
                    last.duration_ms = last.duration_ms.saturating_add(dur).min(0x00FF_FFFF);
                }
            }
            Some((cx, cy, cw, ch)) => {
                // RFC 9649 ANMF stores Frame X/2 and Frame Y/2, so snap top-left to even coordinates
                // and keep sub-frame dimensions >= 2 px for YUV420 macroblock compatibility.
                let mut even_x = cx & !1;
                let mut even_y = cy & !1;
                let mut adj_w = cw + (cx - even_x);
                let mut adj_h = ch + (cy - even_y);
                if adj_w < 2 {
                    if even_x + 2 <= nw_usize {
                        adj_w = 2;
                    } else if even_x >= 2 {
                        even_x -= 2;
                        adj_w += 2;
                    } else {
                        even_x = 0;
                        adj_w = nw_usize;
                    }
                }
                if adj_h < 2 {
                    if even_y + 2 <= nh_usize {
                        adj_h = 2;
                    } else if even_y >= 2 {
                        even_y -= 2;
                        adj_h += 2;
                    } else {
                        even_y = 0;
                        adj_h = nh_usize;
                    }
                }
                jobs.push(AnmfJob {
                    frame_idx: idx,
                    x: even_x,
                    y: even_y,
                    w: adj_w.min(nw_usize - even_x),
                    h: adj_h.min(nh_usize - even_y),
                    duration_ms: dur,
                });
            }
        }
    }

    let encode_job = |job: &AnmfJob| -> Option<Vec<u8>> {
        let full = frame_bufs[job.frame_idx];
        let single_webp = if job.x == 0 && job.y == 0 && job.w == nw_usize && job.h == nh_usize {
            encode_webp_raw(&full[..expected], nw, nh, quality, 0).ok()?
        } else {
            let mut sub = Vec::with_capacity(job.w * job.h * 4);
            for ry in 0..job.h {
                let start = ((job.y + ry) * nw_usize + job.x) * 4;
                sub.extend_from_slice(&full[start..start + job.w * 4]);
            }
            encode_webp_raw(&sub, job.w as u32, job.h as u32, quality, 0).ok()?
        };
        extract_anmf_bitstream_chunks(&single_webp)
    };

    let num_jobs = jobs.len();
    let workers = if allow_parallel && num_jobs >= 3 {
        std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(4)
            .clamp(1, 8)
            .min(num_jobs)
    } else {
        1
    };

    let encoded_payloads: Vec<Option<Vec<u8>>> = if workers <= 1 {
        jobs.iter().map(encode_job).collect()
    } else {
        let mut slots: Vec<Option<Vec<u8>>> = (0..num_jobs).map(|_| None).collect();
        let cursor = std::sync::atomic::AtomicUsize::new(0);
        let slots_ptr_addr = slots.as_mut_ptr() as usize;
        std::thread::scope(|s| {
            let jobs_ref = &jobs;
            let cursor_ref = &cursor;
            let encode_ref = &encode_job;
            for _ in 0..workers {
                s.spawn(move || loop {
                    let j_idx = cursor_ref.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    if j_idx >= num_jobs {
                        break;
                    }
                    let res = encode_ref(&jobs_ref[j_idx]);
                    // SAFETY: each `j_idx < num_jobs` is claimed uniquely via `fetch_add(1)`.
                    unsafe {
                        let slot = &mut *(slots_ptr_addr as *mut Option<Vec<u8>>).add(j_idx);
                        *slot = res;
                    }
                });
            }
        });
        slots
    };

    let mut payloads = Vec::with_capacity(num_jobs);
    let mut total_anmf_bytes = 0usize;
    for p in encoded_payloads {
        let bytes = p?;
        total_anmf_bytes += 8 + 16 + bytes.len();
        payloads.push(bytes);
    }

    // 12 (RIFF..WEBP) + 18 (VP8X) + 14 (ANIM) + total_anmf_bytes
    let total_len = 12 + 18 + 14 + total_anmf_bytes;
    let riff_size = u32::try_from(total_len - 8).ok()?;
    let mut out = Vec::with_capacity(total_len);

    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&riff_size.to_le_bytes());
    out.extend_from_slice(b"WEBP");

    // VP8X chunk (animation flag 0x02)
    out.extend_from_slice(b"VP8X");
    out.extend_from_slice(&10u32.to_le_bytes());
    out.push(0x02);
    out.extend_from_slice(&[0, 0, 0]);
    put_u24_le(&mut out, nw - 1);
    put_u24_le(&mut out, nh - 1);

    // ANIM chunk (background = 0, loop_count = 0 infinite)
    out.extend_from_slice(b"ANIM");
    out.extend_from_slice(&6u32.to_le_bytes());
    out.extend_from_slice(&[0, 0, 0, 0]);
    out.extend_from_slice(&0u16.to_le_bytes());

    for (job, bitstream) in jobs.iter().zip(payloads.iter()) {
        let anmf_size = u32::try_from(16 + bitstream.len()).ok()?;
        out.extend_from_slice(b"ANMF");
        out.extend_from_slice(&anmf_size.to_le_bytes());
        put_u24_le(&mut out, (job.x / 2) as u32);
        put_u24_le(&mut out, (job.y / 2) as u32);
        put_u24_le(&mut out, (job.w - 1) as u32);
        put_u24_le(&mut out, (job.h - 1) as u32);
        put_u24_le(&mut out, job.duration_ms.clamp(16, 0x00FF_FFFF));
        // flags: bit 1 = 1 (do not blend, overwrite opaque dirty rect), bit 0 = 0 (keep canvas)
        out.push(0x02);
        out.extend_from_slice(bitstream);
    }

    Some(out)
}

/// Resizes borrowed RGBA frame slices sharing `(w, h) -> (nw, nh)` with one precomputed Triangle table.
fn resize_rgba_slices_batch(
    slices: &[&[u8]],
    w: u32,
    h: u32,
    max_side: u32,
    allow_parallel: bool,
) -> Result<(u32, u32, Vec<Vec<u8>>), String> {
    let expected = (w as usize)
        .checked_mul(h as usize)
        .and_then(|px| px.checked_mul(4))
        .ok_or_else(|| "RGBA 缓冲区尺寸溢出".to_owned())?;
    for s in slices {
        if s.len() < expected {
            return Err("RGBA 缓冲区尺寸不匹配".to_owned());
        }
    }
    let (nw, nh) = scaled_dims(w, h, max_side);
    if nw == w && nh == h {
        return Ok((w, h, slices.iter().map(|s| s[..expected].to_vec()).collect()));
    }

    let x_table = Tap1DTable::build_triangle(w, nw);
    let y_table = Tap1DTable::build_triangle(h, nh);
    let n = slices.len();
    let workers = if allow_parallel && n >= 4 {
        std::thread::available_parallelism()
            .map(|c| c.get())
            .unwrap_or(4)
            .clamp(1, 8)
            .min(n)
    } else {
        1
    };

    if workers <= 1 {
        let mut horiz_scratch = Vec::new();
        let mut acc_scratch = Vec::new();
        let mut out = Vec::with_capacity(n);
        for s in slices {
            out.push(resize_rgba_with_tables(
                &s[..expected],
                w,
                h,
                nw,
                nh,
                &x_table,
                &y_table,
                &mut horiz_scratch,
                &mut acc_scratch,
            ));
        }
        return Ok((nw, nh, out));
    }

    let mut slots: Vec<Vec<u8>> = (0..n).map(|_| Vec::new()).collect();
    let cursor = std::sync::atomic::AtomicUsize::new(0);
    let slots_ptr_addr = slots.as_mut_ptr() as usize;

    std::thread::scope(|sc| {
        let xt = &x_table;
        let yt = &y_table;
        let cursor_ref = &cursor;
        for _ in 0..workers {
            sc.spawn(move || {
                let mut horiz_scratch = Vec::new();
                let mut acc_scratch = Vec::new();
                loop {
                    let idx = cursor_ref.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                    if idx >= n {
                        break;
                    }
                    let resized = resize_rgba_with_tables(
                        &slices[idx][..expected],
                        w,
                        h,
                        nw,
                        nh,
                        xt,
                        yt,
                        &mut horiz_scratch,
                        &mut acc_scratch,
                    );
                    // SAFETY: each `idx < n` is claimed uniquely via `fetch_add(1)`.
                    unsafe {
                        let slot = &mut *(slots_ptr_addr as *mut Vec<u8>).add(idx);
                        *slot = resized;
                    }
                }
            });
        }
    });

    Ok((nw, nh, slots))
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
    encode_animated_webp_internal(frames, w, h, max_side, max_frames, quality, true)
}

fn encode_animated_webp_internal(
    frames: &[AnimFrame],
    w: u32,
    h: u32,
    max_side: u32,
    max_frames: usize,
    quality: f32,
    parallel_resize: bool,
) -> Result<Vec<u8>, String> {
    if frames.is_empty() {
        return Err("动图没有帧".into());
    }
    if frames.len() == 1 {
        return encode_still_webp(&frames[0].rgba, w, h, max_side, quality);
    }
    let sampled_refs = sample_frame_refs(frames, max_frames);
    let raw_slices: Vec<&[u8]> = sampled_refs.iter().map(|(s, _)| *s).collect();
    let durations: Vec<u32> = sampled_refs.iter().map(|(_, d)| *d).collect();
    let (nw, nh) = scaled_dims(w, h, max_side);

    let resized_owned: Option<Vec<Vec<u8>>> = if nw == w && nh == h {
        None
    } else {
        let (_, _, r) = resize_rgba_slices_batch(&raw_slices, w, h, max_side, parallel_resize)?;
        Some(r)
    };
    let active_slices: Vec<&[u8]> = match &resized_owned {
        Some(vecs) => vecs.iter().map(Vec::as_slice).collect(),
        None => raw_slices,
    };

    // Fast multi-core ANMF path for opaque animations (e.g. X/Twitter MP4 -> GIF imports).
    if let Some(fast_webp) = try_encode_opaque_animated_webp_parallel(
        &active_slices,
        &durations,
        nw,
        nh,
        quality,
        parallel_resize,
    ) {
        return Ok(fast_webp);
    }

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
    for (buf, &dur) in active_slices.iter().zip(durations.iter()) {
        encoder
            .add_frame(buf, ts_ms)
            .map_err(|e| format!("动态 WebP 帧写入失败: {e}"))?;
        ts_ms = ts_ms.saturating_add(dur.max(16) as i32);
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

/// Reusable per-thread scratch buffers for `quantize_adaptive_gifnom_strided` so
/// quantizing 100–600 frames incurs zero per-frame heap allocations for histogram,
/// median-cut partitioning, SoA palette search, and 24-bit epoch-tagged 5-6-5 LUT tables.
struct QuantScratch {
    counts: Vec<u32>,
    sums: Vec<[u32; 3]>,
    means: Vec<[f32; 3]>,
    /// 65,536 entries packed as `(lut_epoch << 8) | (palette_idx as u32)` (upper 24 bits = epoch).
    /// Eliminates the 128 KB per-frame `lut.fill(0)` memset completely!
    lut: Vec<u32>,
    lut_epoch: u32,
    exact_keys: Vec<u32>,
    exact_vals: Vec<u8>,
    exact_gen: Vec<u32>,
    cur_gen: u32,
    hist_keys: Vec<usize>,
    part_buf: Vec<usize>,
    pal_r: [i32; 256],
    pal_g: [i32; 256],
    pal_b: [i32; 256],
}

impl QuantScratch {
    fn new() -> Self {
        Self {
            counts: vec![0u32; 32768],
            sums: vec![[0u32; 3]; 32768],
            means: vec![[0.0f32; 3]; 32768],
            lut: vec![0u32; 65536],
            lut_epoch: 0,
            exact_keys: vec![0u32; 1024],
            exact_vals: vec![0u8; 1024],
            exact_gen: vec![0u32; 1024],
            cur_gen: 0,
            hist_keys: Vec::with_capacity(4096),
            part_buf: Vec::with_capacity(4096),
            pal_r: [1024; 256],
            pal_g: [1024; 256],
            pal_b: [1024; 256],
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

    #[inline]
    fn next_lut_epoch(&mut self) -> u32 {
        self.lut_epoch = self.lut_epoch.wrapping_add(1);
        if self.lut_epoch == 0 || self.lut_epoch > 0x00FF_FFFF {
            self.lut.fill(0);
            self.lut_epoch = 1;
        }
        self.lut_epoch
    }
}

/// Branchless SIMD-friendly nearest-palette lookup over padded SoA `(pal_r, pal_g, pal_b)`.
/// Packs `((err as u32) << 8) | (p as u32)` so `u32::min` (`vpminud` on AVX2 / `umin` on NEON)
/// selects the exact lowest perceptual error and breaks ties identically on smallest index `p`.
#[inline]
fn nearest_palette_idx_soa(
    r: i32,
    g: i32,
    b: i32,
    padded_len: usize,
    pal_r: &[i32; 256],
    pal_g: &[i32; 256],
    pal_b: &[i32; 256],
) -> u8 {
    let pr = &pal_r[..padded_len];
    let pg = &pal_g[..padded_len];
    let pb = &pal_b[..padded_len];
    let mut best_packed = u32::MAX;
    for p in 0..padded_len {
        let dr = r - pr[p];
        let dg = g - pg[p];
        let db = b - pb[p];
        let err = (((dr * dr + db * db) << 2) + dg * dg * 5) as u32;
        let packed = (err << 8) | (p as u32);
        if packed < best_packed {
            best_packed = packed;
        }
    }
    (best_packed & 0xFF) as u8
}

/// GifNom-compatible adaptive color quantizer operating directly on a strided sub-rectangle
/// `(left, top, width, height)` of `full_rgba` (zero intermediate cropped buffer allocation):
/// - Exact-color shortcut for flat art / anime frames (`<= limit` unique RGB colors)
/// - 5-5-5 RGB histogram with zero-alloc in-place perceptual `[1.0, 1.35, 0.85]` variance splits
/// - 24-bit epoch-tagged 5-6-5 LUT + branchless SIMD SoA palette lookup (bit-exact output).
#[allow(clippy::too_many_arguments)]
fn quantize_adaptive_gifnom_strided(
    full_rgba: &[u8],
    stride_px: usize,
    left: usize,
    top: usize,
    width: usize,
    height: usize,
    limit: usize,
    dither_strength: f32,
    scratch: &mut QuantScratch,
) -> (Vec<u8>, Vec<u8>) {
    let limit = limit.clamp(2, 256);
    let n = width * height;
    let mut indices = vec![0u8; n];
    if n == 0 {
        return (indices, vec![0, 0, 0]);
    }
    let row_len_bytes = width * 4;

    // Fast zero-allocation exact-color path for flat art / anime frames with <= `limit` unique colors.
    if dither_strength == 0.0 {
        let epoch = scratch.next_exact_gen();
        let mut exact_count = 0usize;
        let mut exact_palette: Vec<u8> = Vec::with_capacity(limit * 3);
        let mut exceeded = false;
        const MASK: usize = 1023;
        let mut out_i = 0usize;

        for y in 0..height {
            let row_start = ((top + y) * stride_px + left) * 4;
            let row_slice = &full_rgba[row_start..row_start + row_len_bytes];
            for px in row_slice.chunks_exact(4) {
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
                            indices[out_i] = idx;
                            exact_count += 1;
                        } else {
                            exceeded = true;
                        }
                        break;
                    }
                    if scratch.exact_keys[slot] == key {
                        indices[out_i] = scratch.exact_vals[slot];
                        break;
                    }
                    slot = (slot + 1) & MASK;
                }
                if exceeded {
                    break;
                }
                out_i += 1;
            }
            if exceeded {
                break;
            }
        }
        if !exceeded && !exact_palette.is_empty() {
            return (indices, exact_palette);
        }
    }

    // 5-5-5 RGB histogram (32,768 bins), tracking only touched keys in `scratch.hist_keys`.
    scratch.hist_keys.clear();
    for y in 0..height {
        let row_start = ((top + y) * stride_px + left) * 4;
        let row_slice = &full_rgba[row_start..row_start + row_len_bytes];
        for px in row_slice.chunks_exact(4) {
            let r = px[0] as u32;
            let g = px[1] as u32;
            let b = px[2] as u32;
            let k = (((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3)) as usize;
            if scratch.counts[k] == 0 {
                scratch.hist_keys.push(k);
            }
            scratch.counts[k] += 1;
            scratch.sums[k][0] += r;
            scratch.sums[k][1] += g;
            scratch.sums[k][2] += b;
        }
    }

    if scratch.hist_keys.is_empty() {
        return (indices, vec![0, 0, 0]);
    }

    for &k in &scratch.hist_keys {
        let inv_c = 1.0f32 / (scratch.counts[k] as f32);
        let s = scratch.sums[k];
        scratch.means[k] = [s[0] as f32 * inv_c, s[1] as f32 * inv_c, s[2] as f32 * inv_c];
    }

    #[derive(Clone, Copy)]
    struct VBoxRange {
        start: u32,
        end: u32,
        avg: [f32; 3],
        axis: u8,
        score: f32,
    }

    const PERCEPTUAL_W: [f32; 3] = [1.0, 1.35, 0.85];

    fn eval_box_range(
        keys_slice: &[usize],
        start: usize,
        end: usize,
        counts: &[u32],
        sums: &[[u32; 3]],
        means: &[[f32; 3]],
    ) -> VBoxRange {
        let mut weight = 0.0f32;
        let mut avg = [0.0f32; 3];
        let mut sq = [0.0f32; 3];
        for &k in &keys_slice[start..end] {
            weight += counts[k] as f32;
            let s = sums[k];
            let m = means[k];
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
        let mut axis = 0u8;
        let mut score = -1.0f32;
        if weight > 0.0 {
            let inv_w = 1.0f32 / weight;
            for c in 0..3 {
                avg[c] *= inv_w;
                let loss = (sq[c] - weight * avg[c] * avg[c]).max(0.0) * PERCEPTUAL_W[c];
                if loss > score {
                    axis = c as u8;
                    score = loss;
                }
            }
        }
        if end - start <= 1 {
            score = -1.0;
        }
        VBoxRange {
            start: start as u32,
            end: end as u32,
            avg,
            axis,
            score,
        }
    }

    let num_keys = scratch.hist_keys.len();
    if scratch.part_buf.len() < num_keys {
        scratch.part_buf.resize(num_keys, 0);
    }

    let mut boxes: [VBoxRange; 256] = [VBoxRange {
        start: 0,
        end: 0,
        avg: [0.0; 3],
        axis: 0,
        score: -1.0,
    }; 256];
    let mut box_count = 1usize;
    boxes[0] = eval_box_range(
        &scratch.hist_keys,
        0,
        num_keys,
        &scratch.counts,
        &scratch.sums,
        &scratch.means,
    );

    while box_count < limit {
        let mut best_idx = 0usize;
        for i in 1..box_count {
            if boxes[i].score > boxes[best_idx].score {
                best_idx = i;
            }
        }
        if boxes[best_idx].score <= 0.0 {
            break;
        }
        let b_start = boxes[best_idx].start as usize;
        let b_end = boxes[best_idx].end as usize;
        let axis = boxes[best_idx].axis as usize;
        let split_val = boxes[best_idx].avg[axis];

        // Stable zero-alloc partition preserving exact insertion order for bit-identical f32 sums.
        let mut left_len = 0usize;
        for &k in &scratch.hist_keys[b_start..b_end] {
            if scratch.means[k][axis] < split_val {
                scratch.part_buf[left_len] = k;
                left_len += 1;
            }
        }
        let span_len = b_end - b_start;
        if left_len == 0 || left_len == span_len {
            boxes[best_idx].score = -1.0;
            continue;
        }
        let mut cur = left_len;
        for &k in &scratch.hist_keys[b_start..b_end] {
            if !(scratch.means[k][axis] < split_val) {
                scratch.part_buf[cur] = k;
                cur += 1;
            }
        }
        scratch.hist_keys[b_start..b_end].copy_from_slice(&scratch.part_buf[..span_len]);
        let mid = b_start + left_len;

        boxes[best_idx] = eval_box_range(
            &scratch.hist_keys,
            b_start,
            mid,
            &scratch.counts,
            &scratch.sums,
            &scratch.means,
        );
        boxes[box_count] = eval_box_range(
            &scratch.hist_keys,
            mid,
            b_end,
            &scratch.counts,
            &scratch.sums,
            &scratch.means,
        );
        box_count += 1;
    }

    // Clear only touched histogram bins for next frame reuse.
    for &k in &scratch.hist_keys {
        scratch.counts[k] = 0;
        scratch.sums[k] = [0, 0, 0];
    }

    // Populate padded SoA palette arrays (`1024` sentinel prevents padding slots from ever winning).
    let padded_len = box_count.next_multiple_of(8).min(256);
    let mut flat_palette = Vec::with_capacity(box_count * 3);
    for (i, b) in boxes[..box_count].iter().enumerate() {
        let cr = b.avg[0].round().clamp(0.0, 255.0) as i32;
        let cg = b.avg[1].round().clamp(0.0, 255.0) as i32;
        let cb = b.avg[2].round().clamp(0.0, 255.0) as i32;
        scratch.pal_r[i] = cr;
        scratch.pal_g[i] = cg;
        scratch.pal_b[i] = cb;
        flat_palette.push(cr as u8);
        flat_palette.push(cg as u8);
        flat_palette.push(cb as u8);
    }
    for i in box_count..padded_len {
        scratch.pal_r[i] = 1024;
        scratch.pal_g[i] = 1024;
        scratch.pal_b[i] = 1024;
    }

    // 24-bit epoch-tagged 5-6-5 LUT (`(epoch << 8) | best_p`) — zero `lut.fill(0)` per frame!
    let lut_epoch = scratch.next_lut_epoch();
    let epoch_tag = lut_epoch << 8;
    let pal_r = scratch.pal_r;
    let pal_g = scratch.pal_g;
    let pal_b = scratch.pal_b;
    let lut = scratch.lut.as_mut_slice();

    if dither_strength > 0.0 {
        for y in 0..height {
            let row_start = ((top + y) * stride_px + left) * 4;
            let row_slice = &full_rgba[row_start..row_start + row_len_bytes];
            let out_row = &mut indices[y * width..(y + 1) * width];
            let y_bayer = (y & 3) << 2;
            for (x, (px, dst_idx)) in row_slice.chunks_exact(4).zip(out_row.iter_mut()).enumerate() {
                let d = (BAYER_4X4[(x & 3) + y_bayer] - 7.5) * dither_strength;
                let r = (px[0] as f32 + d).round().clamp(0.0, 255.0) as i32;
                let g = (px[1] as f32 + d).round().clamp(0.0, 255.0) as i32;
                let b = (px[2] as f32 + d).round().clamp(0.0, 255.0) as i32;
                let k = (((r >> 3) as usize) << 11) | (((g >> 2) as usize) << 5) | ((b >> 3) as usize);
                let mut entry = lut[k];
                if (entry >> 8) != lut_epoch {
                    let best_p = nearest_palette_idx_soa(r, g, b, padded_len, &pal_r, &pal_g, &pal_b);
                    entry = epoch_tag | (best_p as u32);
                    lut[k] = entry;
                }
                *dst_idx = (entry & 0xFF) as u8;
            }
        }
    } else {
        for y in 0..height {
            let row_start = ((top + y) * stride_px + left) * 4;
            let row_slice = &full_rgba[row_start..row_start + row_len_bytes];
            let out_row = &mut indices[y * width..(y + 1) * width];
            for (px, dst_idx) in row_slice.chunks_exact(4).zip(out_row.iter_mut()) {
                let r = px[0] as i32;
                let g = px[1] as i32;
                let b = px[2] as i32;
                let k = (((r >> 3) as usize) << 11) | (((g >> 2) as usize) << 5) | ((b >> 3) as usize);
                let mut entry = lut[k];
                if (entry >> 8) != lut_epoch {
                    let best_p = nearest_palette_idx_soa(r, g, b, padded_len, &pal_r, &pal_g, &pal_b);
                    entry = epoch_tag | (best_p as u32);
                    lut[k] = entry;
                }
                *dst_idx = (entry & 0xFF) as u8;
            }
        }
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
        if min_x > 0 {
            let left_bytes = min_x * 4;
            if c_row[..left_bytes] != p_row[..left_bytes] {
                for (x, (cp, pp)) in c_row[..left_bytes]
                    .chunks_exact(4)
                    .zip(p_row[..left_bytes].chunks_exact(4))
                    .enumerate()
                {
                    if cp != pp {
                        min_x = x;
                        break;
                    }
                }
            }
        }
        if max_x + 1 < w {
            let right_start = max_x * 4;
            if c_row[right_start..] != p_row[right_start..] {
                for (rev_i, (cp, pp)) in c_row[right_start..]
                    .chunks_exact(4)
                    .rev()
                    .zip(p_row[right_start..].chunks_exact(4).rev())
                    .enumerate()
                {
                    if cp != pp {
                        max_x = w - 1 - rev_i;
                        break;
                    }
                }
            }
        } else if max_x == 0 && min_x < w {
            max_x = min_x;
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
/// - Opaque deltas are cropped in-place via strided views, quantized, and LZW-compressed in parallel across CPU cores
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

    // Resize in parallel across worker threads when needed; borrow `sampled[i].rgba` directly when dimensions already match.
    let resized_storage: Option<Vec<Vec<u8>>> = if nw == w && nh == h {
        None
    } else {
        let clamped_side = max_side.clamp(120, 2048);
        let (_, _, v) = resize_anim_frames_batch(sampled, w, h, clamped_side, true)?;
        Some(v)
    };
    let frame_rgba = |idx: usize| -> &[u8] {
        match &resized_storage {
            Some(v) => v[idx].as_slice(),
            None => sampled[idx].rgba.as_slice(),
        }
    };

    struct QuantJob {
        frame_idx: usize,
        left: usize,
        top: usize,
        width: usize,
        height: usize,
        is_transparent: bool,
        delay_cs: u32,
    }

    let nw_usize = nw as usize;
    let nh_usize = nh as usize;
    let max_threads = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(4)
        .clamp(1, 8);

    // Step 1: Dirty-rect delta bounds + identical-frame centisecond delay merging (zero cropped buffer copies).
    // When `assume_opaque` is true (all MP4 video conversions), `dirty_rect_opaque(frame[i], frame[i-1])`
    // is mathematically invariant to identical-frame runs and runs in parallel across all cores.
    let mut jobs: Vec<QuantJob> = Vec::with_capacity(sampled.len());
    if assume_opaque && sampled.len() >= 2 {
        let n_diffs = sampled.len() - 1;
        let mut diffs: Vec<Option<(usize, usize, usize, usize)>> = vec![None; n_diffs];
        if max_threads > 1 && n_diffs >= 8 {
            let diff_workers = max_threads.min(n_diffs);
            let cursor = std::sync::atomic::AtomicUsize::new(0);
            let diffs_ptr_addr = diffs.as_mut_ptr() as usize;
            std::thread::scope(|s| {
                let cursor_ref = &cursor;
                let frame_rgba_ref = &frame_rgba;
                for _ in 0..diff_workers {
                    s.spawn(move || loop {
                        let d_idx = cursor_ref.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        if d_idx >= n_diffs {
                            break;
                        }
                        let rect = dirty_rect_opaque(
                            frame_rgba_ref(d_idx + 1),
                            frame_rgba_ref(d_idx),
                            nw_usize,
                            nh_usize,
                        );
                        // SAFETY: each `d_idx < n_diffs` is claimed uniquely via `fetch_add(1)`.
                        unsafe {
                            let slot = &mut *(diffs_ptr_addr as *mut Option<(usize, usize, usize, usize)>).add(d_idx);
                            *slot = rect;
                        }
                    });
                }
            });
        } else {
            for (d_idx, slot) in diffs.iter_mut().enumerate() {
                *slot = dirty_rect_opaque(frame_rgba(d_idx + 1), frame_rgba(d_idx), nw_usize, nh_usize);
            }
        }

        jobs.push(QuantJob {
            frame_idx: 0,
            left: 0,
            top: 0,
            width: nw_usize,
            height: nh_usize,
            is_transparent: false,
            delay_cs: ((sampled[0].duration_ms + 5) / 10).clamp(2, 500),
        });
        for (d_idx, rect) in diffs.into_iter().enumerate() {
            let idx = d_idx + 1;
            let delay_cs = ((sampled[idx].duration_ms + 5) / 10).clamp(2, 500);
            match rect {
                None => {
                    if let Some(last) = jobs.last_mut() {
                        last.delay_cs = last.delay_cs.saturating_add(delay_cs);
                    }
                }
                Some((cx, cy, cw, ch)) => {
                    jobs.push(QuantJob {
                        frame_idx: idx,
                        left: cx,
                        top: cy,
                        width: cw,
                        height: ch,
                        is_transparent: false,
                        delay_cs,
                    });
                }
            }
        }
    } else {
        let mut prev_opaque: Option<usize> = None;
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
                            prev_opaque = Some(idx);
                            jobs.push(QuantJob {
                                frame_idx: idx,
                                left: cx,
                                top: cy,
                                width: cw,
                                height: ch,
                                is_transparent: false,
                                delay_cs,
                            });
                        }
                    }
                } else {
                    prev_opaque = Some(idx);
                    jobs.push(QuantJob {
                        frame_idx: idx,
                        left: 0,
                        top: 0,
                        width: nw_usize,
                        height: nh_usize,
                        is_transparent: false,
                        delay_cs,
                    });
                }
            } else {
                prev_opaque = None;
                jobs.push(QuantJob {
                    frame_idx: idx,
                    left: 0,
                    top: 0,
                    width: nw_usize,
                    height: nh_usize,
                    is_transparent: true,
                    delay_cs,
                });
            }
        }
    }

    if jobs.is_empty() {
        return Err("GIF 转换失败：无有效输出帧".into());
    }

    // Step 2: Dynamic work-stealing parallel quantization + parallel LZW pre-encoding (`Frame::make_lzw_pre_encoded`).
    let palette_limit = max_colors.clamp(16, 256);
    let num_jobs = jobs.len();
    let workers = max_threads.min(num_jobs);

    let quantize_and_lzw_job = |job: &QuantJob, scratch: &mut QuantScratch| -> (gif::Frame<'static>, u32) {
        let full_rgba = frame_rgba(job.frame_idx);
        let pixel_total = job.width * job.height;

        // GifNom dark-scene Bayer ordered dithering heuristic (exact step-by-97 order across sub-rect).
        let mut dither_strength = 0.0f32;
        if palette_limit >= 256 && !job.is_transparent && pixel_total > 0 {
            let mut luma: u64 = 0;
            let mut sample_n: u64 = 0;
            let mut p_idx = 0usize;
            while p_idx < pixel_total {
                let ry = job.top + (p_idx / job.width);
                let rx = job.left + (p_idx % job.width);
                let off = (ry * nw_usize + rx) * 4;
                let px = &full_rgba[off..off + 4];
                luma += px[0] as u64 + 2 * (px[1] as u64) + px[2] as u64;
                sample_n += 1;
                p_idx += 97;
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
        let (mut indexed, mut palette) = quantize_adaptive_gifnom_strided(
            full_rgba,
            nw_usize,
            job.left,
            job.top,
            job.width,
            job.height,
            color_cap,
            dither_strength,
            scratch,
        );

        let transparent_idx = if job.is_transparent {
            let mut shifted_pal = Vec::with_capacity(palette.len() + 3);
            shifted_pal.extend_from_slice(&[0, 0, 0]);
            shifted_pal.extend_from_slice(&palette);
            palette = shifted_pal;
            for y in 0..job.height {
                let row_start = ((job.top + y) * nw_usize + job.left) * 4;
                let row_slice = &full_rgba[row_start..row_start + job.width * 4];
                let idx_row = &mut indexed[y * job.width..(y + 1) * job.width];
                for (px, dst_i) in row_slice.chunks_exact(4).zip(idx_row.iter_mut()) {
                    if px[3] < 128 {
                        *dst_i = 0;
                    } else {
                        *dst_i = dst_i.saturating_add(1);
                    }
                }
            }
            Some(0u8)
        } else {
            None
        };

        let mut gif_frame = gif::Frame::from_indexed_pixels(
            job.width as u16,
            job.height as u16,
            indexed,
            transparent_idx,
        );
        gif_frame.left = job.left as u16;
        gif_frame.top = job.top as u16;
        gif_frame.palette = Some(palette);
        gif_frame.delay = job.delay_cs.clamp(2, u16::MAX as u32) as u16;
        gif_frame.dispose = if job.is_transparent {
            gif::DisposalMethod::Background
        } else {
            gif::DisposalMethod::Keep
        };
        // Pre-compress LZW sub-blocks inside the parallel worker thread!
        gif_frame.make_lzw_pre_encoded();

        (gif_frame, job.delay_cs)
    };

    let encoded_frames: Vec<(gif::Frame<'static>, u32)> = if workers <= 1 {
        let mut scratch = QuantScratch::new();
        jobs.iter()
            .map(|j| quantize_and_lzw_job(j, &mut scratch))
            .collect()
    } else {
        let mut slots: Vec<Option<(gif::Frame<'static>, u32)>> =
            (0..num_jobs).map(|_| None).collect();
        let cursor = std::sync::atomic::AtomicUsize::new(0);
        let slots_ptr_addr = slots.as_mut_ptr() as usize;

        std::thread::scope(|s| {
            let jobs_ref = &jobs;
            let cursor_ref = &cursor;
            let quantize_ref = &quantize_and_lzw_job;
            for _ in 0..workers {
                s.spawn(move || {
                    let mut scratch = QuantScratch::new();
                    loop {
                        let j_idx = cursor_ref.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                        if j_idx >= num_jobs {
                            break;
                        }
                        let res = quantize_ref(&jobs_ref[j_idx], &mut scratch);
                        // SAFETY: each `j_idx < num_jobs` is claimed uniquely via `fetch_add(1)`.
                        unsafe {
                            let slot = &mut *(slots_ptr_addr as *mut Option<(gif::Frame<'static>, u32)>).add(j_idx);
                            *slot = Some(res);
                        }
                    }
                });
            }
        });

        slots.into_iter().flatten().collect()
    };

    // Step 3: Fast linear mux of pre-compressed LZW blocks (< 1 ms, zero single-thread LZW bottleneck).
    let frame_count = encoded_frames.len();
    let mut total_out_ms: u32 = 0;
    let mut approx_bytes: usize = 64;
    for (gf, delay_cs) in &encoded_frames {
        total_out_ms = total_out_ms.saturating_add(delay_cs.saturating_mul(10));
        approx_bytes += gf.buffer.len() + gf.palette.as_ref().map_or(0, Vec::len) + 48;
    }
    total_out_ms = total_out_ms.max(100);

    let mut out = Vec::with_capacity(approx_bytes);
    {
        let mut encoder = gif::Encoder::new(&mut out, nw as u16, nh as u16, &[])
            .map_err(|e| format!("GIF 编码器初始化失败: {e}"))?;
        encoder
            .set_repeat(gif::Repeat::Infinite)
            .map_err(|e| format!("GIF 循环属性写入失败: {e}"))?;

        for (gif_frame, _) in &encoded_frames {
            encoder
                .write_lzw_pre_encoded_frame(gif_frame)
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

/// Reads an uncompressed `ffmpeg -f image2pipe -c:v pam -pix_fmt rgba pipe:1` stream
/// directly from memory/pipe into `AnimFrame`s (zero temporary disk files, zero PNG zlib overhead).
pub fn decode_pam_rgba_stream<R: std::io::BufRead>(
    mut reader: R,
    frame_delay_ms: u32,
) -> Result<(u32, u32, Vec<AnimFrame>), String> {
    let delay = frame_delay_ms.clamp(20, 1000);
    let mut frames: Vec<AnimFrame> = Vec::new();
    let mut base_w: u32 = 0;
    let mut base_h: u32 = 0;
    let mut line = String::with_capacity(64);

    loop {
        line.clear();
        let n = reader
            .read_line(&mut line)
            .map_err(|e| format!("读取视频帧流失败: {e}"))?;
        if n == 0 {
            break;
        }
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed != "P7" {
            return Err(format!("无效的 PAM 帧头: {trimmed}"));
        }

        let mut w: u32 = 0;
        let mut h: u32 = 0;
        let mut depth: u32 = 0;
        let mut saw_endhdr = false;
        while !saw_endhdr {
            line.clear();
            let hn = reader
                .read_line(&mut line)
                .map_err(|e| format!("读取 PAM 元数据失败: {e}"))?;
            if hn == 0 {
                return Err("PAM 帧头意外截断".into());
            }
            let htrim = line.trim();
            if htrim.is_empty() || htrim.starts_with('#') {
                continue;
            }
            if htrim == "ENDHDR" {
                saw_endhdr = true;
            } else if let Some(rest) = htrim.strip_prefix("WIDTH ") {
                w = rest.trim().parse::<u32>().unwrap_or(0);
            } else if let Some(rest) = htrim.strip_prefix("HEIGHT ") {
                h = rest.trim().parse::<u32>().unwrap_or(0);
            } else if let Some(rest) = htrim.strip_prefix("DEPTH ") {
                depth = rest.trim().parse::<u32>().unwrap_or(0);
            }
        }

        if w == 0 || h == 0 || depth != 4 {
            return Err(format!("PAM 帧格式不支持 ({w}x{h}, depth={depth})"));
        }
        let byte_len = (w as usize)
            .checked_mul(h as usize)
            .and_then(|px| px.checked_mul(4))
            .ok_or_else(|| "PAM 帧尺寸溢出".to_owned())?;
        let mut buf = vec![0u8; byte_len];
        reader
            .read_exact(&mut buf)
            .map_err(|e| format!("读取 PAM 像素数据失败: {e}"))?;

        if base_w == 0 || base_h == 0 {
            base_w = w;
            base_h = h;
        }
        let rgba = if w == base_w && h == base_h {
            buf
        } else {
            let img = RgbaImage::from_raw(w, h, buf)
                .ok_or_else(|| "PAM 像素缓冲区尺寸不匹配".to_owned())?;
            resize_image(&img, base_w.max(base_h)).into_raw()
        };
        frames.push(AnimFrame {
            rgba,
            duration_ms: delay,
        });
    }

    if frames.is_empty() || base_w == 0 || base_h == 0 {
        return Err("未能从视频流中提取到有效帧".into());
    }
    Ok((base_w, base_h, frames))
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
    parallel_inner: bool,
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
                let (wm, ws, wxs) = encode_thumb_pyramid(&img_l)?;
                write_media_atomic(store, &webp_m_rel, &wm)?;
                write_media_atomic(store, &webp_s_rel, &ws)?;
                write_media_atomic(store, &webp_xs_rel, &wxs)?;
            } else if parallel_inner {
                let mut res_wl: Result<(), String> = Ok(());
                let mut res_thumbs: Result<(), String> = Ok(());
                std::thread::scope(|s| {
                    let img_l_ref = &img_l;
                    let wl_rel_ref = &webp_l_rel;
                    let wm_rel_ref = &webp_m_rel;
                    let ws_rel_ref = &webp_s_rel;
                    let wxs_rel_ref = &webp_xs_rel;
                    let out_wl = &mut res_wl;
                    let out_thumbs = &mut res_thumbs;
                    s.spawn(move || {
                        *out_wl = encode_webp_raw(
                            img_l_ref.as_raw(),
                            img_l_ref.width(),
                            img_l_ref.height(),
                            84.0,
                            1,
                        )
                        .and_then(|wl| write_media_atomic(store, wl_rel_ref, &wl));
                    });
                    s.spawn(move || {
                        *out_thumbs = encode_thumb_pyramid(img_l_ref).and_then(|(wm, ws, wxs)| {
                            write_media_atomic(store, wm_rel_ref, &wm)?;
                            write_media_atomic(store, ws_rel_ref, &ws)?;
                            write_media_atomic(store, wxs_rel_ref, &wxs)
                        });
                    });
                });
                res_wl?;
                res_thumbs?;
            } else {
                let wl = encode_webp_raw(img_l.as_raw(), img_l.width(), img_l.height(), 84.0, 1)?;
                write_media_atomic(store, &webp_l_rel, &wl)?;
                let (wm, ws, wxs) = encode_thumb_pyramid(&img_l)?;
                write_media_atomic(store, &webp_m_rel, &wm)?;
                write_media_atomic(store, &webp_s_rel, &ws)?;
                write_media_atomic(store, &webp_xs_rel, &wxs)?;
            }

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
            let am_rel = content_rel_path("anim_m", &sha, "webp");
            let axs_rel = content_rel_path("anim_xs", &sha, "webp");

            if parallel_inner {
                let mut res_wl: Result<(), String> = Ok(());
                let mut res_am: Result<(), String> = Ok(());
                let mut res_axs: Result<(), String> = Ok(());
                let mut res_misc: Result<Option<String>, String> = Ok(None);

                std::thread::scope(|s| {
                    let frames_ref = &frames;
                    let wl_rel_ref = &webp_l_rel;
                    let am_rel_ref = &am_rel;
                    let axs_rel_ref = &axs_rel;
                    let wm_rel_ref = &webp_m_rel;
                    let ws_rel_ref = &webp_s_rel;
                    let wxs_rel_ref = &webp_xs_rel;
                    let orig_rel_ref = &original_rel;
                    let sha_ref = &sha;

                    let out_wl = &mut res_wl;
                    let out_am = &mut res_am;
                    let out_axs = &mut res_axs;
                    let out_misc = &mut res_misc;

                    s.spawn(move || {
                        *out_wl = (|| {
                            if format == MediaFormat::Webp
                                && let Some(maybe_patched) = ensure_webp_infinite_loop(bytes)
                            {
                                match maybe_patched {
                                    Some(patched) => write_media_atomic(store, wl_rel_ref, &patched),
                                    None => write_media_atomic(store, wl_rel_ref, bytes),
                                }
                            } else {
                                let wl = encode_animated_webp_internal(
                                    frames_ref,
                                    width,
                                    height,
                                    ANIM_L_MAX_SIDE,
                                    ANIM_WEBP_MAX_FRAMES,
                                    80.0,
                                    true,
                                )?;
                                write_media_atomic(store, wl_rel_ref, &wl)
                            }
                        })();
                    });

                    s.spawn(move || {
                        *out_am = encode_animated_webp_internal(
                            frames_ref,
                            width,
                            height,
                            ANIM_M_MAX_SIDE,
                            ANIM_M_MAX_FRAMES,
                            74.0,
                            true,
                        )
                        .and_then(|am| write_media_atomic(store, am_rel_ref, &am));
                    });

                    s.spawn(move || {
                        *out_axs = encode_animated_webp_internal(
                            frames_ref,
                            width,
                            height,
                            ANIM_XS_MAX_SIDE,
                            ANIM_XS_MAX_FRAMES,
                            62.0,
                            false,
                        )
                        .and_then(|axs| write_media_atomic(store, axs_rel_ref, &axs));
                    });

                    s.spawn(move || {
                        *out_misc = (|| {
                            let first_img = RgbaImage::from_raw(width, height, frames_ref[0].rgba.clone())
                                .ok_or_else(|| "动图首帧缓冲区尺寸不匹配".to_owned())?;
                            let (wm, ws, wxs) = encode_thumb_pyramid(&first_img)?;
                            write_media_atomic(store, wm_rel_ref, &wm)?;
                            write_media_atomic(store, ws_rel_ref, &ws)?;
                            write_media_atomic(store, wxs_rel_ref, &wxs)?;

                            if matches!(
                                format,
                                MediaFormat::Webm | MediaFormat::Webp | MediaFormat::Avif
                            ) {
                                let gif_bytes = encode_animated_gif(frames_ref, width, height)?;
                                let g_rel = content_rel_path("gifs", sha_ref, "gif");
                                write_media_atomic(store, &g_rel, &gif_bytes)?;
                                Ok(Some(g_rel))
                            } else if format == MediaFormat::Gif {
                                Ok(Some(orig_rel_ref.clone()))
                            } else {
                                Ok(None)
                            }
                        })();
                    });
                });

                res_wl?;
                res_am?;
                res_axs?;
                let gif_opt = res_misc?;
                (width, height, true, fcount, total_dur, gif_opt, Some(am_rel), Some(axs_rel))
            } else {
                if format == MediaFormat::Webp
                    && let Some(maybe_patched) = ensure_webp_infinite_loop(bytes)
                {
                    match maybe_patched {
                        Some(patched) => write_media_atomic(store, &webp_l_rel, &patched)?,
                        None => write_media_atomic(store, &webp_l_rel, bytes)?,
                    }
                } else {
                    let wl = encode_animated_webp_internal(
                        &frames,
                        width,
                        height,
                        ANIM_L_MAX_SIDE,
                        ANIM_WEBP_MAX_FRAMES,
                        80.0,
                        false,
                    )?;
                    write_media_atomic(store, &webp_l_rel, &wl)?;
                }

                let am = encode_animated_webp_internal(
                    &frames,
                    width,
                    height,
                    ANIM_M_MAX_SIDE,
                    ANIM_M_MAX_FRAMES,
                    74.0,
                    false,
                )?;
                write_media_atomic(store, &am_rel, &am)?;
                let axs = encode_animated_webp_internal(
                    &frames,
                    width,
                    height,
                    ANIM_XS_MAX_SIDE,
                    ANIM_XS_MAX_FRAMES,
                    62.0,
                    false,
                )?;
                write_media_atomic(store, &axs_rel, &axs)?;

                let first_img = RgbaImage::from_raw(width, height, frames[0].rgba.clone())
                    .ok_or_else(|| "动图首帧缓冲区尺寸不匹配".to_owned())?;
                let (wm, ws, wxs) = encode_thumb_pyramid(&first_img)?;
                write_media_atomic(store, &webp_m_rel, &wm)?;
                write_media_atomic(store, &webp_s_rel, &ws)?;
                write_media_atomic(store, &webp_xs_rel, &wxs)?;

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
                true,
            ) {
                Ok(p) => prepared.push(p),
                Err(e) => outcome.errors.push(format!("{}: {e}", w.filename)),
            }
        }
    } else {
        let parallel_inner = work.len() <= 2;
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
                        parallel_inner,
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

    let p = convert_and_write_media(store, bytes, filename, format, sha, created_at, true)?;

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

    #[test]
    fn fast_separable_triangle_resizer_matches_image_crate_within_one_lsb() {
        let (w, h) = (317u32, 211u32);
        let mut src = RgbaImage::new(w, h);
        for y in 0..h {
            for x in 0..w {
                let r = ((x * 251 + y * 13) % 256) as u8;
                let g = ((y * 197 + x * 29) % 256) as u8;
                let b = (((x ^ y) * 73) % 256) as u8;
                src.put_pixel(x, y, image::Rgba([r, g, b, 255]));
            }
        }
        let (nw, nh) = scaled_dims(w, h, 128);
        let expected = image::imageops::resize(&src, nw, nh, FilterType::Triangle);
        let actual = resize_image(&src, 128);
        assert_eq!(actual.dimensions(), expected.dimensions());

        let mut max_diff = 0u8;
        for (&a, &e) in actual.as_raw().iter().zip(expected.as_raw().iter()) {
            max_diff = max_diff.max(a.abs_diff(e));
        }
        assert!(
            max_diff <= 1,
            "separable Q14 Triangle resizer drifted by {max_diff} LSB (expected <= 1)"
        );
    }

    #[test]
    fn strided_parallel_lzw_gif_encoder_preserves_dirty_rect_merge_and_colors() {
        let (w, h) = (96u32, 64u32);
        let mut base = vec![0u8; (w * h * 4) as usize];
        for i in 0..(w * h) as usize {
            base[i * 4] = ((i * 17) % 256) as u8;
            base[i * 4 + 1] = ((i * 31) % 256) as u8;
            base[i * 4 + 2] = ((i * 47) % 256) as u8;
            base[i * 4 + 3] = 255;
        }
        // Frame 1: identical to frame 0 (must merge delays!)
        let f0 = AnimFrame { rgba: base.clone(), duration_ms: 80 };
        let f1 = AnimFrame { rgba: base.clone(), duration_ms: 80 };
        // Frame 2: small dirty rect in center (10x10)
        let mut delta = base.clone();
        for y in 20..30usize {
            for x in 30..40usize {
                let off = (y * (w as usize) + x) * 4;
                delta[off] = 250;
                delta[off + 1] = 40;
                delta[off + 2] = 120;
            }
        }
        let f2 = AnimFrame { rgba: delta, duration_ms: 80 };

        let detail = encode_animated_gif_with_options(
            &[f0, f1, f2],
            w,
            h,
            0,
            300,
            0,
            256,
            true,
        )
        .unwrap();
        assert_eq!(detail.width, w);
        assert_eq!(detail.height, h);
        // f0 + f1 merged into 1 frame (160ms), plus f2 (80ms) => 2 output frames!
        assert_eq!(detail.frame_count, 2);

        let decoded = decode_media(&detail.bytes, MediaFormat::Gif).unwrap();
        match decoded {
            DecodedMedia::Animated { width, height, frames } => {
                assert_eq!((width, height), (w, h));
                assert_eq!(frames.len(), 2);
                assert_eq!(frames[0].duration_ms, 160);
                assert_eq!(frames[1].duration_ms, 80);
            }
            DecodedMedia::Static { .. } => panic!("expected animated GIF"),
        }
    }

    #[test]
    fn pam_rgba_stream_decodes_multi_frame_sequence() {
        let mut stream = Vec::new();
        for val in [64u8, 192u8] {
            stream.extend_from_slice(
                b"P7\nWIDTH 4\nHEIGHT 3\nDEPTH 4\nMAXVAL 255\nTUPLTYPE RGB_ALPHA\nENDHDR\n",
            );
            stream.extend_from_slice(&[val, 10, 20, 255].repeat(4 * 3));
        }
        let (w, h, frames) =
            decode_pam_rgba_stream(std::io::BufReader::new(stream.as_slice()), 100).unwrap();
        assert_eq!((w, h), (4, 3));
        assert_eq!(frames.len(), 2);
        assert_eq!(frames[0].rgba[0], 64);
        assert_eq!(frames[1].rgba[0], 192);
        assert_eq!(frames[0].duration_ms, 100);
    }

    #[test]
    fn parallel_opaque_anmf_webp_decodes_cleanly_with_libwebp_demux() {
        let (w, h) = (64u32, 48u32);
        let f0 = AnimFrame {
            rgba: [40u8, 120, 220, 255].repeat((w * h) as usize),
            duration_ms: 90,
        };
        // Duplicate frame 1 merges duration into frame 0 (90 + 90 = 180 ms)
        let f1 = f0.clone();
        let mut f2_rgba = f0.rgba.clone();
        // Odd-offset dirty rect (13..29, 9..25) exercises even-coordinate snapping
        for y in 9..25usize {
            for x in 13..29usize {
                let off = (y * (w as usize) + x) * 4;
                f2_rgba[off..off + 4].copy_from_slice(&[240, 80, 40, 255]);
            }
        }
        let f2 = AnimFrame {
            rgba: f2_rgba,
            duration_ms: 70,
        };

        let webp_bytes =
            encode_animated_webp_with_limits(&[f0, f1, f2], w, h, 128, 48, 80.0).unwrap();
        assert_eq!(ensure_webp_infinite_loop(&webp_bytes), Some(None));

        let decoded = decode_media(&webp_bytes, MediaFormat::Webp).unwrap();
        match decoded {
            DecodedMedia::Animated {
                width,
                height,
                frames,
            } => {
                assert_eq!((width, height), (w, h));
                assert_eq!(frames.len(), 2);
                assert_eq!(frames[0].duration_ms, 180);
                assert_eq!(frames[1].duration_ms, 70);
            }
            DecodedMedia::Static { .. } => panic!("expected animated WebP"),
        }
    }
}
