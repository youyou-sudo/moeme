//! Pure-Rust safe AVIF (still & animated `avis`) decoder powered by `zenavif`.

use rgb::{Gray, Rgb, Rgba};
use zenpixels::{PixelBuf, SampleLayout};

use super::convert::{AnimFrame, DecodedMedia};

#[inline]
fn u16_to_u8(v: u16) -> u8 {
    ((u32::from(v) + 128) / 257) as u8
}

fn pixel_buf_to_rgba8(buf: &PixelBuf) -> Result<(u32, u32, Vec<u8>), String> {
    let w = buf.width();
    let h = buf.height();
    if w == 0 || h == 0 {
        return Err("AVIF 图像尺寸为空".into());
    }
    let view = buf.as_view();
    let layout = buf.format().layout();
    let mut out = Vec::with_capacity((w as usize) * (h as usize) * 4);

    if layout == SampleLayout::RGBA8 {
        let img = view
            .as_imgref::<Rgba<u8>>()
            .map_err(|e| format!("AVIF RGBA8 读取失败: {e}"))?;
        for px in img.pixels() {
            out.extend_from_slice(&[px.r, px.g, px.b, px.a]);
        }
    } else if layout == SampleLayout::RGB8 {
        let img = view
            .as_imgref::<Rgb<u8>>()
            .map_err(|e| format!("AVIF RGB8 读取失败: {e}"))?;
        for px in img.pixels() {
            out.extend_from_slice(&[px.r, px.g, px.b, 255]);
        }
    } else if layout == SampleLayout::RGBA16 {
        let img = view
            .as_imgref::<Rgba<u16>>()
            .map_err(|e| format!("AVIF RGBA16 读取失败: {e}"))?;
        for px in img.pixels() {
            out.extend_from_slice(&[
                u16_to_u8(px.r),
                u16_to_u8(px.g),
                u16_to_u8(px.b),
                u16_to_u8(px.a),
            ]);
        }
    } else if layout == SampleLayout::RGB16 {
        let img = view
            .as_imgref::<Rgb<u16>>()
            .map_err(|e| format!("AVIF RGB16 读取失败: {e}"))?;
        for px in img.pixels() {
            out.extend_from_slice(&[u16_to_u8(px.r), u16_to_u8(px.g), u16_to_u8(px.b), 255]);
        }
    } else if layout == SampleLayout::GRAY8 {
        let img = view
            .as_imgref::<Gray<u8>>()
            .map_err(|e| format!("AVIF GRAY8 读取失败: {e}"))?;
        for px in img.pixels() {
            let g = px.value();
            out.extend_from_slice(&[g, g, g, 255]);
        }
    } else if layout == SampleLayout::GRAY16 {
        let img = view
            .as_imgref::<Gray<u16>>()
            .map_err(|e| format!("AVIF GRAY16 读取失败: {e}"))?;
        for px in img.pixels() {
            let g = u16_to_u8(px.value());
            out.extend_from_slice(&[g, g, g, 255]);
        }
    } else {
        return Err(format!("不支持的 AVIF 像素布局: {layout:?}"));
    }

    Ok((w, h, out))
}

/// Decodes an AVIF buffer as animated (`avis`) when multi-frame, or static AVIF otherwise.
pub fn decode_avif(bytes: &[u8]) -> Result<DecodedMedia, String> {
    let cfg = zenavif::DecoderConfig::new().threads(2);
    if let Ok(anim) = zenavif::decode_animation_with(bytes, &cfg, &zenavif::Unstoppable)
        && !anim.frames.is_empty()
    {
        if anim.frames.len() == 1 {
            let (w, h, rgba) = pixel_buf_to_rgba8(&anim.frames[0].pixels)?;
            return Ok(DecodedMedia::Static {
                width: w,
                height: h,
                rgba,
            });
        }
        let mut width = 0u32;
        let mut height = 0u32;
        let mut frames = Vec::with_capacity(anim.frames.len());
        for (idx, f) in anim.frames.iter().enumerate() {
            let (fw, fh, raw) = pixel_buf_to_rgba8(&f.pixels)?;
            if idx == 0 {
                width = fw;
                height = fh;
            }
            let rgba = if fw == width && fh == height {
                raw
            } else {
                let img = image::RgbaImage::from_raw(fw, fh, raw)
                    .ok_or_else(|| "AVIF 帧尺寸异常".to_owned())?;
                image::imageops::resize(&img, width, height, image::imageops::FilterType::Triangle)
                    .into_raw()
            };
            let dur = f.duration_ms.clamp(16, 5_000);
            frames.push(AnimFrame {
                rgba,
                duration_ms: dur,
            });
        }
        return Ok(DecodedMedia::Animated {
            width,
            height,
            frames,
        });
    }

    let still = zenavif::decode_with(bytes, &cfg, &zenavif::Unstoppable)
        .map_err(|e| format!("AVIF 解码失败: {e}"))?;
    let (width, height, rgba) = pixel_buf_to_rgba8(&still)?;
    Ok(DecodedMedia::Static {
        width,
        height,
        rgba,
    })
}
