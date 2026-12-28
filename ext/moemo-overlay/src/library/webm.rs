//! WebM (VP9 + optional BlockAdditions alpha mask) frame decoder.

use ebml_webm::vint;
use sk_vpx_sys::{Decoder, Format};

use super::convert::AnimFrame;

const ID_SEGMENT: u32 = 0x1853_8067;
const ID_INFO: u32 = 0x1549_A966;
const ID_TIMECODE_SCALE: u32 = 0x2A_D7B1;
const ID_TRACKS: u32 = 0x1654_AE6B;
const ID_TRACK_ENTRY: u32 = 0xAE;
const ID_TRACK_NUMBER: u32 = 0xD7;
const ID_TRACK_TYPE: u32 = 0x83;
const ID_CODEC_ID: u32 = 0x86;
const ID_CLUSTER: u32 = 0x1F43_B675;
const ID_TIMECODE: u32 = 0xE7;
const ID_SIMPLE_BLOCK: u32 = 0xA3;
const ID_BLOCK_GROUP: u32 = 0xA0;
const ID_BLOCK: u32 = 0xA1;
const ID_BLOCK_ADDITIONS: u32 = 0x75A1;
const ID_BLOCK_MORE: u32 = 0xA6;
const ID_BLOCK_ADD_ID: u32 = 0xEE;
const ID_BLOCK_ADDITIONAL: u32 = 0xA5;
const ALPHA_ADD_ID: u64 = 1;
const DEFAULT_TIMECODE_SCALE_NS: u64 = 1_000_000;

struct RawPacket {
    ticks: i64,
    color: Vec<u8>,
    alpha: Option<Vec<u8>>,
}

struct TrackInfo {
    number: u64,
    codec: String,
}

fn children(bytes: &[u8], start: usize, end: usize) -> Vec<(u32, usize, usize)> {
    let mut out = Vec::new();
    let mut pos = start;
    while pos < end {
        let Ok((id, id_len)) = vint::decode_id(&bytes[pos..end]) else {
            break;
        };
        let Ok((size, size_len)) = vint::decode_size(&bytes[pos + id_len..end]) else {
            break;
        };
        let content = pos + id_len + size_len;
        let content_end = if size.unknown {
            end
        } else {
            (content + size.value as usize).min(end)
        };
        if content > end || content_end <= pos {
            break;
        }
        out.push((id, content, content_end));
        pos = content_end;
    }
    out
}

fn read_uint(bytes: &[u8], start: usize, end: usize) -> Option<u64> {
    if end <= start || end - start > 8 {
        return None;
    }
    let mut v = 0u64;
    for b in &bytes[start..end] {
        v = (v << 8) | u64::from(*b);
    }
    Some(v)
}

fn read_text(bytes: &[u8], start: usize, end: usize) -> Option<String> {
    let s = std::str::from_utf8(&bytes[start..end]).ok()?.trim_end_matches('\0');
    Some(s.to_owned())
}

fn find_video_track(bytes: &[u8]) -> Result<TrackInfo, String> {
    fn from_tracks(bytes: &[u8], start: usize, end: usize) -> Option<TrackInfo> {
        for (id, es, ee) in children(bytes, start, end) {
            if id != ID_TRACK_ENTRY {
                continue;
            }
            let mut number = 0u64;
            let mut track_type = 0u64;
            let mut codec = String::new();
            for (child, s, e) in children(bytes, es, ee) {
                match child {
                    ID_TRACK_NUMBER => number = read_uint(bytes, s, e).unwrap_or(0),
                    ID_TRACK_TYPE => track_type = read_uint(bytes, s, e).unwrap_or(0),
                    ID_CODEC_ID => codec = read_text(bytes, s, e).unwrap_or_default(),
                    _ => {}
                }
            }
            if track_type == 1 && number > 0 {
                return Some(TrackInfo { number, codec });
            }
        }
        None
    }

    fn walk(bytes: &[u8], start: usize, end: usize) -> Option<TrackInfo> {
        for (id, s, e) in children(bytes, start, end) {
            match id {
                ID_SEGMENT => {
                    if let Some(t) = walk(bytes, s, e) {
                        return Some(t);
                    }
                }
                ID_TRACKS => {
                    if let Some(t) = from_tracks(bytes, s, e) {
                        return Some(t);
                    }
                }
                _ => {}
            }
        }
        None
    }

    walk(bytes, 0, bytes.len()).ok_or_else(|| "WebM 文件中未找到视频轨道".into())
}

