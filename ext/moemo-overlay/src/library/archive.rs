//! Archive extraction (`.zip`, `.7z`, `.rar`) with encrypted-archive detection and password decryption.
//!
//! UnRAR license notice (required by `unrar-rs`):
//! UnRAR source code may be used in any software to handle RAR archives without limitations
//! free of charge, but cannot be used to develop RAR (WinRAR) compatible archiver and to
//! re-create RAR compression algorithm, which is proprietary. Distribution of modified UnRAR
//! source code in separate form or as a part of other software is permitted, provided that
//! full text of this paragraph, starting from "UnRAR source code" words, is included in
//! license, or in documentation if license is not available, and in source code comments of
//! resulting package.

use std::{
    fs::File,
    io::Read,
    path::Path,
};

use sevenz_rust2::{ArchiveReader as SevenZReader, Error as SevenZError, Password as SevenZPassword};
use unrar_rs::{RarArchive, RarError};
use zip::{ZipArchive, result::ZipError};

use super::convert::has_supported_media_extension;

/// Maximum uncompressed size of a single image extracted from an archive (64 MiB).
const MAX_ENTRY_BYTES: u64 = 64 * 1024 * 1024;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ArchiveFormat {
    Zip,
    SevenZ,
    Rar,
}

pub struct ExtractedMedia {
    pub name: String,
    pub bytes: Vec<u8>,
}

pub enum ArchiveOutcome {
    PasswordRequired,
    WrongPassword,
    Extracted {
        files: Vec<ExtractedMedia>,
        warnings: Vec<String>,
    },
    Error(String),
}

pub fn detect_archive_format(path: &Path) -> Option<ArchiveFormat> {
    if let Ok(mut f) = File::open(path) {
        let mut magic = [0u8; 8];
        if let Ok(n) = f.read(&mut magic) {
            if n >= 4 && (&magic[..4] == b"PK\x03\x04" || &magic[..4] == b"PK\x05\x06") {
                return Some(ArchiveFormat::Zip);
            }
            if n >= 6 && &magic[..6] == b"7z\xBC\xAF\x27\x1C" {
                return Some(ArchiveFormat::SevenZ);
            }
            if n >= 7 && &magic[..7] == b"Rar!\x1A\x07\x00" {
                return Some(ArchiveFormat::Rar);
            }
            if n >= 8 && &magic[..8] == b"Rar!\x1A\x07\x01\x00" {
                return Some(ArchiveFormat::Rar);
            }
        }
    }
    let ext = path.extension()?.to_string_lossy().to_ascii_lowercase();
    match ext.as_str() {
        "zip" => Some(ArchiveFormat::Zip),
        "7z" => Some(ArchiveFormat::SevenZ),
        "rar" => Some(ArchiveFormat::Rar),
        _ => None,
    }
}

/// Derives the category name from an archive path (`stickers.7z` -> `stickers`).
pub fn archive_category_name(path: &Path) -> String {
    let raw = path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "压缩包".into());
    let lower = raw.to_ascii_lowercase();
    for suffix in [".zip", ".7z", ".rar"] {
        if lower.ends_with(suffix) && raw.len() > suffix.len() {
            let stem = raw[..raw.len() - suffix.len()].trim();
            if !stem.is_empty() {
                return stem.to_owned();
            }
        }
    }
    let stem = path
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or(raw);
    let trimmed = stem.trim();
    if trimmed.is_empty() {
        "压缩包".into()
    } else {
        trimmed.to_owned()
    }
}

fn should_extract_entry(entry_name: &str) -> bool {
    let normalized = entry_name.replace('\\', "/");
    if normalized.ends_with('/')
        || normalized.starts_with("__MACOSX/")
        || normalized.contains("/__MACOSX/")
    {
        return false;
    }
    has_supported_media_extension(&normalized)
}

fn read_bounded(reader: &mut dyn Read, max_bytes: u64) -> std::io::Result<Vec<u8>> {
    let mut buf = Vec::new();
    let mut limited = reader.take(max_bytes + 1);
    limited.read_to_end(&mut buf)?;
    if (buf.len() as u64) > max_bytes {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            "解压单文件超出 64 MB 限制",
        ));
    }
    Ok(buf)
}

