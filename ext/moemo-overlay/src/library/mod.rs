//! `MediaLibrary` native module exported through `moemo-overlay` for importing images, folders,
//! and password-protected archives (`.zip`, `.7z`, `.rar`), converting to 4-tier WebP + companion GIF.

pub mod archive;
pub mod avif;
pub mod convert;
pub mod db;
pub mod webm;

use std::{
    collections::HashMap,
    fs::{FileTimes, OpenOptions},
    path::{Path, PathBuf},
    sync::{
        Mutex, OnceLock,
        atomic::{AtomicU64, Ordering},
    },
    time::SystemTime,
};

use nsh_core::prelude::*;

use archive::{ArchiveOutcome, archive_category_name, detect_archive_format, extract_archive_images};
use convert::{BatchMediaInput, has_supported_media_extension, ingest_batch_parallel};
use db::{
    ImportOutcome, LibraryStore, compute_storage_stats, find_category_by_id,
    find_or_create_category, library_store, load_snapshot,
};

struct PendingArchive {
    path: PathBuf,
    archive_name: String,
    target_category_id: Option<String>,
}

enum PendingImport {
    Images(Vec<PathBuf>),
    Folder(PathBuf),
}

fn pending_archives() -> &'static Mutex<HashMap<String, PendingArchive>> {
    static MAP: OnceLock<Mutex<HashMap<String, PendingArchive>>> = OnceLock::new();
    MAP.get_or_init(|| Mutex::new(HashMap::new()))
}

fn pending_imports() -> &'static Mutex<HashMap<String, PendingImport>> {
    static MAP: OnceLock<Mutex<HashMap<String, PendingImport>>> = OnceLock::new();
    MAP.get_or_init(|| Mutex::new(HashMap::new()))
}

fn next_pending_import_id() -> String {
    static IMPORT_SEQ: AtomicU64 = AtomicU64::new(1);
    format!("imp_{}", IMPORT_SEQ.fetch_add(1, Ordering::Relaxed))
}

async fn run_blocking<T: Send + 'static>(
    f: impl FnOnce() -> Result<T, String> + Send + 'static,
) -> Result<T, String> {
    match blocking(f).await {
        Ok(res) => res,
        Err(e) => Err(format!("后台导入任务异常: {e}")),
    }
}

/// Safely cleans up temporary copies created in Android's picker cache (`<cacheDir>/<uuid>/0/<file>`),
/// doing nothing on desktop OSes where picked paths point directly to the user's own files.
fn cleanup_android_picked(paths: &[PathBuf]) {
    #[cfg(target_os = "android")]
    {
        for path in paths {
            let s = path.to_string_lossy();
            if s.contains("/cache/") {
                if path.is_dir() {
                    let _ = std::fs::remove_dir_all(path);
                } else {
                    let _ = std::fs::remove_file(path);
                }
                // Also remove empty `/0` and `<uuid>` parent dirs inside cache if empty
                if let Some(p0) = path.parent()
                    && p0.to_string_lossy().contains("/cache/")
                {
                    let _ = std::fs::remove_dir(p0);
                    if let Some(puuid) = p0.parent()
                        && puuid.to_string_lossy().contains("/cache/")
                        && !puuid.to_string_lossy().ends_with("/cache")
                    {
                        let _ = std::fs::remove_dir(puuid);
                    }
                }
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = paths;
    }
}

fn collect_folder_media_files(root: &Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let Ok(entries) = std::fs::read_dir(&dir) else {
            continue;
        };
        let mut children: Vec<PathBuf> = entries.filter_map(|e| e.ok().map(|e| e.path())).collect();
        children.sort();
        for p in children {
            if p.is_dir() {
                stack.push(p);
            } else if let Some(name) = p.file_name().map(|n| n.to_string_lossy())
                && has_supported_media_extension(&name)
            {
                out.push(p);
            }
        }
    }
    out.sort();
    out
}

fn folder_category_name(folder: &Path) -> String {
    let name = folder
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "导入文件夹".into());
    let trimmed = name.trim();
    if trimmed.is_empty() {
        "导入文件夹".into()
    } else {
        trimmed.to_owned()
    }
}

pub(crate) fn notify_library_changed(store: &LibraryStore) {
    let rev = store.bump();
    #[cfg(target_os = "android")]
    {
        let _ = crate::android::settings_set("library_rev", &rev.to_string());
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = crate::desktop_db::settings_set("library_rev", &rev.to_string());
    }
}

fn resolve_explicit_target(
    store: &LibraryStore,
    target_category_id: &str,
) -> Result<Option<(String, String)>, String> {
    let trimmed = target_category_id.trim();
    if trimmed.is_empty() || trimmed == "uncategorized" {
        return Ok(None);
    }
    let Some(found) = find_category_by_id(store, trimmed)? else {
        return Err("目标分类不存在".into());
    };
    Ok(Some(found))
}

fn resolve_commit_target(
    store: &LibraryStore,
    target_category_id: &str,
    target_category_name: &str,
) -> Result<Option<(String, String)>, String> {
    let id_trimmed = target_category_id.trim();
    if id_trimmed == "uncategorized" {
        return Ok(None);
    }
    if !id_trimmed.is_empty() {
        return resolve_explicit_target(store, id_trimmed);
    }
    let name_trimmed = target_category_name.trim();
    if !name_trimmed.is_empty() {
        return Ok(Some(find_or_create_category(store, name_trimmed)?));
    }
    Ok(None)
}

fn import_images_paths_with_target(
    store: &LibraryStore,
    picked: &[PathBuf],
    target_cat: Option<(String, String)>,
) -> Result<ImportOutcome, String> {
    let mut outcome = ImportOutcome::ok();
    if let Some((ref cat_id, ref cat_name)) = target_cat {
        outcome.category_id = Some(cat_id.clone());
        outcome.category_name = Some(cat_name.clone());
    }
    let mut batch = Vec::with_capacity(picked.len());
    for path in picked {
        let fname = path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "image".into());
        match std::fs::read(path) {
            Ok(bytes) => batch.push(BatchMediaInput {
                filename: fname,
                bytes,
            }),
            Err(e) => outcome.errors.push(format!("{fname}: 读取失败 ({e})")),
        }
    }
    ingest_batch_parallel(
        store,
        batch,
        target_cat.as_ref().map(|(id, _)| id.as_str()),
        target_cat.is_some(),
        &mut outcome,
    )?;
    if outcome.imported > 0 || outcome.updated > 0 {
        notify_library_changed(store);
    }
    Ok(outcome)
}

fn import_folder_path_with_target(
    store: &LibraryStore,
    folder: &Path,
    target_cat: Option<(String, String)>,
    created_category_implied: bool,
) -> Result<ImportOutcome, String> {
    let files = collect_folder_media_files(folder);
    let mut outcome = ImportOutcome::ok();
    if let Some((ref cat_id, ref cat_name)) = target_cat {
        outcome.category_id = Some(cat_id.clone());
        outcome.category_name = Some(cat_name.clone());
    }

    let mut batch = Vec::with_capacity(files.len());
    for file_path in &files {
        let fname = file_path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "image".into());
        match std::fs::read(file_path) {
            Ok(bytes) => batch.push(BatchMediaInput {
                filename: fname,
                bytes,
            }),
            Err(e) => outcome.errors.push(format!("{fname}: 读取失败 ({e})")),
        }
    }
    ingest_batch_parallel(
        store,
        batch,
        target_cat.as_ref().map(|(id, _)| id.as_str()),
        target_cat.is_some(),
        &mut outcome,
    )?;
    if outcome.imported > 0 || outcome.updated > 0 || created_category_implied {
        notify_library_changed(store);
    }
    Ok(outcome)
}

fn import_folder_path(
    store: &LibraryStore,
    folder: &Path,
    target_category_id: Option<&str>,
) -> Result<ImportOutcome, String> {
    let target_cat = match target_category_id {
        Some(raw) => resolve_explicit_target(store, raw)?,
        None => {
            let cat_raw_name = folder_category_name(folder);
            Some(find_or_create_category(store, &cat_raw_name)?)
        }
    };
    let files = collect_folder_media_files(folder);
    let mut outcome = ImportOutcome::ok();
    if let Some((ref cat_id, ref cat_name)) = target_cat {
        outcome.category_id = Some(cat_id.clone());
        outcome.category_name = Some(cat_name.clone());
    }

    let mut batch = Vec::with_capacity(files.len());
    for file_path in &files {
        let fname = file_path
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_else(|| "image".into());
        match std::fs::read(file_path) {
            Ok(bytes) => batch.push(BatchMediaInput {
                filename: fname,
                bytes,
            }),
            Err(e) => outcome.errors.push(format!("{fname}: 读取失败 ({e})")),
        }
    }
    ingest_batch_parallel(
        store,
        batch,
        target_cat.as_ref().map(|(id, _)| id.as_str()),
        target_cat.is_some(),
        &mut outcome,
    )?;
    if outcome.imported > 0 || outcome.updated > 0 || target_category_id.is_none() {
        notify_library_changed(store);
    }
    Ok(outcome)
}

fn commit_extracted_archive(
    store: &LibraryStore,
    archive_name: &str,
    files: Vec<archive::ExtractedMedia>,
    warnings: Vec<String>,
    target_category_id: Option<&str>,
) -> Result<ImportOutcome, String> {
    let target_cat = match target_category_id {
        Some(raw) => resolve_explicit_target(store, raw)?,
        None => Some(find_or_create_category(store, archive_name)?),
    };
    let mut outcome = ImportOutcome::ok();
    if let Some((ref cat_id, ref cat_name)) = target_cat {
        outcome.category_id = Some(cat_id.clone());
        outcome.category_name = Some(cat_name.clone());
    }
    outcome.errors.extend(warnings);

    let batch: Vec<BatchMediaInput> = files
        .into_iter()
        .map(|item| BatchMediaInput {
            filename: item.name,
            bytes: item.bytes,
        })
        .collect();
    ingest_batch_parallel(
        store,
        batch,
        target_cat.as_ref().map(|(id, _)| id.as_str()),
        target_cat.is_some(),
        &mut outcome,
    )?;
    if outcome.imported > 0 || outcome.updated > 0 || target_category_id.is_none() {
        notify_library_changed(store);
    }
    Ok(outcome)
}