fn timecode_scale(bytes: &[u8]) -> u64 {
    fn walk(bytes: &[u8], start: usize, end: usize) -> Option<u64> {
        for (id, s, e) in children(bytes, start, end) {
            if id == ID_INFO {
                for (child, cs, ce) in children(bytes, s, e) {
                    if child == ID_TIMECODE_SCALE {
                        return read_uint(bytes, cs, ce);
                    }
                }
            } else if id == ID_SEGMENT
                && let Some(found) = walk(bytes, s, e)
            {
                return Some(found);
            }
        }
        None
    }
    walk(bytes, 0, bytes.len()).unwrap_or(DEFAULT_TIMECODE_SCALE_NS)
}

fn block_payload(bytes: &[u8], start: usize, end: usize) -> Result<(u64, i64, Vec<u8>), String> {
    let (track, len) = vint::decode_size(&bytes[start..end])
        .map_err(|e| format!("WebM 块解析失败: {e}"))?;
    if end < start + len + 3 {
        return Err("WebM 数据块不完整".into());
    }
    let rel = i16::from_be_bytes([bytes[start + len], bytes[start + len + 1]]);
    let flags = bytes[start + len + 2];
    if flags & 0x06 != 0 {
        return Err("WebM 不支持 laced 块封装".into());
    }
    Ok((track.value, i64::from(rel), bytes[start + len + 3..end].to_vec()))
}

fn parse_additions(bytes: &[u8], start: usize, end: usize) -> Option<Vec<u8>> {
    for (id, ms, me) in children(bytes, start, end) {
        if id != ID_BLOCK_MORE {
            continue;
        }
        let mut add_id = ALPHA_ADD_ID;
        let mut payload = None;
        for (child, s, e) in children(bytes, ms, me) {
            match child {
                ID_BLOCK_ADD_ID => add_id = read_uint(bytes, s, e).unwrap_or(ALPHA_ADD_ID),
                ID_BLOCK_ADDITIONAL => payload = Some(bytes[s..e].to_vec()),
                _ => {}
            }
        }
        if add_id == ALPHA_ADD_ID && payload.is_some() {
            return payload;
        }
    }
    None
}

fn read_packets(bytes: &[u8], track: u64) -> Result<Vec<RawPacket>, String> {
    fn walk(
        bytes: &[u8],
        start: usize,
        end: usize,
        cluster_tc: i64,
        track: u64,
        out: &mut Vec<RawPacket>,
    ) -> Result<(), String> {
        for (id, body, body_end) in children(bytes, start, end) {
            match id {
                ID_SEGMENT => walk(bytes, body, body_end, cluster_tc, track, out)?,
                ID_CLUSTER => {
                    let tc = children(bytes, body, body_end)
                        .iter()
                        .find(|(child, _, _)| *child == ID_TIMECODE)
                        .and_then(|(_, s, e)| read_uint(bytes, *s, *e))
                        .map_or(cluster_tc, |v| v as i64);
                    walk(bytes, body, body_end, tc, track, out)?;
                }
                ID_SIMPLE_BLOCK => {
                    let (num, rel, color) = block_payload(bytes, body, body_end)?;
                    if num == track {
                        out.push(RawPacket {
                            ticks: cluster_tc + rel,
                            color,
                            alpha: None,
                        });
                    }
                }
                ID_BLOCK_GROUP => {
                    let mut color = None;
                    let mut rel = 0i64;
                    let mut alpha = None;
                    for (child, s, e) in children(bytes, body, body_end) {
                        match child {
                            ID_BLOCK => {
                                let (num, r, payload) = block_payload(bytes, s, e)?;
                                if num == track {
                                    color = Some(payload);
                                    rel = r;
                                }
                            }
                            ID_BLOCK_ADDITIONS => alpha = parse_additions(bytes, s, e),
                            _ => {}
                        }
                    }
                    if let Some(payload) = color {
                        out.push(RawPacket {
                            ticks: cluster_tc + rel,
                            color: payload,
                            alpha,
                        });
                    }
                }
                _ => {}
            }
        }
        Ok(())
    }

    let mut out = Vec::new();
    walk(bytes, 0, bytes.len(), 0, track, &mut out)?;
    Ok(out)
}

#[inline]
fn plane_pixel(plane: &sk_vpx_sys::Plane<'_>, x: usize, y: usize) -> u8 {
    plane.data[y * plane.stride + x]
}