fn extract_zip(path: &Path, password: Option<&str>) -> ArchiveOutcome {
    let file = match File::open(path) {
        Ok(f) => f,
        Err(e) => return ArchiveOutcome::Error(format!("无法读取 ZIP 文件: {e}")),
    };
    let mut archive = match ZipArchive::new(file) {
        Ok(a) => a,
        Err(e) => return ArchiveOutcome::Error(format!("无效的 ZIP 压缩包: {e}")),
    };

    let mut files = Vec::new();
    let mut warnings = Vec::new();

    // First pass when password is None: detect if any media entry (or archive entry) is encrypted.
    if password.is_none() {
        for idx in 0..archive.len() {
            match archive.by_index(idx) {
                Ok(entry) => {
                    if entry.encrypted() {
                        return ArchiveOutcome::PasswordRequired;
                    }
                }
                Err(ZipError::UnsupportedArchive(msg))
                    if msg == ZipError::PASSWORD_REQUIRED
                        || msg.to_ascii_lowercase().contains("password") =>
                {
                    return ArchiveOutcome::PasswordRequired;
                }
                Err(ZipError::InvalidPassword) => return ArchiveOutcome::PasswordRequired,
                Err(_) => {}
            }
        }
    }

    for idx in 0..archive.len() {
        let entry_res = match password {
            Some(pw) => archive.by_index_decrypt(idx, pw.as_bytes()),
            None => archive.by_index(idx),
        };
        let mut entry = match entry_res {
            Ok(e) => e,
            Err(ZipError::InvalidPassword) => {
                return if password.is_some() {
                    ArchiveOutcome::WrongPassword
                } else {
                    ArchiveOutcome::PasswordRequired
                };
            }
            Err(ZipError::UnsupportedArchive(msg))
                if msg == ZipError::PASSWORD_REQUIRED
                    || msg.to_ascii_lowercase().contains("password") =>
            {
                return if password.is_some() {
                    ArchiveOutcome::WrongPassword
                } else {
                    ArchiveOutcome::PasswordRequired
                };
            }
            Err(e) => {
                warnings.push(format!("ZIP 条目 #{idx} 读取失败: {e}"));
                continue;
            }
        };

        if entry.is_dir() {
            continue;
        }
        let name = String::from_utf8_lossy(entry.name_raw()).into_owned();
        let was_encrypted = entry.encrypted();
        if !should_extract_entry(&name) {
            continue;
        }
        if entry.size() > MAX_ENTRY_BYTES {
            warnings.push(format!("{name}: 超出 64 MB 大小限制，已跳过"));
            continue;
        }

        match read_bounded(&mut entry, MAX_ENTRY_BYTES) {
            Ok(bytes) => files.push(ExtractedMedia { name, bytes }),
            Err(e) => {
                // ZipCrypto's 1-byte check header passes 1/256 wrong passwords, then fails DEFLATE/CRC32 during read.
                if was_encrypted && password.is_some() {
                    return ArchiveOutcome::WrongPassword;
                }
                warnings.push(format!("{name}: 解压失败 ({e})"));
            }
        }
    }

    ArchiveOutcome::Extracted { files, warnings }
}

fn is_sevenz_password_err(err: &SevenZError, has_pw: bool) -> Option<ArchiveOutcome> {
    match err {
        SevenZError::PasswordRequired => Some(if has_pw {
            ArchiveOutcome::WrongPassword
        } else {
            ArchiveOutcome::PasswordRequired
        }),
        SevenZError::MaybeBadPassword(_)
        | SevenZError::NextHeaderCrcMismatch
        | SevenZError::ChecksumVerificationFailed => Some(if has_pw {
            ArchiveOutcome::WrongPassword
        } else {
            ArchiveOutcome::PasswordRequired
        }),
        _ => None,
    }
}

fn extract_sevenz(path: &Path, password: Option<&str>) -> ArchiveOutcome {
    let has_pw = password.is_some_and(|p| !p.is_empty());
    let sz_pw = match password {
        Some(pw) if !pw.is_empty() => SevenZPassword::from(pw),
        _ => SevenZPassword::empty(),
    };

    let mut reader = match SevenZReader::open(path, sz_pw) {
        Ok(r) => r,
        Err(e) => {
            if let Some(pw_outcome) = is_sevenz_password_err(&e, has_pw) {
                return pw_outcome;
            }
            return ArchiveOutcome::Error(format!("无法读取 7z 压缩包: {e}"));
        }
    };

    if !has_pw {
        let arch = reader.archive();
        for idx in 0..arch.files.len() {
            if arch.is_file_encrypted(idx) {
                return ArchiveOutcome::PasswordRequired;
            }
        }
    }

    let mut files = Vec::new();
    let mut warnings = Vec::new();

    let res = reader.for_each_entries(|entry, stream| {
        if entry.is_directory() || !entry.has_stream() {
            return Ok(true);
        }
        let name = entry.name().to_owned();
        if !should_extract_entry(&name) {
            // Drain stream cleanly for solid 7z blocks
            let _ = std::io::copy(stream, &mut std::io::sink());
            return Ok(true);
        }
        if entry.size() > MAX_ENTRY_BYTES {
            warnings.push(format!("{name}: 超出 64 MB 大小限制，已跳过"));
            let _ = std::io::copy(stream, &mut std::io::sink());
            return Ok(true);
        }
        let bytes = read_bounded(stream, MAX_ENTRY_BYTES)?;
        files.push(ExtractedMedia { name, bytes });
        Ok(true)
    });

    if let Err(e) = res {
        if let Some(pw_outcome) = is_sevenz_password_err(&e, has_pw) {
            return pw_outcome;
        }
        // In encrypted 7z solid blocks without header encryption, wrong AES key surfaces as LZMA corrupt stream IO error
        if has_pw {
            return ArchiveOutcome::WrongPassword;
        }
        return ArchiveOutcome::Error(format!("7z 解压失败: {e}"));
    }

    ArchiveOutcome::Extracted { files, warnings }
}