async fn run_import_images(target_category_id: Option<String>) -> Result<String, String> {
    #[cfg(target_os = "android")]
    let dialog = file_dialog();
    #[cfg(not(target_os = "android"))]
    let dialog = file_dialog().filter(FileFilter::new(
        "图片与动图",
        ["png", "jpg", "jpeg", "jpge", "gif", "webm", "webp", "avif"],
    ));

    let picked = dialog
        .open_files()
        .await
        .map_err(|e| format!("无法打开图片选择器: {e}"))?;
    if picked.is_empty() {
        return Ok(ImportOutcome::cancelled().to_json());
    }

    let store = library_store()?.clone();
    run_blocking(move || {
        let target_cat = match target_category_id.as_deref() {
            Some(raw) => resolve_explicit_target(&store, raw)?,
            None => None,
        };
        let mut outcome = ImportOutcome::ok();
        if let Some((ref cat_id, ref cat_name)) = target_cat {
            outcome.category_id = Some(cat_id.clone());
            outcome.category_name = Some(cat_name.clone());
        }
        let mut batch = Vec::with_capacity(picked.len());
        for path in &picked {
            let fname = path
                .file_name()
                .map(|n| n.to_string_lossy().into_owned())
                .unwrap_or_else(|| "image".into());
            match std::fs::read(path) {
                Ok(bytes) => batch.push(BatchMediaInput {
                    filename: fname,
                    bytes,
                }),
                Err(e) => outcome.errors.push(format!("{fname}: 读取失败 ({e})")),
            }
        }
        ingest_batch_parallel(
            &store,
            batch,
            target_cat.as_ref().map(|(id, _)| id.as_str()),
            target_cat.is_some(),
            &mut outcome,
        )?;
        cleanup_android_picked(&picked);
        if outcome.imported > 0 || outcome.updated > 0 {
            notify_library_changed(&store);
        }
        Ok(outcome.to_json())
    })
    .await
}

async fn run_import_folder(target_category_id: Option<String>) -> Result<String, String> {
    let Some(folder) = file_dialog()
        .open_folder()
        .await
        .map_err(|e| format!("无法打开文件夹选择器: {e}"))?
    else {
        return Ok(ImportOutcome::cancelled().to_json());
    };

    let store = library_store()?.clone();
    run_blocking(move || {
        let outcome = import_folder_path(&store, &folder, target_category_id.as_deref())?;
        cleanup_android_picked(std::slice::from_ref(&folder));
        Ok(outcome.to_json())
    })
    .await
}

async fn run_pick_and_import_archive(target_category_id: Option<String>) -> Result<String, String> {
    #[cfg(target_os = "android")]
    let dialog = file_dialog();
    #[cfg(not(target_os = "android"))]
    let dialog = file_dialog().filter(FileFilter::new("压缩包", ["zip", "7z", "rar"]));

    let Some(path) = dialog
        .open_file()
        .await
        .map_err(|e| format!("无法打开压缩包选择器: {e}"))?
    else {
        return Ok(ImportOutcome::cancelled().to_json());
    };

    let store = library_store()?.clone();
    run_blocking(move || {
        if detect_archive_format(&path).is_none() {
            cleanup_android_picked(std::slice::from_ref(&path));
            let mut out = ImportOutcome {
                status: "error".into(),
                ..ImportOutcome::default()
            };
            out.errors
                .push("不支持的压缩包格式（请选择 .zip、.7z 或 .rar 文件）".into());
            return Ok(out.to_json());
        }

        let archive_name = archive_category_name(&path);
        match extract_archive_images(&path, None) {
            ArchiveOutcome::PasswordRequired => {
                static PENDING_SEQ: AtomicU64 = AtomicU64::new(1);
                let pid = format!("arch_{}", PENDING_SEQ.fetch_add(1, Ordering::Relaxed));
                if let Ok(mut map) = pending_archives().lock() {
                    map.insert(
                        pid.clone(),
                        PendingArchive {
                            path,
                            archive_name: archive_name.clone(),
                            target_category_id,
                        },
                    );
                }
                let out = ImportOutcome {
                    status: "password_required".into(),
                    pending_id: Some(pid),
                    archive_name: Some(archive_name),
                    ..ImportOutcome::default()
                };
                Ok(out.to_json())
            }
            ArchiveOutcome::WrongPassword => {
                cleanup_android_picked(std::slice::from_ref(&path));
                let mut out = ImportOutcome {
                    status: "error".into(),
                    ..ImportOutcome::default()
                };
                out.errors.push("压缩包需要密码且校验失败".into());
                Ok(out.to_json())
            }
            ArchiveOutcome::Extracted { files, warnings } => {
                let out = commit_extracted_archive(
                    &store,
                    &archive_name,
                    files,
                    warnings,
                    target_category_id.as_deref(),
                );
                cleanup_android_picked(std::slice::from_ref(&path));
                Ok(out?.to_json())
            }
            ArchiveOutcome::Error(msg) => {
                cleanup_android_picked(std::slice::from_ref(&path));
                let mut out = ImportOutcome {
                    status: "error".into(),
                    ..ImportOutcome::default()
                };
                out.errors.push(msg);
                Ok(out.to_json())
            }
        }
    })
    .await
}

fn sanitize_slot_key(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .take(48)
        .collect();
    if cleaned.is_empty() {
        "slot_image".into()
    } else {
        cleaned
    }
}

fn touch_file_now(path: &Path) -> Result<(), String> {
    let now = SystemTime::now();
    let times = FileTimes::new().set_accessed(now).set_modified(now);
    let file = OpenOptions::new()
        .write(true)
        .open(path)
        .map_err(|e| format!("无法打开插槽文件更新时间: {e}"))?;
    file.set_times(times)
        .map_err(|e| format!("无法更新插槽文件时间: {e}"))
}

fn notify_media_scanner(paths: &[String]) {
    #[cfg(target_os = "android")]
    {
        crate::android::scan_media_paths(paths);
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = paths;
    }
}

fn normalize_slot_target_ext(fmt: &str) -> Option<&'static str> {
    match fmt.trim().to_ascii_lowercase().as_str() {
        "gif" => Some("gif"),
        "png" => Some("png"),
        "jpeg" | "jpg" | "jpge" => Some("jpg"),
        "webp" => Some("webp"),
        _ => None,
    }
}

fn slot_cache_dir() -> PathBuf {
    library_store()
        .ok()
        .and_then(|s| s.media_root().parent().map(|p| p.join("slot_cache")))
        .unwrap_or_else(|| std::env::temp_dir().join("moemo_slot_cache"))
}

fn prune_slot_cache(cache_dir: &Path, max_entries: usize) {
    let Ok(read_dir) = std::fs::read_dir(cache_dir) else {
        return;
    };
    let mut entries: Vec<(PathBuf, SystemTime)> = read_dir
        .flatten()
        .filter_map(|e| {
            let p = e.path();
            if !p.is_file() {
                return None;
            }
            let mtime = e
                .metadata()
                .ok()
                .and_then(|m| m.modified().ok())
                .unwrap_or(SystemTime::UNIX_EPOCH);
            Some((p, mtime))
        })
        .collect();
    if entries.len() <= max_entries {
        return;
    }
    entries.sort_by_key(|(_, mtime)| *mtime);
    let remove_count = entries.len().saturating_sub(max_entries);
    for (path, _) in entries.into_iter().take(remove_count) {
        let _ = std::fs::remove_file(path);
    }
}

fn save_image_to_slot(
    folder_path: &str,
    source_path: &str,
    sticker_key: &str,
    target_format: Option<&str>,
) -> Result<String, String> {
    let base_trimmed = folder_path.trim();
    if base_trimmed.is_empty() {
        return Err("请先在设置中选择图片保存目录".into());
    }
    let src = PathBuf::from(source_path.trim());
    let src_meta = std::fs::metadata(&src).map_err(|_| "源图片文件不存在".to_string())?;
    if !src_meta.is_file() {
        return Err("源图片文件不存在".into());
    }

    let effective_src: PathBuf = if let Some(fmt) = target_format
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let target_ext = normalize_slot_target_ext(fmt);
        let cache_path = target_ext.map(|ext| {
            slot_cache_dir().join(format!(
                "{}_{}.{ext}",
                sanitize_slot_key(sticker_key),
                src_meta.len()
            ))
        });

        if let Some(ref cached) = cache_path
            && cached
                .metadata()
                .map(|m| m.is_file() && m.len() > 0)
                .unwrap_or(false)
        {
            let _ = touch_file_now(cached);
            cached.clone()
        } else {
            let source_bytes =
                std::fs::read(&src).map_err(|e| format!("读取源图片失败: {e}"))?;
            let (converted, ext) =
                convert::convert_media_for_slot(&source_bytes, source_path.trim(), fmt)?;
            if let Some(bytes) = converted {
                let cache_dir = slot_cache_dir();
                let _ = std::fs::create_dir_all(&cache_dir);
                let final_path = cache_path.unwrap_or_else(|| {
                    cache_dir.join(format!(
                        "{}_{}.{ext}",
                        sanitize_slot_key(sticker_key),
                        src_meta.len()
                    ))
                });
                let tmp_path = cache_dir.join(format!(
                    ".tmp_{}_{}.{ext}",
                    sanitize_slot_key(sticker_key),
                    db::now_ms()
                ));
                std::fs::write(&tmp_path, &bytes)
                    .map_err(|e| format!("写入转换缓存文件失败: {e}"))?;
                if std::fs::rename(&tmp_path, &final_path).is_err() {
                    let _ = std::fs::remove_file(&final_path);
                    std::fs::rename(&tmp_path, &final_path)
                        .map_err(|e| format!("保存转换缓存文件失败: {e}"))?;
                }
                prune_slot_cache(&cache_dir, 200);
                final_path
            } else {
                src.clone()
            }
        }
    } else {
        src.clone()
    };

    save_prepared_file_to_slot(base_trimmed, &effective_src, sticker_key)
}

fn save_prepared_file_to_slot(
    base_trimmed: &str,
    src: &Path,
    sticker_key: &str,
) -> Result<String, String> {
    #[cfg(target_os = "android")]
    {
        if base_trimmed.contains("/cache/nsh-picked-") {
            return Err("当前目录为临时缓存路径，请在设置中重新选择文件夹".into());
        }
        if base_trimmed.starts_with("content://") {
            let source_path_str = src.to_string_lossy();
            let raw = crate::android::save_to_slot(base_trimmed, source_path_str.as_ref(), sticker_key)?;
            if let Ok(val) = serde_json::from_str::<serde_json::Value>(&raw) {
                if let Some(err) = val.get("error").and_then(|v| v.as_str()) {
                    return Err(err.to_string());
                }
            }
            return Ok(raw);
        }
    }

    let slot_dir = PathBuf::from(base_trimmed).join("slot");
    std::fs::create_dir_all(&slot_dir)
        .map_err(|e| format!("无法创建 slot 文件夹: {e}"))?;

    let ext = src
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.trim().to_ascii_lowercase())
        .filter(|s| !s.is_empty() && s.chars().all(|c| c.is_ascii_alphanumeric()))
        .unwrap_or_else(|| "webp".into());
    let target_name = format!("{}.{ext}", sanitize_slot_key(sticker_key));
    let target_path = slot_dir.join(&target_name);
    let target_str = target_path.to_string_lossy().into_owned();

    let mut scan_paths: Vec<String> = Vec::new();
    let already_exists = target_path.is_file();

    // Remove any other files in `slot/` so it strictly acts as a single-image slot.
    if let Ok(entries) = std::fs::read_dir(&slot_dir) {
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_file() {
                let is_target = already_exists
                    && entry.file_name().to_string_lossy().eq_ignore_ascii_case(&target_name);
                if !is_target {
                    let removed_str = path.to_string_lossy().into_owned();
                    if std::fs::remove_file(&path).is_ok() {
                        scan_paths.push(removed_str);
                    }
                }
            }
        }
    }

    let status = if already_exists {
        touch_file_now(&target_path)?;
        "touched"
    } else {
        std::fs::copy(&src, &target_path)
            .map_err(|e| format!("保存图片到 slot 失败: {e}"))?;
        let _ = touch_file_now(&target_path);
        "saved"
    };

    scan_paths.push(target_str.clone());
    notify_media_scanner(&scan_paths);

    serde_json::to_string(&serde_json::json!({
        "status": status,
        "path": target_str,
    }))
    .map_err(|e| e.to_string())
}