fn i420_to_rgba(frame: &sk_vpx_sys::Frame<'_>, alpha: Option<&sk_vpx_sys::Frame<'_>>) -> Vec<u8> {
    let width = frame.width as usize;
    let height = frame.height as usize;
    let mut out = vec![255u8; width * height * 4];
    let (y_plane, u_plane, v_plane) = (&frame.planes[0], &frame.planes[1], &frame.planes[2]);
    let full = frame.full_range;
    for y in 0..height {
        for x in 0..width {
            let luma = i32::from(plane_pixel(y_plane, x, y));
            let u = i32::from(plane_pixel(u_plane, x >> 1, y >> 1)) - 128;
            let v = i32::from(plane_pixel(v_plane, x >> 1, y >> 1)) - 128;
            let (r, g, b) = if full {
                (
                    luma + ((359 * v) >> 8),
                    luma - ((88 * u + 183 * v) >> 8),
                    luma + ((454 * u) >> 8),
                )
            } else {
                let l = 298 * (luma - 16);
                (
                    (l + 409 * v) >> 8,
                    (l - 100 * u - 208 * v) >> 8,
                    (l + 516 * u) >> 8,
                )
            };
            let at = (y * width + x) * 4;
            out[at] = r.clamp(0, 255) as u8;
            out[at + 1] = g.clamp(0, 255) as u8;
            out[at + 2] = b.clamp(0, 255) as u8;
            if let Some(mask) = alpha {
                out[at + 3] = plane_pixel(&mask.planes[0], x, y);
            }
        }
    }
    out
}

/// Decodes a VP9 WebM sticker into RGBA8 animation frames with millisecond durations.
pub fn decode_webm(bytes: &[u8]) -> Result<(u32, u32, Vec<AnimFrame>), String> {
    const MAX_WEBM_BYTES: usize = 24 * 1024 * 1024;
    if bytes.len() > MAX_WEBM_BYTES {
        return Err(format!(
            "WebM 文件过大（{:.1} MB，上限 24 MB）",
            bytes.len() as f64 / (1024.0 * 1024.0)
        ));
    }
    let track = find_video_track(bytes)?;
    if track.codec != "V_VP9" {
        return Err(format!("WebM 仅支持 VP9 视频编码（当前: {}）", track.codec));
    }
    let scale = timecode_scale(bytes);
    let packets = read_packets(bytes, track.number)?;
    if packets.is_empty() {
        return Err("WebM 中没有可解码的视频帧".into());
    }

    let mut color_dec = Decoder::new().map_err(|e| format!("VP9 解码器初始化失败: {e}"))?;
    let mut alpha_dec = Decoder::new().map_err(|e| format!("VP9 Alpha 解码器初始化失败: {e}"))?;
    let mut timed: Vec<(i64, Vec<u8>)> = Vec::with_capacity(packets.len());
    let mut width = 0u32;
    let mut height = 0u32;

    for pkt in &packets {
        color_dec
            .decode(&pkt.color)
            .map_err(|e| format!("WebM VP9 解码失败: {e}"))?;
        let Some(frame) = color_dec.frame() else {
            continue;
        };
        if frame.format != Format::I420 {
            return Err(format!("WebM 暂不支持像素格式 {:?}", frame.format));
        }
        let alpha_frame = if let Some(mask_bytes) = &pkt.alpha {
            alpha_dec
                .decode(mask_bytes)
                .map_err(|e| format!("WebM Alpha 解码失败: {e}"))?;
            alpha_dec.frame()
        } else {
            None
        };
        if timed.is_empty() {
            width = frame.width;
            height = frame.height;
        }
        let rgba = if frame.width == width && frame.height == height {
            i420_to_rgba(&frame, alpha_frame.as_ref())
        } else {
            let raw = i420_to_rgba(&frame, alpha_frame.as_ref());
            let img = image::RgbaImage::from_raw(frame.width, frame.height, raw)
                .ok_or_else(|| "WebM 帧尺寸异常".to_owned())?;
            image::imageops::resize(&img, width, height, image::imageops::FilterType::Triangle)
                .into_raw()
        };
        let t_ms = (pkt.ticks * scale as i64 / 1_000_000).max(0);
        timed.push((t_ms, rgba));
    }

    if timed.is_empty() || width == 0 || height == 0 {
        return Err("WebM 解码后无有效视频帧".into());
    }

    let mut frames = Vec::with_capacity(timed.len());
    for i in 0..timed.len() {
        let dur = if i + 1 < timed.len() {
            (timed[i + 1].0 - timed[i].0).clamp(16, 2_000) as u32
        } else if i > 0 {
            (timed[i].0 - timed[i - 1].0).clamp(16, 2_000) as u32
        } else {
            40
        };
        frames.push(AnimFrame {
            rgba: std::mem::take(&mut timed[i].1),
            duration_ms: dur,
        });
    }
    Ok((width, height, frames))
}
