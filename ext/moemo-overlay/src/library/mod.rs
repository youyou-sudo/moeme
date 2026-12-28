//! `MediaLibrary` native module exported through `moemo-overlay` for importing images, folders,
//! and password-protected archives (`.zip`, `.7z`, `.rar`), converting to 4-tier WebP + companion GIF.

pub mod archive;
pub mod avif;
pub mod convert;
pub mod db;
pub mod webm;

use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    sync::{
        Mutex, OnceLock,
        atomic::{AtomicU64, Ordering},
    },
};

use nsh_core::prelude::*;

use archive::{ArchiveOutcome, archive_category_name, detect_archive_format, extract_archive_images};
use convert::{BatchMediaInput, has_supported_media_extension, ingest_batch_parallel};
use db::{
    ImportOutcome, LibraryStore, find_or_create_category, library_store, load_snapshot,
};

struct PendingArchive {
    path: PathBuf,
    archive_name: String,
}

fn pending_archives() -> &'static Mutex<HashMap<String, PendingArchive>> {
    static MAP: OnceLock<Mutex<HashMap<String, PendingArchive>>> = OnceLock::new();
    MAP.get_or_init(|| Mutex::new(HashMap::new()))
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

fn import_folder_path(store: &LibraryStore, folder: &Path) -> Result<ImportOutcome, String> {
    let cat_raw_name = folder_category_name(folder);
    let (cat_id, cat_name) = find_or_create_category(store, &cat_raw_name)?;
    let files = collect_folder_media_files(folder);
    let mut outcome = ImportOutcome::ok();
    outcome.category_id = Some(cat_id.clone());
    outcome.category_name = Some(cat_name);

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
    ingest_batch_parallel(store, batch, Some(&cat_id), true, &mut outcome)?;
    notify_library_changed(store);
    Ok(outcome)
}

fn commit_extracted_archive(
    store: &LibraryStore,
    archive_name: &str,
    files: Vec<archive::ExtractedMedia>,
    warnings: Vec<String>,
) -> Result<ImportOutcome, String> {
    let (cat_id, cat_name) = find_or_create_category(store, archive_name)?;
    let mut outcome = ImportOutcome::ok();
    outcome.category_id = Some(cat_id.clone());
    outcome.category_name = Some(cat_name);
    outcome.errors.extend(warnings);

    let batch: Vec<BatchMediaInput> = files
        .into_iter()
        .map(|item| BatchMediaInput {
            filename: item.name,
            bytes: item.bytes,
        })
        .collect();
    ingest_batch_parallel(store, batch, Some(&cat_id), true, &mut outcome)?;
    notify_library_changed(store);
    Ok(outcome)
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

    /// Opens the multi-file picker (`png`, `jpg`, `jpeg`, `jpge`, `gif`, `webm`, `webp`, `avif`)
    /// and imports all picked files into Uncategorized (`category_id = NULL`).
    pub async fn import_images() -> Result<String, String> {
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
            let mut outcome = ImportOutcome::ok();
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
            ingest_batch_parallel(&store, batch, None, false, &mut outcome)?;
            cleanup_android_picked(&picked);
            if outcome.imported > 0 || outcome.updated > 0 {
                notify_library_changed(&store);
            }
            Ok(outcome.to_json())
        })
        .await
    }

    /// Opens the system folder picker, reads the folder's name, finds or creates a category with
    /// that name, and batch-imports all supported images inside the folder into that category.
    pub async fn import_folder() -> Result<String, String> {
        let Some(folder) = file_dialog()
            .open_folder()
            .await
            .map_err(|e| format!("无法打开文件夹选择器: {e}"))?
        else {
            return Ok(ImportOutcome::cancelled().to_json());
        };

        let store = library_store()?.clone();
        run_blocking(move || {
            let outcome = import_folder_path(&store, &folder)?;
            cleanup_android_picked(std::slice::from_ref(&folder));
            Ok(outcome.to_json())
        })
        .await
    }

    /// Opens the archive picker (`.zip`, `.7z`, `.rar`).
    /// - If unencrypted: extracts and imports immediately into a category named after the archive.
    /// - If encrypted: returns `{ status: "password_required", pendingId, archiveName }` so the UI
    ///   can prompt for a password without re-picking the file.
    pub async fn pick_and_import_archive() -> Result<String, String> {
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
                    let out = commit_extracted_archive(&store, &archive_name, files, warnings);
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

    /// Decrypts and imports a previously picked password-protected archive (`pendingId`).
    /// Keeps `pendingId` alive on `"wrong_password"` so the user can retry immediately.
    pub async fn import_pending_archive(
        pending_id: String,
        password: String,
    ) -> Result<String, String> {
        let (path, archive_name) = {
            let map = pending_archives().lock().map_err(|e| e.to_string())?;
            let Some(entry) = map.get(&pending_id) else {
                return Err("待解压的压缩包会话已过期，请重新选择压缩包".into());
            };
            (entry.path.clone(), entry.archive_name.clone())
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
                let res = commit_extracted_archive(&store, &archive_name, files, warnings);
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
                    let out = import_folder_path(&store, &single)?;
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
                            let out = commit_extracted_archive(&store, &arch_name, files, warnings)?;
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
}