/// Cross-platform sticker and media library (`MediaLibrary`).
#[module]
pub struct MediaLibrary;

#[module]
impl MediaLibrary {
    /// Returns the full persisted library snapshot (`{ revision, categories, stickers }`) as JSON.
    pub async fn snapshot() -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let snap = load_snapshot(&store)?;
            serde_json::to_string(&snap).map_err(|e| e.to_string())
        })
        .await
    }

    /// Monotonic revision counter incremented whenever categories or stickers change.
    pub async fn revision() -> Result<i64, String> {
        let store = library_store()?;
        Ok(store.revision.load(Ordering::SeqCst) as i64)
    }

    /// Returns real disk usage statistics broken down by media tiers, GIFs, database, and temp cache.
    pub async fn storage_stats() -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let stats = compute_storage_stats(&store)?;
            serde_json::to_string(&stats).map_err(|e| e.to_string())
        })
        .await
    }

    /// Opens the native single-image picker, converts the selected image into a crisp square
    /// RGBA PNG stored inside `<dataDir>/floating_icon_<ts>.png` (so both Android `BallView`
    /// and NSH `<Image>` can read it persistently), cleans up older icon files and Android
    /// picker caches, and returns the saved path (or `""` if cancelled).
    pub async fn pick_floating_icon() -> Result<String, String> {
        #[cfg(target_os = "android")]
        let dialog = file_dialog();
        #[cfg(not(target_os = "android"))]
        let dialog = file_dialog().filter(FileFilter::new(
            "图片",
            ["png", "jpg", "jpeg", "jpge", "webp", "gif", "avif"],
        ));

        let Some(path) = dialog
            .open_file()
            .await
            .map_err(|e| format!("无法打开图片选择器: {e}"))?
        else {
            return Ok(String::new());
        };

        let store = library_store()?.clone();
        run_blocking(move || {
            let fname = path
                .file_name()
                .map(|n| n.to_string_lossy().into_owned())
                .unwrap_or_else(|| "icon.png".into());
            let read_res = std::fs::read(&path);
            cleanup_android_picked(std::slice::from_ref(&path));
            let bytes = read_res.map_err(|e| format!("读取所选图片失败: {e}"))?;
            let png_bytes = convert::encode_floating_icon_png(&bytes, &fname)?;

            let target_name = format!("floating_icon_{}.png", db::now_ms());
            let target_path = store.root.join(&target_name);
            let tmp_path = store.root.join(format!(".{target_name}.tmp"));
            std::fs::write(&tmp_path, &png_bytes)
                .map_err(|e| format!("写入悬浮球图标失败: {e}"))?;
            if let Err(e) = std::fs::rename(&tmp_path, &target_path) {
                let _ = std::fs::remove_file(&tmp_path);
                return Err(format!("保存悬浮球图标失败: {e}"));
            }

            if let Ok(entries) = std::fs::read_dir(&store.root) {
                for entry in entries.flatten() {
                    let name = entry.file_name().to_string_lossy().into_owned();
                    if name.starts_with("floating_icon_")
                        && name.ends_with(".png")
                        && name != target_name
                    {
                        let _ = std::fs::remove_file(entry.path());
                    }
                }
            }

            Ok(target_path.to_string_lossy().into_owned())
        })
        .await
    }

    /// Deletes any persisted custom floating ball icon files in `<dataDir>`.
    pub async fn clear_floating_icon() -> Result<bool, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            if let Ok(entries) = std::fs::read_dir(&store.root) {
                for entry in entries.flatten() {
                    let name = entry.file_name().to_string_lossy().into_owned();
                    if name.starts_with("floating_icon_") && name.ends_with(".png") {
                        let _ = std::fs::remove_file(entry.path());
                    }
                }
            }
            Ok(true)
        })
        .await
    }

    /// Opens the system folder picker to choose the persistent directory whose `slot` subfolder
    /// receives images tapped in the floating window. Returns `""` if cancelled.
    pub async fn pick_slot_folder() -> Result<String, String> {
        #[cfg(target_os = "android")]
        {
            return run_blocking(crate::android::pick_slot_folder).await;
        }
        #[cfg(not(target_os = "android"))]
        {
            let Some(folder) = file_dialog()
                .open_folder()
                .await
                .map_err(|e| format!("无法打开文件夹选择器: {e}"))?
            else {
                return Ok(String::new());
            };
            Ok(folder.to_string_lossy().into_owned())
        }
    }

    /// Saves a tapped sticker into `<folder_path>/slot/` using single-slot replacement semantics,
    /// optionally converting it to the selected output format (`"gif"`, `"png"`, `"jpeg"`, `"webp"`):
    /// - If the same sticker (and format) is already in `slot/`, updates its modification time to now (`"touched"`).
    /// - Otherwise deletes any previous file(s) in `slot/`, writes the new file in, and sets its
    ///   modification time to now (`"saved"`).
    pub async fn save_to_slot(
        folder_path: String,
        source_path: String,
        sticker_key: String,
        format: Option<String>,
    ) -> Result<String, String> {
        run_blocking(move || {
            save_image_to_slot(&folder_path, &source_path, &sticker_key, format.as_deref())
        })
        .await
    }

    /// Opens the multi-file picker (`png`, `jpg`, `jpeg`, `jpge`, `gif`, `webm`, `webp`, `avif`)
    /// and imports all picked files into Uncategorized (`category_id = NULL`).
    pub async fn import_images() -> Result<String, String> {
        run_import_images(None).await
    }

    /// Opens the multi-file picker and imports all picked files into the specified category ID
    /// (or Uncategorized when `"uncategorized"`).
    pub async fn import_images_to(target_category_id: String) -> Result<String, String> {
        run_import_images(Some(target_category_id)).await
    }

    /// Opens the system folder picker, reads the folder's name, finds or creates a category with
    /// that name, and batch-imports all supported images inside the folder into that category.
    pub async fn import_folder() -> Result<String, String> {
        run_import_folder(None).await
    }

    /// Opens the system folder picker and batch-imports all supported images inside the folder
    /// directly into the specified category ID (or Uncategorized when `"uncategorized"`).
    pub async fn import_folder_to(target_category_id: String) -> Result<String, String> {
        run_import_folder(Some(target_category_id)).await
    }

    /// Opens the multi-file image picker without importing yet, storing picked paths under a
    /// `pendingId` so the UI can ask the user which category to save them into.
    pub async fn pick_images_pending() -> Result<String, String> {
        #[cfg(target_os = "android")]
        let dialog = file_dialog();
        #[cfg(not(target_os = "android"))]
        let dialog = file_dialog().filter(FileFilter::new(
            "图片与动图",
            ["png", "jpg", "jpeg", "jpge", "gif", "webm", "webp", "avif"],
        ));

        let picked = dialog
            .open_files()
            .await
            .map_err(|e| format!("无法打开图片选择器: {e}"))?;
        if picked.is_empty() {
            return serde_json::to_string(&serde_json::json!({ "status": "cancelled" }))
                .map_err(|e| e.to_string());
        }

        let count = picked.len();
        let pid = next_pending_import_id();
        if let Ok(mut map) = pending_imports().lock() {
            map.insert(pid.clone(), PendingImport::Images(picked));
        }
        serde_json::to_string(&serde_json::json!({
            "status": "picked",
            "pendingId": pid,
            "kind": "images",
            "count": count,
        }))
        .map_err(|e| e.to_string())
    }

    /// Opens the system folder picker without importing yet, storing the picked folder and its
    /// display name under a `pendingId` so the UI can ask the user which category to save into.
    pub async fn pick_folder_pending() -> Result<String, String> {
        let Some(folder) = file_dialog()
            .open_folder()
            .await
            .map_err(|e| format!("无法打开文件夹选择器: {e}"))?
        else {
            return serde_json::to_string(&serde_json::json!({ "status": "cancelled" }))
                .map_err(|e| e.to_string());
        };

        let folder_name = folder_category_name(&folder);
        let pid = next_pending_import_id();
        if let Ok(mut map) = pending_imports().lock() {
            map.insert(pid.clone(), PendingImport::Folder(folder));
        }
        serde_json::to_string(&serde_json::json!({
            "status": "picked",
            "pendingId": pid,
            "kind": "folder",
            "folderName": folder_name,
        }))
        .map_err(|e| e.to_string())
    }

    /// Commits a pending image/folder import into either an explicit `target_category_id`
    /// (`"uncategorized"` or DB category ID) or a category created/matched by `target_category_name`.
    pub async fn commit_pending_import(
        pending_id: String,
        target_category_id: String,
        target_category_name: String,
    ) -> Result<String, String> {
        let pending = {
            let mut map = pending_imports().lock().map_err(|e| e.to_string())?;
            map.remove(&pending_id)
        };
        let Some(entry) = pending else {
            return Err("待导入会话已过期，请重新选择".into());
        };

        let store = library_store()?.clone();
        run_blocking(move || match entry {
            PendingImport::Images(picked) => {
                let target_cat =
                    resolve_commit_target(&store, &target_category_id, &target_category_name)?;
                let res = import_images_paths_with_target(&store, &picked, target_cat);
                cleanup_android_picked(&picked);
                Ok(res?.to_json())
            }
            PendingImport::Folder(path) => {
                let created_implied = target_category_id.trim().is_empty()
                    && !target_category_name.trim().is_empty();
                let target_cat =
                    resolve_commit_target(&store, &target_category_id, &target_category_name)?;
                let res = import_folder_path_with_target(&store, &path, target_cat, created_implied);
                cleanup_android_picked(std::slice::from_ref(&path));
                Ok(res?.to_json())
            }
        })
        .await
    }

    /// Cancels a pending image/folder import session and cleans up any Android picker cache copies.
    pub async fn cancel_pending_import(pending_id: String) -> Result<bool, String> {
        let removed = {
            let mut map = pending_imports().lock().map_err(|e| e.to_string())?;
            map.remove(&pending_id)
        };
        match removed {
            Some(PendingImport::Images(paths)) => {
                cleanup_android_picked(&paths);
                Ok(true)
            }
            Some(PendingImport::Folder(path)) => {
                cleanup_android_picked(std::slice::from_ref(&path));
                Ok(true)
            }
            None => Ok(false),
        }
    }

    /// Consumes any image(s) shared to `moemo` from another Android app via `ACTION_SEND` /
    /// `ACTION_SEND_MULTIPLE` and registers them as a pending image import session (`pendingId`)
    /// so the UI can open the category picker dialog and save them.
    pub async fn take_shared_images_pending() -> Result<String, String> {
        #[cfg(target_os = "android")]
        {
            let raw = crate::android::take_pending_shared_images()?;
            let trimmed = raw.trim();
            if trimmed.is_empty() {
                return serde_json::to_string(&serde_json::json!({ "status": "none" }))
                    .map_err(|e| e.to_string());
            }
            let parsed: Vec<String> = serde_json::from_str(trimmed).unwrap_or_default();
            let paths: Vec<PathBuf> = parsed
                .into_iter()
                .map(PathBuf::from)
                .filter(|p| p.is_file())
                .collect();
            if paths.is_empty() {
                return serde_json::to_string(&serde_json::json!({ "status": "none" }))
                    .map_err(|e| e.to_string());
            }
            let count = paths.len();
            let pid = next_pending_import_id();
            if let Ok(mut map) = pending_imports().lock() {
                map.insert(pid.clone(), PendingImport::Images(paths));
            }
            serde_json::to_string(&serde_json::json!({
                "status": "picked",
                "pendingId": pid,
                "kind": "images",
                "count": count,
            }))
            .map_err(|e| e.to_string())
        }
        #[cfg(not(target_os = "android"))]
        {
            serde_json::to_string(&serde_json::json!({ "status": "none" }))
                .map_err(|e| e.to_string())
        }
    }

    /// Opens the archive picker (`.zip`, `.7z`, `.rar`).
    /// - If unencrypted: extracts and imports immediately into a category named after the archive.
    /// - If encrypted: returns `{ status: "password_required", pendingId, archiveName }` so the UI
    ///   can prompt for a password without re-picking the file.
    pub async fn pick_and_import_archive() -> Result<String, String> {
        run_pick_and_import_archive(None).await
    }

    /// Opens the archive picker (`.zip`, `.7z`, `.rar`) and imports all extracted media directly
    /// into the specified category ID (or Uncategorized when `"uncategorized"`).
    pub async fn pick_and_import_archive_to(target_category_id: String) -> Result<String, String> {
        run_pick_and_import_archive(Some(target_category_id)).await
    }

    /// Decrypts and imports a previously picked password-protected archive (`pendingId`).
    /// Keeps `pendingId` alive on `"wrong_password"` so the user can retry immediately.
    pub async fn import_pending_archive(
        pending_id: String,
        password: String,
    ) -> Result<String, String> {
        let (path, archive_name, target_category_id) = {
            let map = pending_archives().lock().map_err(|e| e.to_string())?;
            let Some(entry) = map.get(&pending_id) else {
                return Err("待解压的压缩包会话已过期，请重新选择压缩包".into());
            };
            (
                entry.path.clone(),
                entry.archive_name.clone(),
                entry.target_category_id.clone(),
            )
        };

        if password.is_empty() {
            let mut out = ImportOutcome {
                status: "wrong_password".into(),
                pending_id: Some(pending_id),
                archive_name: Some(archive_name),
                ..ImportOutcome::default()
            };
            out.errors.push("请输入压缩包密码".into());
            return Ok(out.to_json());
        }

        let store = library_store()?.clone();
        run_blocking(move || match extract_archive_images(&path, Some(&password)) {
            ArchiveOutcome::PasswordRequired | ArchiveOutcome::WrongPassword => {
                let mut out = ImportOutcome {
                    status: "wrong_password".into(),
                    pending_id: Some(pending_id),
                    archive_name: Some(archive_name),
                    ..ImportOutcome::default()
                };
                out.errors.push("密码错误，请重新输入".into());
                Ok(out.to_json())
            }
            ArchiveOutcome::Extracted { files, warnings } => {
                if let Ok(mut map) = pending_archives().lock() {
                    map.remove(&pending_id);
                }
                let res = commit_extracted_archive(
                    &store,
                    &archive_name,
                    files,
                    warnings,
                    target_category_id.as_deref(),
                );
                cleanup_android_picked(std::slice::from_ref(&path));
                Ok(res?.to_json())
            }
            ArchiveOutcome::Error(msg) => {
                if let Ok(mut map) = pending_archives().lock() {
                    map.remove(&pending_id);
                }
                cleanup_android_picked(std::slice::from_ref(&path));
                let mut out = ImportOutcome {
                    status: "error".into(),
                    ..ImportOutcome::default()
                };
                out.errors.push(msg);
                Ok(out.to_json())
            }
        })
        .await
    }

    /// Cancels a pending password-protected archive session and cleans up any Android picker cache copy.
    pub async fn cancel_pending_archive(pending_id: String) -> Result<bool, String> {
        let removed = {
            let mut map = pending_archives().lock().map_err(|e| e.to_string())?;
            map.remove(&pending_id)
        };
        if let Some(entry) = removed {
            cleanup_android_picked(std::slice::from_ref(&entry.path));
            Ok(true)
        } else {
            Ok(false)
        }
    }

    /// Direct path import helper (used by automated tests and desktop drag-and-drop).
    /// Supports image paths, folder paths, or archive paths (`.zip`, `.7z`, `.rar`).
    pub async fn import_paths_direct(
        paths: Vec<String>,
        category_name: Option<String>,
        password: Option<String>,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            if paths.len() == 1 {
                let single = PathBuf::from(&paths[0]);
                if single.is_dir() {
                    let out = import_folder_path(&store, &single, None)?;
                    return Ok(out.to_json());
                }
                if single.is_file() && detect_archive_format(&single).is_some() {
                    let arch_name = category_name
                        .filter(|s| !s.trim().is_empty())
                        .unwrap_or_else(|| archive_category_name(&single));
                    match extract_archive_images(&single, password.as_deref()) {
                        ArchiveOutcome::PasswordRequired => {
                            let out = ImportOutcome {
                                status: "password_required".into(),
                                archive_name: Some(arch_name),
                                ..ImportOutcome::default()
                            };
                            return Ok(out.to_json());
                        }
                        ArchiveOutcome::WrongPassword => {
                            let mut out = ImportOutcome {
                                status: "wrong_password".into(),
                                archive_name: Some(arch_name),
                                ..ImportOutcome::default()
                            };
                            out.errors.push("密码错误".into());
                            return Ok(out.to_json());
                        }
                        ArchiveOutcome::Extracted { files, warnings } => {
                            let out =
                                commit_extracted_archive(&store, &arch_name, files, warnings, None)?;
                            return Ok(out.to_json());
                        }
                        ArchiveOutcome::Error(msg) => {
                            let mut out = ImportOutcome {
                                status: "error".into(),
                                ..ImportOutcome::default()
                            };
                            out.errors.push(msg);
                            return Ok(out.to_json());
                        }
                    }
                }
            }

            let target_cat = if let Some(name) = category_name.filter(|s| !s.trim().is_empty()) {
                Some(find_or_create_category(&store, &name)?)
            } else {
                None
            };

            let mut outcome = ImportOutcome::ok();
            if let Some((ref cid, ref cname)) = target_cat {
                outcome.category_id = Some(cid.clone());
                outcome.category_name = Some(cname.clone());
            }
            let mut batch = Vec::with_capacity(paths.len());
            for raw in &paths {
                let p = PathBuf::from(raw);
                let fname = p
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or_else(|| "image".into());
                match std::fs::read(&p) {
                    Ok(bytes) => batch.push(BatchMediaInput {
                        filename: fname,
                        bytes,
                    }),
                    Err(e) => outcome.errors.push(format!("{fname}: {e}")),
                }
            }
            ingest_batch_parallel(
                &store,
                batch,
                target_cat.as_ref().map(|(id, _)| id.as_str()),
                target_cat.is_some(),
                &mut outcome,
            )?;
            if outcome.imported > 0 || outcome.updated > 0 || target_cat.is_some() {
                notify_library_changed(&store);
            }
            Ok(outcome.to_json())
        })
        .await
    }

    /// Consumes any non-media text/link payload(s) shared to `moemo` from external apps
    /// (e.g. Twitter/X Share Sheet) so installed plugins can recognize and handle them.
    pub async fn take_shared_text_pending() -> Result<String, String> {
        #[cfg(target_os = "android")]
        {
            let raw = crate::android::take_pending_shared_text()?;
            let trimmed = raw.trim();
            if trimmed.is_empty() {
                return serde_json::to_string(&serde_json::json!({
                    "status": "none",
                    "items": [],
                }))
                .map_err(|e| e.to_string());
            }
            let items: Vec<String> = serde_json::from_str::<Vec<String>>(trimmed)
                .unwrap_or_default()
                .into_iter()
                .map(|s| s.trim().to_owned())
                .filter(|s| !s.is_empty())
                .collect();
            if items.is_empty() {
                return serde_json::to_string(&serde_json::json!({
                    "status": "none",
                    "items": [],
                }))
                .map_err(|e| e.to_string());
            }
            serde_json::to_string(&serde_json::json!({
                "status": "received",
                "items": items,
            }))
            .map_err(|e| e.to_string())
        }
        #[cfg(not(target_os = "android"))]
        {
            serde_json::to_string(&serde_json::json!({
                "status": "none",
                "items": [],
            }))
            .map_err(|e| e.to_string())
        }
    }

    /// Imports raw image/sticker bytes (base64-encoded, e.g. downloaded by a plugin) directly into
    /// the media library with full 4-tier WebP conversion and SHA-256 deduplication.
    pub async fn import_media_bytes(
        filename: String,
        base64_data: String,
        target_category_id: String,
        target_category_name: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let bytes = decode_base64_str(&base64_data)?;
            if bytes.is_empty() {
                return Err("下载的媒体数据为空".into());
            }
            let target_cat =
                resolve_commit_target(&store, &target_category_id, &target_category_name)?;
            let mut outcome = ImportOutcome::ok();
            if let Some((ref cid, ref cname)) = target_cat {
                outcome.category_id = Some(cid.clone());
                outcome.category_name = Some(cname.clone());
            }
            let safe_name = sanitize_download_filename(&filename, "media.png");
            ingest_batch_parallel(
                &store,
                vec![BatchMediaInput {
                    filename: safe_name,
                    bytes,
                }],
                target_cat.as_ref().map(|(id, _)| id.as_str()),
                target_cat.is_some(),
                &mut outcome,
            )?;
            if outcome.imported > 0 || outcome.updated > 0 || target_cat.is_some() {
                notify_library_changed(&store);
            }
            Ok(outcome.to_json())
        })
        .await
    }

    /// Converts an MP4 video/GIF (base64-encoded, e.g. X/Twitter `animated_gif` MP4) into a
    /// looping GIF according to `quality` (`"small"`, `"balanced"`, `"high"`) and imports it into
    /// the media library as an animated sticker.
    pub async fn import_mp4_as_gif_bytes(
        filename: String,
        base64_data: String,
        quality: String,
        target_category_id: String,
        target_category_name: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let mp4_bytes = decode_base64_str(&base64_data)?;
            if mp4_bytes.is_empty() {
                return Err("下载的视频数据为空".into());
            }
            let gif_bytes = convert_mp4_bytes_to_gif(&mp4_bytes, &quality)?;
            let target_cat =
                resolve_commit_target(&store, &target_category_id, &target_category_name)?;
            let mut outcome = ImportOutcome::ok();
            if let Some((ref cid, ref cname)) = target_cat {
                outcome.category_id = Some(cid.clone());
                outcome.category_name = Some(cname.clone());
            }
            let base = sanitize_download_filename(&filename, "x_gif.gif");
            let gif_name = if let Some((stem, _)) = base.rsplit_once('.') {
                format!("{stem}.gif")
            } else {
                format!("{base}.gif")
            };
            ingest_batch_parallel(
                &store,
                vec![BatchMediaInput {
                    filename: gif_name,
                    bytes: gif_bytes,
                }],
                target_cat.as_ref().map(|(id, _)| id.as_str()),
                target_cat.is_some(),
                &mut outcome,
            )?;
            if outcome.imported > 0 || outcome.updated > 0 || target_cat.is_some() {
                notify_library_changed(&store);
            }
            Ok(outcome.to_json())
        })
        .await
    }

    /// Extracts frames once from an MP4 video/GIF (base64-encoded) and encodes all three GIF
    /// quality presets (`small`, `balanced`, `high`) in parallel, caching the resulting `.gif`
    /// files under `<dataDir>/xdl_cache/` and returning exact byte sizes, dimensions, FPS, and
    /// frame counts for each preset.
    pub async fn prepare_mp4_gif_presets(
        cache_key: String,
        base64_data: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let mp4_bytes = decode_base64_str(&base64_data)?;
            if mp4_bytes.is_empty() {
                return Err("下载的视频数据为空".into());
            }
            let safe_key = sanitize_slot_key(&cache_key);
            let cache_dir = store.root.join("xdl_cache");
            let _ = std::fs::create_dir_all(&cache_dir);

            let (base_w, base_h, frames) = extract_mp4_frames_once(&mp4_bytes)?;
            let presets_spec: [(&str, u32, usize, u32); 3] = [
                ("small", 260, 24, 10),
                ("balanced", 360, 36, 12),
                ("high", 480, 48, 15),
            ];

            let results: std::sync::Mutex<Vec<(&str, Result<convert::EncodedGifDetail, String>)>> =
                std::sync::Mutex::new(Vec::new());
            std::thread::scope(|s| {
                for &(name, max_side, max_frames, target_fps) in &presets_spec {
                    let frames_ref = &frames;
                    let results_ref = &results;
                    s.spawn(move || {
                        let res = convert::encode_animated_gif_detailed(
                            frames_ref, base_w, base_h, max_side, max_frames, target_fps,
                        );
                        if let Ok(mut guard) = results_ref.lock() {
                            guard.push((name, res));
                        }
                    });
                }
            });

            let mut presets_map = serde_json::Map::new();
            for (name, res) in results.into_inner().unwrap_or_default() {
                let detail = res?;
                let out_path = cache_dir.join(format!("{safe_key}_{name}.gif"));
                std::fs::write(&out_path, &detail.bytes)
                    .map_err(|e| format!("写入 GIF 缓存失败: {e}"))?;
                presets_map.insert(
                    name.to_owned(),
                    serde_json::json!({
                        "width": detail.width,
                        "height": detail.height,
                        "fps": detail.fps,
                        "frameCount": detail.frame_count,
                        "bytes": detail.bytes.len(),
                        "path": out_path.to_string_lossy().into_owned(),
                    }),
                );
            }
            prune_slot_cache(&cache_dir, 30);

            serde_json::to_string(&serde_json::json!({
                "status": "ok",
                "mp4Bytes": mp4_bytes.len(),
                "presets": presets_map,
            }))
            .map_err(|e| e.to_string())
        })
        .await
    }

    /// Downloads, sanitizes, and caches an MP4 video directly from `url` in native code
    /// under `<dataDir>/xdl_cache/` (reusing any non-empty cached file immediately and
    /// eliminating QuickJS Base64 string encoding + multi-MB JSON IPC transfer).
    pub async fn cache_mp4_url(
        cache_key: String,
        url: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let safe_key = sanitize_slot_key(&cache_key);
            let cache_dir = store.root.join("xdl_cache");
            std::fs::create_dir_all(&cache_dir)
                .map_err(|e| format!("无法创建视频缓存目录: {e}"))?;
            let mp4_cache_path = cache_dir.join(format!("{safe_key}.mp4"));

            if let Ok(meta) = std::fs::metadata(&mp4_cache_path)
                && meta.is_file()
                && meta.len() > 0
            {
                let _ = touch_file_now(&mp4_cache_path);
                return serde_json::to_string(&serde_json::json!({
                    "status": "ok",
                    "mp4Bytes": meta.len(),
                    "mp4Path": mp4_cache_path.to_string_lossy().into_owned(),
                    "mp4Sanitized": false,
                }))
                .map_err(|e| e.to_string());
            }

            let tmp_path = cache_dir.join(format!(".tmp_dl_{safe_key}_{}.mp4", db::now_ms()));
            download_remote_url_to_file(&url, &tmp_path)?;
            let mut mp4_bytes = std::fs::read(&tmp_path)
                .map_err(|e| {
                    let _ = std::fs::remove_file(&tmp_path);
                    format!("读取下载视频失败: {e}")
                })?;
            if mp4_bytes.is_empty() {
                let _ = std::fs::remove_file(&tmp_path);
                return Err("下载的视频数据为空".into());
            }
            let patched_ctts = sanitize_mp4_for_android(&mut mp4_bytes);
            if patched_ctts > 0 {
                std::fs::write(&tmp_path, &mp4_bytes)
                    .map_err(|e| format!("写入修复视频缓存失败: {e}"))?;
            }
            if std::fs::rename(&tmp_path, &mp4_cache_path).is_err() {
                let _ = std::fs::remove_file(&mp4_cache_path);
                std::fs::rename(&tmp_path, &mp4_cache_path)
                    .map_err(|e| format!("保存视频缓存失败: {e}"))?;
            }
            prune_slot_cache(&cache_dir, 96);
            serde_json::to_string(&serde_json::json!({
                "status": "ok",
                "mp4Bytes": mp4_bytes.len(),
                "mp4Path": mp4_cache_path.to_string_lossy().into_owned(),
                "mp4Sanitized": patched_ctts > 0,
            }))
            .map_err(|e| e.to_string())
        })
        .await
    }

    /// Downloads a remote image/sticker URL directly in native code and imports it into
    /// the media library (bypassing QuickJS Base64 encoding + JSON IPC).
    pub async fn import_media_url(
        filename: String,
        url: String,
        target_category_id: String,
        target_category_name: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let bytes = download_remote_url_bytes(&url)?;
            let target_cat =
                resolve_commit_target(&store, &target_category_id, &target_category_name)?;
            let mut outcome = ImportOutcome::ok();
            if let Some((ref cid, ref cname)) = target_cat {
                outcome.category_id = Some(cid.clone());
                outcome.category_name = Some(cname.clone());
            }
            let safe_name = sanitize_download_filename(&filename, "media.png");
            ingest_batch_parallel(
                &store,
                vec![BatchMediaInput {
                    filename: safe_name,
                    bytes,
                }],
                target_cat.as_ref().map(|(id, _)| id.as_str()),
                target_cat.is_some(),
                &mut outcome,
            )?;
            if outcome.imported > 0 || outcome.updated > 0 || target_cat.is_some() {
                notify_library_changed(&store);
            }
            Ok(outcome.to_json())
        })
        .await
    }

    /// Downloads a remote photo/video URL directly in native code and saves it to Downloads/moemo.
    pub async fn save_media_url(
        filename: String,
        url: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let mut bytes = download_remote_url_bytes(&url)?;
            if is_mp4_bytes(&bytes) {
                sanitize_mp4_for_android(&mut bytes);
            }
            save_bytes_to_downloads(&store, &filename, &bytes, "moemo_media.bin")
        })
        .await
    }

    /// Sanitizes and caches an MP4 video (base64-encoded) once under `<dataDir>/xdl_cache/`
    /// so `<Video>` preview, GIF preset conversion, and "Save MP4" all reuse the exact same local file.
    pub async fn cache_mp4_bytes(
        cache_key: String,
        base64_data: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let mut mp4_bytes = decode_base64_str(&base64_data)?;
            if mp4_bytes.is_empty() {
                return Err("下载的视频数据为空".into());
            }
            let patched_ctts = sanitize_mp4_for_android(&mut mp4_bytes);
            let safe_key = sanitize_slot_key(&cache_key);
            let cache_dir = store.root.join("xdl_cache");
            std::fs::create_dir_all(&cache_dir)
                .map_err(|e| format!("无法创建视频缓存目录: {e}"))?;
            let mp4_cache_path = cache_dir.join(format!("{safe_key}.mp4"));
            let need_write = std::fs::metadata(&mp4_cache_path)
                .map(|m| m.len() != mp4_bytes.len() as u64)
                .unwrap_or(true);
            if need_write {
                let tmp_path = cache_dir.join(format!(".tmp_{safe_key}_{}.mp4", db::now_ms()));
                std::fs::write(&tmp_path, &mp4_bytes)
                    .map_err(|e| format!("写入视频缓存失败: {e}"))?;
                if std::fs::rename(&tmp_path, &mp4_cache_path).is_err() {
                    let _ = std::fs::remove_file(&mp4_cache_path);
                    std::fs::rename(&tmp_path, &mp4_cache_path)
                        .map_err(|e| format!("保存视频缓存失败: {e}"))?;
                }
            }
            prune_slot_cache(&cache_dir, 40);
            serde_json::to_string(&serde_json::json!({
                "status": "ok",
                "mp4Bytes": mp4_bytes.len(),
                "mp4Path": mp4_cache_path.to_string_lossy().into_owned(),
                "mp4Sanitized": patched_ctts > 0,
            }))
            .map_err(|e| e.to_string())
        })
        .await
    }

    /// Converts an already-cached local MP4 file into a looping GIF for the requested quality
    /// preset (`"small"`, `"balanced"`, `"high"`, `"max"`) with zero Base64 transfer and zero MP4 copy.
    pub async fn convert_cached_mp4_gif_preset(
        cache_key: String,
        mp4_path: String,
        quality: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let src_path = PathBuf::from(mp4_path.trim());
            let mp4_len = std::fs::metadata(&src_path)
                .map(|m| m.len())
                .map_err(|_| "本地缓存视频文件不存在".to_owned())?;
            if mp4_len == 0 {
                return Err("本地缓存视频文件为空".into());
            }
            let norm_quality = match quality.trim().to_ascii_lowercase().as_str() {
                "small" => "small",
                "high" => "high",
                "max" => "max",
                _ => "balanced",
            };
            let preset_cfg = mp4_quality_preset(norm_quality);
            let safe_key = sanitize_slot_key(&cache_key);
            let cache_dir = store.root.join("xdl_cache");
            let _ = std::fs::create_dir_all(&cache_dir);
            let out_path = cache_dir.join(format!("{safe_key}_{norm_quality}.gif"));
            let meta_path = cache_dir.join(format!("{safe_key}_{norm_quality}.json"));

            // Instant persistent disk cache hit (< 0.5 ms) when revisiting an already-converted post/preset.
            if let Ok(gif_meta) = std::fs::metadata(&out_path)
                && gif_meta.is_file()
                && gif_meta.len() > 0
                && let Ok(raw_meta) = std::fs::read_to_string(&meta_path)
                && let Ok(cached_json) = serde_json::from_str::<serde_json::Value>(&raw_meta)
                && cached_json.get("mp4Bytes").and_then(|v| v.as_u64()) == Some(mp4_len)
                && let Some(w) = cached_json.get("width").and_then(|v| v.as_u64())
                && let Some(h) = cached_json.get("height").and_then(|v| v.as_u64())
                && let Some(fps) = cached_json.get("fps").and_then(|v| v.as_u64())
                && let Some(fc) = cached_json.get("frameCount").and_then(|v| v.as_u64())
            {
                let _ = touch_file_now(&out_path);
                let _ = touch_file_now(&meta_path);
                return serde_json::to_string(&serde_json::json!({
                    "status": "ok",
                    "quality": norm_quality,
                    "mp4Bytes": mp4_len,
                    "mp4Path": src_path.to_string_lossy().into_owned(),
                    "preset": {
                        "width": w,
                        "height": h,
                        "fps": fps,
                        "frameCount": fc,
                        "bytes": gif_meta.len(),
                        "path": out_path.to_string_lossy().into_owned(),
                    },
                }))
                .map_err(|e| e.to_string());
            }

            let (base_w, base_h, frames) = extract_mp4_frames_from_path(
                &src_path,
                preset_cfg.max_side,
                preset_cfg.max_frames,
                preset_cfg.target_fps,
            )?;
            let detail = convert::encode_animated_gif_with_options(
                &frames,
                base_w,
                base_h,
                preset_cfg.max_side,
                preset_cfg.max_frames,
                preset_cfg.target_fps,
                preset_cfg.colors,
                true,
            )?;
            let tmp_gif = cache_dir.join(format!(".tmp_{safe_key}_{norm_quality}_{}.gif", db::now_ms()));
            std::fs::write(&tmp_gif, &detail.bytes)
                .map_err(|e| format!("写入 GIF 缓存失败: {e}"))?;
            if std::fs::rename(&tmp_gif, &out_path).is_err() {
                let _ = std::fs::remove_file(&out_path);
                std::fs::rename(&tmp_gif, &out_path)
                    .map_err(|e| format!("保存 GIF 缓存失败: {e}"))?;
            }
            let sidecar = serde_json::json!({
                "mp4Bytes": mp4_len,
                "width": detail.width,
                "height": detail.height,
                "fps": detail.fps,
                "frameCount": detail.frame_count,
                "bytes": detail.bytes.len(),
            });
            if let Ok(sidecar_str) = serde_json::to_string(&sidecar) {
                let _ = std::fs::write(&meta_path, sidecar_str);
            }
            prune_slot_cache(&cache_dir, 96);

            serde_json::to_string(&serde_json::json!({
                "status": "ok",
                "quality": norm_quality,
                "mp4Bytes": mp4_len,
                "mp4Path": src_path.to_string_lossy().into_owned(),
                "preset": {
                    "width": detail.width,
                    "height": detail.height,
                    "fps": detail.fps,
                    "frameCount": detail.frame_count,
                    "bytes": detail.bytes.len(),
                    "path": out_path.to_string_lossy().into_owned(),
                },
            }))
            .map_err(|e| e.to_string())
        })
        .await
    }

    /// Converts an MP4 video/GIF (base64-encoded) into a single looping GIF for the requested
    /// quality preset (`"small"`, `"balanced"`, `"high"`, `"max"`), caches it under `<dataDir>/xdl_cache/`,
    /// and returns its exact dimensions, FPS, frame count, byte size, and local file path.
    pub async fn convert_mp4_gif_preset(
        cache_key: String,
        base64_data: String,
        quality: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let mut mp4_bytes = decode_base64_str(&base64_data)?;
            if mp4_bytes.is_empty() {
                return Err("下载的视频数据为空".into());
            }
            let patched_ctts = sanitize_mp4_for_android(&mut mp4_bytes);
            let norm_quality = match quality.trim().to_ascii_lowercase().as_str() {
                "small" => "small",
                "high" => "high",
                "max" => "max",
                _ => "balanced",
            };
            let preset_cfg = mp4_quality_preset(norm_quality);
            let safe_key = sanitize_slot_key(&cache_key);
            let cache_dir = store.root.join("xdl_cache");
            let _ = std::fs::create_dir_all(&cache_dir);

            let mp4_cache_path = cache_dir.join(format!("{safe_key}.mp4"));
            let need_write_mp4 = std::fs::metadata(&mp4_cache_path)
                .map(|m| m.len() != mp4_bytes.len() as u64)
                .unwrap_or(true);
            if need_write_mp4 {
                std::fs::write(&mp4_cache_path, &mp4_bytes)
                    .map_err(|e| format!("写入视频缓存失败: {e}"))?;
            }

            let (base_w, base_h, frames) = extract_mp4_frames_from_path(
                &mp4_cache_path,
                preset_cfg.max_side,
                preset_cfg.max_frames,
                preset_cfg.target_fps,
            )?;
            let detail = convert::encode_animated_gif_with_options(
                &frames,
                base_w,
                base_h,
                preset_cfg.max_side,
                preset_cfg.max_frames,
                preset_cfg.target_fps,
                preset_cfg.colors,
                true,
            )?;
            let out_path = cache_dir.join(format!("{safe_key}_{norm_quality}.gif"));
            std::fs::write(&out_path, &detail.bytes)
                .map_err(|e| format!("写入 GIF 缓存失败: {e}"))?;
            prune_slot_cache(&cache_dir, 40);

            serde_json::to_string(&serde_json::json!({
                "status": "ok",
                "quality": norm_quality,
                "mp4Bytes": mp4_bytes.len(),
                "mp4Path": mp4_cache_path.to_string_lossy().into_owned(),
                "mp4Sanitized": patched_ctts > 0,
                "preset": {
                    "width": detail.width,
                    "height": detail.height,
                    "fps": detail.fps,
                    "frameCount": detail.frame_count,
                    "bytes": detail.bytes.len(),
                    "path": out_path.to_string_lossy().into_owned(),
                },
            }))
            .map_err(|e| e.to_string())
        })
        .await
    }

    /// Instantly imports an already-generated cached GIF file into the media library.
    pub async fn import_cached_gif(
        filename: String,
        cached_path: String,
        target_category_id: String,
        target_category_name: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let gif_bytes = std::fs::read(cached_path.trim())
                .map_err(|e| format!("读取已转换的 GIF 缓存失败: {e}"))?;
            if gif_bytes.is_empty() {
                return Err("GIF 缓存文件为空".into());
            }
            let target_cat =
                resolve_commit_target(&store, &target_category_id, &target_category_name)?;
            let mut outcome = ImportOutcome::ok();
            if let Some((ref cid, ref cname)) = target_cat {
                outcome.category_id = Some(cid.clone());
                outcome.category_name = Some(cname.clone());
            }
            let base = sanitize_download_filename(&filename, "x_gif.gif");
            let gif_name = if let Some((stem, _)) = base.rsplit_once('.') {
                format!("{stem}.gif")
            } else {
                format!("{base}.gif")
            };
            ingest_batch_parallel(
                &store,
                vec![BatchMediaInput {
                    filename: gif_name,
                    bytes: gif_bytes,
                }],
                target_cat.as_ref().map(|(id, _)| id.as_str()),
                target_cat.is_some(),
                &mut outcome,
            )?;
            if outcome.imported > 0 || outcome.updated > 0 || target_cat.is_some() {
                notify_library_changed(&store);
            }
            Ok(outcome.to_json())
        })
        .await
    }

    /// Copies an already-generated cached file (e.g. converted GIF) into the Downloads/moemo
    /// directory and triggers Android MediaScanner.
    pub async fn save_cached_file(
        filename: String,
        cached_path: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let bytes = std::fs::read(cached_path.trim())
                .map_err(|e| format!("读取缓存文件失败: {e}"))?;
            if bytes.is_empty() {
                return Err("缓存文件为空".into());
            }
            save_bytes_to_downloads(&store, &filename, &bytes, "moemo_gif.gif")
        })
        .await
    }

    /// Converts an MP4 video/GIF (base64-encoded) into a looping GIF according to `quality`
    /// (`"small"`, `"balanced"`, `"high"`) and saves it to the Downloads/moemo directory.
    pub async fn save_mp4_as_gif_bytes(
        filename: String,
        base64_data: String,
        quality: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let mp4_bytes = decode_base64_str(&base64_data)?;
            if mp4_bytes.is_empty() {
                return Err("下载的视频数据为空".into());
            }
            let gif_bytes = convert_mp4_bytes_to_gif(&mp4_bytes, &quality)?;
            let base = sanitize_download_filename(&filename, "x_gif.gif");
            let gif_name = if let Some((stem, _)) = base.rsplit_once('.') {
                format!("{stem}.gif")
            } else {
                format!("{base}.gif")
            };
            save_bytes_to_downloads(&store, &gif_name, &gif_bytes, "x_gif.gif")
        })
        .await
    }

    /// Saves raw media bytes (base64-encoded, e.g. original photo, GIF, or MP4) to the device's
    /// Downloads/moemo directory and triggers MediaStore indexing on Android.
    pub async fn save_media_bytes(
        filename: String,
        base64_data: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let mut bytes = decode_base64_str(&base64_data)?;
            if bytes.is_empty() {
                return Err("下载的媒体数据为空".into());
            }
            if is_mp4_bytes(&bytes) {
                sanitize_mp4_for_android(&mut bytes);
            }
            save_bytes_to_downloads(&store, &filename, &bytes, "moemo_media.bin")
        })
        .await
    }

    /// Opens the platform share sheet (Android `ACTION_SEND` / `ACTION_SEND_MULTIPLE`) for local files.
    pub async fn share_files(paths: Vec<String>) -> Result<String, String> {
        run_blocking(move || {
            let cleaned: Vec<String> = paths
                .into_iter()
                .map(|p| p.trim().to_owned())
                .filter(|p| !p.is_empty())
                .collect();
            if cleaned.is_empty() {
                return Err("没有可分享的图片".into());
            }
            #[cfg(target_os = "android")]
            {
                let json = serde_json::to_string(&cleaned)
                    .map_err(|e| format!("serialize share paths: {e}"))?;
                crate::android::share_files(&json)
            }
            #[cfg(not(target_os = "android"))]
            {
                Ok(serde_json::json!({
                    "status": "unsupported",
                    "count": cleaned.len(),
                })
                .to_string())
            }
        })
        .await
    }

    /// Deletes one or more stickers by ID from SQLite and removes unreferenced media files.
    pub async fn delete_stickers(sticker_ids: Vec<String>) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let deleted = db::delete_stickers(&store, &sticker_ids)?;
            if deleted > 0 {
                notify_library_changed(&store);
            }
            Ok(serde_json::json!({ "deleted": deleted }).to_string())
        })
        .await
    }

    /// Moves one or more stickers to an existing category, newly created category, or Uncategorized.
    pub async fn move_stickers_to_category(
        sticker_ids: Vec<String>,
        target_category_id: String,
        target_category_name: String,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let (moved, category_id, category_name) = db::move_stickers_to_category(
                &store,
                &sticker_ids,
                &target_category_id,
                &target_category_name,
            )?;
            if moved > 0 || category_id.is_some() {
                notify_library_changed(&store);
            }
            Ok(serde_json::json!({
                "moved": moved,
                "categoryId": category_id,
                "categoryName": category_name,
            })
            .to_string())
        })
        .await
    }

    /// Marks or unmarks one or more stickers as favorites without affecting their category.
    pub async fn set_favorites(
        sticker_ids: Vec<String>,
        favorite: bool,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        run_blocking(move || {
            let updated = db::set_favorites(&store, &sticker_ids, favorite)?;
            if updated > 0 {
                notify_library_changed(&store);
            }
            Ok(serde_json::json!({ "updated": updated }).to_string())
        })
        .await
    }

    /// Records a sticker fill usage in the Recent list (max 30, evicting oldest).
    /// When `notify` is `false` (e.g., while the floating overlay is open), writes to SQLite
    /// without bumping `library_rev` so the UI doesn't jump mid-session until `flush_library_changed`.
    pub async fn record_recent_usage(
        sticker_id: String,
        notify: Option<bool>,
    ) -> Result<String, String> {
        let store = library_store()?.clone();
        let should_notify = notify.unwrap_or(true);
        run_blocking(move || {
            let recent_ids = db::record_recent_usage(&store, &sticker_id, 30)?;
            if should_notify {
                notify_library_changed(&store);
            }
            Ok(serde_json::json!({ "recentIds": recent_ids }).to_string())
        })
        .await
    }

    /// Bumps the library revision so all surfaces reload deferred updates (e.g. Recent usage after overlay closes).
    pub async fn flush_library_changed() -> Result<bool, String> {
        let store = library_store()?.clone();
        notify_library_changed(&store);
        Ok(true)
    }
}