fn map_rar_error(err: RarError, has_pw: bool) -> ArchiveOutcome {
    match err {
        RarError::EncryptedArchive | RarError::EncryptedMember { .. } => {
            if has_pw {
                ArchiveOutcome::WrongPassword
            } else {
                ArchiveOutcome::PasswordRequired
            }
        }
        RarError::InvalidPassword
        | RarError::WrongPassword { .. }
        | RarError::HeaderCrcMismatch { .. }
        | RarError::BlockHeaderChecksumMismatch { .. }
        | RarError::DataCrcMismatch { .. }
        | RarError::PackedDataCrcMismatch { .. }
        | RarError::Blake2Mismatch { .. }
        | RarError::PackedDataBlake2Mismatch { .. } => {
            if has_pw {
                ArchiveOutcome::WrongPassword
            } else {
                ArchiveOutcome::Error(format!("RAR 校验失败: {err}"))
            }
        }
        other => {
            if has_pw {
                //RAR4 encrypted streams with wrong password can hit Huffman/LZ decode error before end-of-file CRC
                let msg = other.to_string().to_ascii_lowercase();
                if msg.contains("password") || msg.contains("decrypt") || msg.contains("corrupt") {
                    return ArchiveOutcome::WrongPassword;
                }
            }
            ArchiveOutcome::Error(format!("RAR 解压失败: {other}"))
        }
    }
}

fn extract_rar(path: &Path, password: Option<&str>) -> ArchiveOutcome {
    let has_pw = password.is_some_and(|p| !p.is_empty());
    let file = match File::open(path) {
        Ok(f) => f,
        Err(e) => return ArchiveOutcome::Error(format!("无法读取 RAR 文件: {e}")),
    };

    let mut archive = match password {
        Some(pw) if !pw.is_empty() => match RarArchive::open_with_password(file, pw) {
            Ok(a) => a,
            Err(e) => return map_rar_error(e, true),
        },
        _ => match RarArchive::open(file) {
            Ok(a) => a,
            Err(e) => return map_rar_error(e, false),
        },
    };

    let member_infos: Vec<(usize, String, bool, bool, Option<u64>)> = archive
        .entries()
        .enumerate()
        .map(|(i, m)| (i, m.name, m.is_directory, m.is_encrypted, m.unpacked_size))
        .collect();

    if !has_pw && member_infos.iter().any(|(_, _, is_dir, enc, _)| !*is_dir && *enc) {
        return ArchiveOutcome::PasswordRequired;
    }

    let mut files = Vec::new();
    let mut warnings = Vec::new();

    for (idx, name, is_dir, is_enc, unpacked_size) in member_infos {
        if is_dir {
            continue;
        }
        let entry = match archive.by_index(idx) {
            Ok(e) => e,
            Err(e) => return map_rar_error(e, has_pw || is_enc),
        };
        if !should_extract_entry(&name) {
            if let Err(e) = entry.skip() {
                return map_rar_error(e, has_pw || is_enc);
            }
            continue;
        }
        if let Some(sz) = unpacked_size
            && sz > MAX_ENTRY_BYTES
        {
            warnings.push(format!("{name}: 超出 64 MB 大小限制，已跳过"));
            let _ = entry.skip();
            continue;
        }
        let mut buf = Vec::new();
        if let Err(e) = entry.copy_to(&mut buf) {
            return map_rar_error(e, has_pw || is_enc);
        }
        if (buf.len() as u64) > MAX_ENTRY_BYTES {
            warnings.push(format!("{name}: 超出 64 MB 大小限制，已跳过"));
            continue;
        }
        files.push(ExtractedMedia { name, bytes: buf });
    }

    ArchiveOutcome::Extracted { files, warnings }
}

pub fn extract_archive_images(path: &Path, password: Option<&str>) -> ArchiveOutcome {
    let Some(format) = detect_archive_format(path) else {
        return ArchiveOutcome::Error("不支持的压缩包格式（仅支持 ZIP、7z、RAR）".into());
    };
    match format {
        ArchiveFormat::Zip => extract_zip(path, password),
        ArchiveFormat::SevenZ => extract_sevenz(path, password),
        ArchiveFormat::Rar => extract_rar(path, password),
    }
}