fn save_bytes_to_downloads(
    store: &LibraryStore,
    filename: &str,
    bytes: &[u8],
    fallback: &str,
) -> Result<String, String> {
    let safe_name = sanitize_download_filename(filename, fallback);
    let dir = resolve_downloads_dir(store)?;
    std::fs::create_dir_all(&dir).map_err(|e| format!("无法创建下载目录: {e}"))?;
    let target = unique_file_path(&dir, &safe_name);
    std::fs::write(&target, bytes).map_err(|e| format!("保存文件失败: {e}"))?;
    let path_str = target.to_string_lossy().into_owned();
    #[cfg(target_os = "android")]
    {
        crate::android::scan_media_paths(std::slice::from_ref(&path_str));
    }
    serde_json::to_string(&serde_json::json!({
        "status": "saved",
        "path": path_str,
        "filename": target
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or(safe_name),
    }))
    .map_err(|e| e.to_string())
}

fn download_remote_url_to_file(url: &str, dest_path: &Path) -> Result<u64, String> {
    let trimmed = url.trim();
    if !trimmed.starts_with("https://") && !trimmed.starts_with("http://") {
        return Err("不支持的媒体下载协议".into());
    }
    if let Some(parent) = dest_path.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("创建临时下载目录失败: {e}"))?;
    }
    #[cfg(target_os = "android")]
    {
        crate::android::download_url_to_file(trimmed, &dest_path.to_string_lossy())
    }
    #[cfg(not(target_os = "android"))]
    {
        let curl_bin = if cfg!(windows) { "curl.exe" } else { "curl" };
        let status = std::process::Command::new(curl_bin)
            .args([
                "-fsSL",
                "--connect-timeout",
                "15",
                "--max-time",
                "60",
                "-A",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
                "-o",
                &dest_path.to_string_lossy(),
                trimmed,
            ])
            .status()
            .map_err(|e| format!("启动原生下载失败: {e}"))?;
        if !status.success() {
            let _ = std::fs::remove_file(dest_path);
            return Err("原生下载媒体失败".into());
        }
        let len = std::fs::metadata(dest_path)
            .map(|m| m.len())
            .unwrap_or(0);
        if len == 0 {
            let _ = std::fs::remove_file(dest_path);
            return Err("下载的媒体数据为空".into());
        }
        Ok(len)
    }
}

fn download_remote_url_bytes(url: &str) -> Result<Vec<u8>, String> {
    static DL_SEQ: AtomicU64 = AtomicU64::new(1);
    let seq = DL_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = std::env::temp_dir().join(format!("moemo_dl_{}_{}.bin", db::now_ms(), seq));
    let dl_res = download_remote_url_to_file(url, &tmp_path);
    if let Err(e) = dl_res {
        let _ = std::fs::remove_file(&tmp_path);
        return Err(e);
    }
    let read_res = std::fs::read(&tmp_path).map_err(|e| format!("读取下载媒体失败: {e}"));
    let _ = std::fs::remove_file(&tmp_path);
    let bytes = read_res?;
    if bytes.is_empty() {
        return Err("下载的媒体数据为空".into());
    }
    Ok(bytes)
}

fn decode_base64_str(input: &str) -> Result<Vec<u8>, String> {
    let mut out = Vec::with_capacity(input.len() * 3 / 4);
    let mut buf: u32 = 0;
    let mut bits: u8 = 0;
    for b in input.bytes() {
        let val = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' | b'-' => 62,
            b'/' | b'_' => 63,
            b'=' | b'\r' | b'\n' | b' ' | b'\t' => continue,
            _ => return Err("Base64 媒体数据格式无效".into()),
        };
        buf = (buf << 6) | u32::from(val);
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(((buf >> bits) & 0xFF) as u8);
        }
    }
    Ok(out)
}

fn sanitize_download_filename(raw: &str, fallback: &str) -> String {
    let base = raw.rsplit(['/', '\\']).next().unwrap_or(raw).trim();
    let cleaned: String = base
        .chars()
        .map(|c| match c {
            '<' | '>' | ':' | '"' | '/' | '\\' | '|' | '?' | '*' => '_',
            c if c.is_control() => '_',
            _ => c,
        })
        .take(96)
        .collect();
    let trimmed = cleaned.trim_matches(['.', ' ']);
    if trimmed.is_empty() {
        fallback.to_owned()
    } else {
        trimmed.to_owned()
    }
}

fn resolve_downloads_dir(store: &LibraryStore) -> Result<PathBuf, String> {
    #[cfg(target_os = "android")]
    {
        let public_dl = PathBuf::from("/storage/emulated/0/Download/moemo");
        if std::fs::create_dir_all(&public_dl).is_ok() {
            return Ok(public_dl);
        }
        Ok(store.media_root().join("downloads"))
    }
    #[cfg(not(target_os = "android"))]
    {
        let home = std::env::var_os("USERPROFILE")
            .or_else(|| std::env::var_os("HOME"))
            .map(PathBuf::from);
        if let Some(h) = home {
            let dl = h.join("Downloads").join("moemo");
            if std::fs::create_dir_all(&dl).is_ok() {
                return Ok(dl);
            }
        }
        Ok(store.media_root().join("downloads"))
    }
}

fn unique_file_path(dir: &Path, filename: &str) -> PathBuf {
    let candidate = dir.join(filename);
    if !candidate.exists() {
        return candidate;
    }
    let (stem, ext) = match filename.rsplit_once('.') {
        Some((s, e)) if !s.is_empty() => (s, format!(".{e}")),
        _ => (filename, String::new()),
    };
    for i in 1..1000 {
        let next = dir.join(format!("{stem}_{i}{ext}"));
        if !next.exists() {
            return next;
        }
    }
    dir.join(format!("{stem}_{}{ext}", db::now_ms()))
}

fn is_mp4_bytes(data: &[u8]) -> bool {
    data.len() >= 12 && &data[4..8] == b"ftyp"
}

/// Patches non-standard ISO BMFF `ctts` FullBox headers in-place for Android `MPEG4Extractor`.
///
/// X/Twitter's `Twitter-vork muxer` (used for `tweet_video` animated GIFs and some videos) writes
/// `version = 0, flags = 0x000001` into the `ctts` (Composition Time to Sample) FullBox header
/// instead of `flags = 0x000000` required by ISO/IEC 14496-12. Android's Stagefright
/// `MPEG4Extractor` strictly rejects non-zero `ctts` flags (`ERROR_MALFORMED`), aborting track
/// parsing (`ntrk = 0`) and breaking both `MediaPlayer` playback and `MediaMetadataRetriever`
/// frame extraction. Zeroing those 3 flag bytes restores full compatibility without re-encoding.
fn sanitize_mp4_for_android(data: &mut [u8]) -> usize {
    fn walk_boxes(data: &mut [u8], start: usize, end: usize, depth: u8) -> usize {
        if depth > 16 {
            return 0;
        }
        let mut patched = 0usize;
        let mut pos = start;
        while pos + 8 <= end {
            let raw_size = u32::from_be_bytes([
                data[pos],
                data[pos + 1],
                data[pos + 2],
                data[pos + 3],
            ]) as usize;
            let btype = [data[pos + 4], data[pos + 5], data[pos + 6], data[pos + 7]];
            let (box_size, header_len) = if raw_size == 1 {
                if pos + 16 > end {
                    break;
                }
                let large = u64::from_be_bytes([
                    data[pos + 8],
                    data[pos + 9],
                    data[pos + 10],
                    data[pos + 11],
                    data[pos + 12],
                    data[pos + 13],
                    data[pos + 14],
                    data[pos + 15],
                ]);
                let Ok(sz) = usize::try_from(large) else {
                    break;
                };
                (sz, 16usize)
            } else if raw_size == 0 {
                (end - pos, 8usize)
            } else {
                (raw_size, 8usize)
            };

            if box_size < header_len || pos + box_size > end {
                break;
            }
            let payload_start = pos + header_len;
            let box_end = pos + box_size;

            if &btype == b"ctts" && payload_start + 4 <= box_end {
                let flags_slice = &mut data[payload_start + 1..payload_start + 4];
                if flags_slice != [0, 0, 0] {
                    flags_slice.copy_from_slice(&[0, 0, 0]);
                    patched += 1;
                }
            } else if matches!(
                &btype,
                b"moov" | b"trak" | b"mdia" | b"minf" | b"stbl" | b"edts" | b"dinf" | b"mvex" | b"moof" | b"traf"
            ) {
                patched += walk_boxes(data, payload_start, box_end, depth + 1);
            }

            pos = box_end;
        }
        patched
    }

    if !is_mp4_bytes(data) {
        return 0;
    }
    let len = data.len();
    walk_boxes(data, 0, len, 0)
}

#[derive(Clone, Copy)]
struct GifNomPreset {
    max_side: u32,
    max_frames: usize,
    target_fps: u32,
    colors: usize,
}

/// GifNom-compatible GIF quality presets (`small`, `balanced`, `high`, `max`).
fn mp4_quality_preset(quality: &str) -> GifNomPreset {
    match quality.trim().to_ascii_lowercase().as_str() {
        "small" => GifNomPreset {
            max_side: 240,
            max_frames: 300,
            target_fps: 7,
            colors: 48,
        },
        "high" => GifNomPreset {
            max_side: 640,
            max_frames: 300,
            target_fps: 15,
            colors: 256,
        },
        "max" => GifNomPreset {
            max_side: 0,
            max_frames: 600,
            target_fps: 0,
            colors: 256,
        },
        _ => GifNomPreset {
            max_side: 320,
            max_frames: 300,
            target_fps: 10,
            colors: 128,
        },
    }
}

fn extract_mp4_frames_once(mp4_bytes: &[u8]) -> Result<(u32, u32, Vec<convert::AnimFrame>), String> {
    extract_mp4_frames_with_limits(mp4_bytes, 640, 300, 15)
}

pub fn extract_mp4_frames_from_path(
    mp4_path: &Path,
    max_side: u32,
    max_frames: usize,
    target_fps: u32,
) -> Result<(u32, u32, Vec<convert::AnimFrame>), String> {
    #[cfg(target_os = "android")]
    {
        static TMP_SEQ: AtomicU64 = AtomicU64::new(1);
        let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let frames_dir = std::env::temp_dir().join(format!("moemo_frames_{}_{}", db::now_ms(), seq));
        std::fs::create_dir_all(&frames_dir).map_err(|e| format!("无法创建临时帧目录: {e}"))?;

        let result = (|| -> Result<(u32, u32, Vec<convert::AnimFrame>), String> {
            let meta_json = crate::android::extract_video_frames(
                &mp4_path.to_string_lossy(),
                &frames_dir.to_string_lossy(),
                max_side as i32,
                max_frames as i32,
                target_fps as i32,
            )?;
            let parsed: serde_json::Value =
                serde_json::from_str(&meta_json).unwrap_or_default();
            let avg_delay = parsed
                .get("frameDelayMs")
                .and_then(|v| v.as_u64())
                .map(|v| v as u32)
                .unwrap_or_else(|| {
                    if target_fps > 0 {
                        (1000 / target_fps).max(20)
                    } else {
                        40
                    }
                });
            let per_frame: Vec<u32> = parsed
                .get("delaysMs")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|v| v.as_u64().map(|n| n as u32))
                        .collect()
                })
                .unwrap_or_default();

            if parsed.get("format").and_then(|v| v.as_str()) == Some("rgba") {
                let width = parsed.get("width").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
                let height = parsed.get("height").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
                let chunk_paths: Vec<PathBuf> = parsed
                    .get("rgbaChunks")
                    .and_then(|v| v.as_array())
                    .map(|arr| {
                        arr.iter()
                            .filter_map(|v| v.as_str().map(|name| frames_dir.join(name)))
                            .collect()
                    })
                    .unwrap_or_default();
                return convert::decode_rgba_chunk_files(
                    &chunk_paths,
                    width,
                    height,
                    &per_frame,
                    avg_delay,
                );
            }

            let mut frame_paths: Vec<PathBuf> = std::fs::read_dir(&frames_dir)
                .map_err(|e| format!("读取提取帧目录失败: {e}"))?
                .filter_map(|e| e.ok().map(|e| e.path()))
                .filter(|p| p.extension().and_then(|s| s.to_str()) == Some("png"))
                .collect();
            frame_paths.sort();
            convert::decode_png_frame_files_with_delays(&frame_paths, &per_frame, avg_delay)
        })();

        let _ = std::fs::remove_dir_all(&frames_dir);
        result
    }

    #[cfg(not(target_os = "android"))]
    {
        let eff_fps = if target_fps == 0 { 24 } else { target_fps };
        let delay_ms = (1000 / eff_fps.max(1)).max(20);
        let vf = if max_side == 0 {
            format!("fps={eff_fps}")
        } else {
            format!(
                "fps={eff_fps},scale='min({max_side},iw)':'min({max_side},ih)':force_original_aspect_ratio=decrease"
            )
        };

        // Fast path: stream raw uncompressed PAM RGBA frames directly over stdout pipe
        // (zero temporary directory, zero PNG zlib compression in ffmpeg, zero PNG decode in Rust).
        let mut child = std::process::Command::new("ffmpeg")
            .args([
                "-hide_banner",
                "-loglevel",
                "error",
                "-threads",
                "0",
                "-i",
                &mp4_path.to_string_lossy(),
                "-vf",
                &vf,
                "-frames:v",
                &max_frames.to_string(),
                "-f",
                "image2pipe",
                "-c:v",
                "pam",
                "-pix_fmt",
                "rgba",
                "pipe:1",
            ])
            .stdout(std::process::Stdio::piped())
            .stderr(std::process::Stdio::null())
            .spawn()
            .map_err(|_| {
                "桌面端转换 MP4 为 GIF 需要安装 ffmpeg（可直接保存原 MP4 文件）".to_owned()
            })?;

        let stream_res = if let Some(stdout) = child.stdout.take() {
            let reader = std::io::BufReader::with_capacity(512 * 1024, stdout);
            convert::decode_pam_rgba_stream(reader, delay_ms)
        } else {
            Err("无法打开 ffmpeg 输出流".into())
        };
        let status_ok = child.wait().map(|s| s.success()).unwrap_or(false);
        if let Ok(decoded) = stream_res
            && status_ok
        {
            return Ok(decoded);
        }

        // Fallback to disk PNG frames if `pam` muxer is unavailable in a custom stripped ffmpeg build.
        static TMP_SEQ: AtomicU64 = AtomicU64::new(1);
        let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let frames_dir = std::env::temp_dir().join(format!("moemo_frames_{}_{}", db::now_ms(), seq));
        std::fs::create_dir_all(&frames_dir).map_err(|e| format!("无法创建临时帧目录: {e}"))?;
        let out_pattern = frames_dir.join("frame_%04d.png");
        let fallback_res = (|| -> Result<(u32, u32, Vec<convert::AnimFrame>), String> {
            let output = std::process::Command::new("ffmpeg")
                .args([
                    "-y",
                    "-i",
                    &mp4_path.to_string_lossy(),
                    "-vf",
                    &vf,
                    "-frames:v",
                    &max_frames.to_string(),
                    &out_pattern.to_string_lossy(),
                ])
                .output()
                .map_err(|_| {
                    "桌面端转换 MP4 为 GIF 需要安装 ffmpeg（可直接保存原 MP4 文件）".to_owned()
                })?;
            if !output.status.success() {
                return Err("ffmpeg 提取视频帧失败，请尝试保存原 MP4 文件".into());
            }
            let mut frame_paths: Vec<PathBuf> = std::fs::read_dir(&frames_dir)
                .map_err(|e| format!("读取提取帧目录失败: {e}"))?
                .filter_map(|e| e.ok().map(|e| e.path()))
                .filter(|p| p.extension().and_then(|s| s.to_str()) == Some("png"))
                .collect();
            frame_paths.sort();
            convert::decode_png_frame_files_with_delays(&frame_paths, &[], delay_ms)
        })();
        let _ = std::fs::remove_dir_all(&frames_dir);
        fallback_res
    }
}

fn extract_mp4_frames_with_limits(
    mp4_bytes: &[u8],
    max_side: u32,
    max_frames: usize,
    target_fps: u32,
) -> Result<(u32, u32, Vec<convert::AnimFrame>), String> {
    static TMP_MP4_SEQ: AtomicU64 = AtomicU64::new(1);
    let seq = TMP_MP4_SEQ.fetch_add(1, Ordering::Relaxed);
    let mp4_path = std::env::temp_dir().join(format!("moemo_in_{}_{}.mp4", db::now_ms(), seq));
    let mut sanitized = mp4_bytes.to_vec();
    sanitize_mp4_for_android(&mut sanitized);
    std::fs::write(&mp4_path, &sanitized).map_err(|e| format!("无法写入临时视频文件: {e}"))?;
    let res = extract_mp4_frames_from_path(&mp4_path, max_side, max_frames, target_fps);
    let _ = std::fs::remove_file(&mp4_path);
    res
}

fn convert_mp4_bytes_to_gif(mp4_bytes: &[u8], quality: &str) -> Result<Vec<u8>, String> {
    let preset_cfg = mp4_quality_preset(quality);
    let (base_w, base_h, frames) = extract_mp4_frames_with_limits(
        mp4_bytes,
        preset_cfg.max_side,
        preset_cfg.max_frames,
        preset_cfg.target_fps,
    )?;
    Ok(convert::encode_animated_gif_with_options(
        &frames,
        base_w,
        base_h,
        preset_cfg.max_side,
        preset_cfg.max_frames,
        preset_cfg.target_fps,
        preset_cfg.colors,
        true,
    )?
    .bytes)
}

#[cfg(test)]
mod mp4_sanitize_tests {
    use super::*;

    fn box_bytes(fourcc: &[u8; 4], payload: &[u8]) -> Vec<u8> {
        let len = (8 + payload.len()) as u32;
        let mut out = Vec::with_capacity(len as usize);
        out.extend_from_slice(&len.to_be_bytes());
        out.extend_from_slice(fourcc);
        out.extend_from_slice(payload);
        out
    }

    #[test]
    fn zeroes_twitter_vork_nonzero_ctts_flags_without_touching_other_boxes() {
        let ftyp = box_bytes(b"ftyp", b"iso5\x00\x00\x02\x00iso6mp41");
        let tkhd = box_bytes(b"tkhd", &[0, 0, 0, 3, 1, 2, 3, 4]);
        let ctts = box_bytes(b"ctts", &[0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0, 8]);
        let stbl = box_bytes(b"stbl", &ctts);
        let minf = box_bytes(b"minf", &stbl);
        let mdia = box_bytes(b"mdia", &minf);
        let mut trak_payload = Vec::new();
        trak_payload.extend_from_slice(&tkhd);
        trak_payload.extend_from_slice(&mdia);
        let trak = box_bytes(b"trak", &trak_payload);
        let moov = box_bytes(b"moov", &trak);
        // mdat contains literal "ctts\x00\x00\x00\x01" which must NOT be touched
        let mdat = box_bytes(b"mdat", b"\x00\x00\x00\x10ctts\x00\x00\x00\x01\x00\x00\x00\x00");

        let mut mp4 = Vec::new();
        mp4.extend_from_slice(&ftyp);
        mp4.extend_from_slice(&moov);
        let mdat_offset = mp4.len();
        mp4.extend_from_slice(&mdat);

        assert_eq!(sanitize_mp4_for_android(&mut mp4), 1);
        // Second pass is idempotent
        assert_eq!(sanitize_mp4_for_android(&mut mp4), 0);
        // mdat payload remained byte-identical
        assert_eq!(&mp4[mdat_offset..], mdat.as_slice());
        // tkhd flags=3 remained untouched
        let tkhd_pos = mp4.windows(4).position(|w| w == b"tkhd").unwrap();
        assert_eq!(&mp4[tkhd_pos + 4..tkhd_pos + 8], &[0, 0, 0, 3]);
        // ctts flags zeroed to 0
        let ctts_pos = mp4.windows(4).position(|w| w == b"ctts").unwrap();
        assert_eq!(&mp4[ctts_pos + 4..ctts_pos + 8], &[0, 0, 0, 0]);
    }
}
