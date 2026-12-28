//! SQLite database and content-addressed media directories for imported stickers and categories.

use std::{
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex, OnceLock,
        atomic::{AtomicU64, Ordering},
    },
    time::{SystemTime, UNIX_EPOCH},
};

use rusqlite::{Connection, OptionalExtension, params};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

const SCHEMA_VERSION: i64 = 3;

const SCHEMA: &str = r#"
CREATE TABLE IF NOT EXISTS categories (
    id          TEXT PRIMARY KEY NOT NULL,
    name        TEXT NOT NULL UNIQUE,
    sort_order  INTEGER NOT NULL DEFAULT 0,
    created_at  INTEGER NOT NULL,
    updated_at  INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS stickers (
    id                 TEXT PRIMARY KEY NOT NULL,
    title              TEXT NOT NULL,
    original_filename  TEXT NOT NULL DEFAULT '',
    original_key       TEXT NOT NULL,
    gif_key            TEXT,
    webp_l_key         TEXT NOT NULL,
    webp_m_key         TEXT NOT NULL,
    webp_s_key         TEXT NOT NULL,
    webp_xs_key        TEXT NOT NULL,
    anim_m_key         TEXT,
    anim_xs_key        TEXT,
    mime_type          TEXT NOT NULL,
    file_ext           TEXT NOT NULL,
    file_size          INTEGER NOT NULL,
    width              INTEGER NOT NULL,
    height             INTEGER NOT NULL,
    is_animated        INTEGER NOT NULL DEFAULT 0,
    frame_count        INTEGER NOT NULL DEFAULT 1,
    duration_ms        INTEGER NOT NULL DEFAULT 0,
    sha256             TEXT NOT NULL UNIQUE,
    category_id        TEXT REFERENCES categories(id) ON DELETE SET NULL,
    is_favorite        INTEGER NOT NULL DEFAULT 0,
    created_at         INTEGER NOT NULL,
    updated_at         INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_stickers_created ON stickers(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_stickers_category ON stickers(category_id, created_at DESC);
"#;

pub const MEDIA_DIRS: &[&str] = &[
    "originals",
    "gifs",
    "webp_l",
    "webp_m",
    "webp_s",
    "webp_xs",
    "anim_m",
    "anim_xs",
    "tmp",
];

pub struct LibraryStore {
    pub root: PathBuf,
    pub conn: Mutex<Connection>,
    pub revision: AtomicU64,
}

impl LibraryStore {
    pub fn open(root: impl Into<PathBuf>) -> Result<Arc<Self>, String> {
        let root = root.into();
        let media_root = root.join("media");
        for sub in MEDIA_DIRS {
            std::fs::create_dir_all(media_root.join(sub))
                .map_err(|e| format!("cannot create media dir {sub}: {e}"))?;
        }
        let db_path = root.join("moemo_library.db");
        let conn = Connection::open(&db_path)
            .map_err(|e| format!("cannot open {}: {e}", db_path.display()))?;
        let _ = conn.query_row("PRAGMA journal_mode=WAL", [], |_| Ok(()));
        conn.execute_batch("PRAGMA synchronous=NORMAL; PRAGMA foreign_keys=ON;")
            .map_err(|e| format!("library pragmas: {e}"))?;
        migrate(&conn)?;
        repair_animated_webp_loop_counts(&media_root, &conn);
        let store = Arc::new(Self {
            root,
            conn: Mutex::new(conn),
            revision: AtomicU64::new(1),
        });
        spawn_animated_tier_backfill(Arc::clone(&store));
        Ok(store)
    }

    pub fn media_root(&self) -> PathBuf {
        self.root.join("media")
    }

    pub fn bump(&self) -> u64 {
        self.revision.fetch_add(1, Ordering::SeqCst) + 1
    }
}

fn repair_animated_webp_loop_counts(media_root: &Path, conn: &Connection) {
    let Ok(mut stmt) = conn.prepare("SELECT webp_l_key FROM stickers WHERE is_animated = 1") else {
        return;
    };
    let Ok(rows) = stmt.query_map([], |row| row.get::<_, String>(0)) else {
        return;
    };
    for rel in rows.flatten() {
        let path = media_root.join(&rel);
        let Ok(bytes) = std::fs::read(&path) else {
            continue;
        };
        if let Some(Some(patched)) = super::convert::ensure_webp_infinite_loop(&bytes) {
            let tmp = media_root
                .join("tmp")
                .join(format!("repair_{}.tmp", std::process::id()));
            if std::fs::write(&tmp, &patched).is_ok() {
                let _ = std::fs::rename(&tmp, &path).or_else(|_| {
                    let r = std::fs::copy(&tmp, &path).map(|_| ());
                    let _ = std::fs::remove_file(&tmp);
                    r
                });
            }
        }
    }
}

fn spawn_animated_tier_backfill(store: Arc<LibraryStore>) {
    let pending: Vec<(String, String, String)> = {
        let Ok(conn) = store.conn.lock() else {
            return;
        };
        let Ok(mut stmt) = conn.prepare(
            "SELECT id, sha256, webp_l_key FROM stickers
             WHERE is_animated = 1 AND (anim_m_key IS NULL OR anim_xs_key IS NULL)
             ORDER BY created_at DESC",
        ) else {
            return;
        };
        let Ok(rows) = stmt.query_map([], |row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, String>(1)?,
                row.get::<_, String>(2)?,
            ))
        }) else {
            return;
        };
        rows.flatten().collect()
    };
    if pending.is_empty() {
        return;
    }
    let _ = std::thread::Builder::new()
        .name("moemo-anim-backfill".into())
        .spawn(move || {
            let media_root = store.media_root();
            let mut batch: Vec<(String, String, String)> = Vec::with_capacity(16);
            for (id, sha, webp_l_rel) in pending {
                let path = media_root.join(&webp_l_rel);
                let Ok(bytes) = std::fs::read(&path) else {
                    continue;
                };
                if let Ok((anim_m_rel, anim_xs_rel)) =
                    super::convert::generate_animated_grid_tiers(&store, &sha, &bytes, true)
                {
                    batch.push((id, anim_m_rel, anim_xs_rel));
                }
                if batch.len() >= 16 {
                    commit_animated_tier_batch(&store, &batch);
                    batch.clear();
                }
            }
            if !batch.is_empty() {
                commit_animated_tier_batch(&store, &batch);
            }
        });
}

fn commit_animated_tier_batch(store: &LibraryStore, batch: &[(String, String, String)]) {
    let updated = {
        let Ok(mut conn) = store.conn.lock() else {
            return;
        };
        let Ok(tx) = conn.transaction() else {
            return;
        };
        let mut count = 0usize;
        if let Ok(mut stmt) =
            tx.prepare("UPDATE stickers SET anim_m_key = ?1, anim_xs_key = ?2 WHERE id = ?3")
        {
            for (id, anim_m, anim_xs) in batch {
                if stmt.execute(params![anim_m, anim_xs, id]).is_ok() {
                    count += 1;
                }
            }
        }
        if tx.commit().is_ok() { count } else { 0 }
    };
    if updated > 0 {
        super::notify_library_changed(store);
    }
}

fn migrate(conn: &Connection) -> Result<(), String> {
    let version: i64 = conn
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .map_err(|e| format!("user_version: {e}"))?;
    if version < 1 {
        conn.execute_batch(SCHEMA)
            .map_err(|e| format!("library schema: {e}"))?;
    }
    if version < 2 {
        let _ = conn.execute("ALTER TABLE stickers ADD COLUMN anim_m_key TEXT", []);
        let _ = conn.execute("ALTER TABLE stickers ADD COLUMN anim_xs_key TEXT", []);
    }
    if version < 3 {
        // Force re-encoding animated grid tiers with Skia-aligned <=10ms -> 100ms frame timing.
        let _ = conn.execute(
            "UPDATE stickers SET anim_m_key = NULL, anim_xs_key = NULL WHERE is_animated = 1",
            [],
        );
    }
    if version < SCHEMA_VERSION {
        conn.pragma_update(None, "user_version", SCHEMA_VERSION)
            .map_err(|e| format!("user_version update: {e}"))?;
    }
    Ok(())
}

pub fn default_library_root() -> PathBuf {
    if let Some(dir) = std::env::var_os("MOEMO_DATA_DIR").filter(|v| !v.is_empty()) {
        return PathBuf::from(dir);
    }
    if let Some(dir) = nsh_core::prelude::data_dir() {
        return dir;
    }
    #[cfg(target_os = "windows")]
    {
        if let Some(base) =
            std::env::var_os("LOCALAPPDATA").or_else(|| std::env::var_os("APPDATA"))
        {
            return PathBuf::from(base).join("app.moemo");
        }
    }
    std::env::temp_dir().join("app.moemo")
}

pub fn library_store() -> Result<&'static Arc<LibraryStore>, String> {
    static STORE: OnceLock<Result<Arc<LibraryStore>, String>> = OnceLock::new();
    match STORE.get_or_init(|| LibraryStore::open(default_library_root())) {
        Ok(s) => Ok(s),
        Err(e) => Err(e.clone()),
    }
}

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let mut out = String::with_capacity(64);
    for b in digest {
        use std::fmt::Write as _;
        let _ = write!(out, "{b:02x}");
    }
    out
}

pub fn content_rel_path(folder: &str, sha: &str, ext: &str) -> String {
    let prefix = if sha.len() >= 2 { &sha[..2] } else { "00" };
    format!("{folder}/{prefix}/{sha}.{ext}")
}

pub fn write_media_atomic(store: &LibraryStore, rel: &str, bytes: &[u8]) -> Result<(), String> {
    let dest = store.media_root().join(rel);
    if dest.exists() {
        return Ok(());
    }
    if let Some(parent) = dest.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
    }
    static TMP_SEQ: AtomicU64 = AtomicU64::new(0);
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let fname = dest
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "media".into());
    let tmp = store
        .media_root()
        .join("tmp")
        .join(format!("{fname}.{}.{seq}.tmp", std::process::id()));
    std::fs::write(&tmp, bytes).map_err(|e| format!("{}: {e}", tmp.display()))?;
    std::fs::rename(&tmp, &dest).or_else(|_| {
        let copy_res = std::fs::copy(&tmp, &dest).map(|_| ());
        let _ = std::fs::remove_file(&tmp);
        copy_res.map_err(|e| format!("{}: {e}", dest.display()))
    })
}

pub fn abs_media_path(media_root: &Path, rel: &str) -> String {
    media_root.join(rel).to_string_lossy().into_owned()
}

/// Finds an existing category by exact trimmed name or creates a new one.
pub fn find_or_create_category(store: &LibraryStore, raw_name: &str) -> Result<(String, String), String> {
    let trimmed = raw_name.trim();
    let name = if trimmed.is_empty() {
        "导入分类"
    } else {
        trimmed
    };
    let conn = store.conn.lock().map_err(|e| e.to_string())?;
    if let Some((id, existing_name)) = conn
        .query_row(
            "SELECT id, name FROM categories WHERE name = ?1",
            [name],
            |row| Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?)),
        )
        .optional()
        .map_err(|e| format!("query category: {e}"))?
    {
        return Ok((id, existing_name));
    }

    let now = now_ms();
    let sha = sha256_hex(format!("cat:{name}:{now}").as_bytes());
    let id = format!("cat_{}", &sha[..16]);
    let next_order: i64 = conn
        .query_row(
            "SELECT COALESCE(MAX(sort_order) + 1, 0) FROM categories",
            [],
            |row| row.get(0),
        )
        .unwrap_or(0);
    conn.execute(
        "INSERT INTO categories (id, name, sort_order, created_at, updated_at) VALUES (?1, ?2, ?3, ?4, ?4)",
        params![id, name, next_order, now],
    )
    .map_err(|e| format!("create category {name}: {e}"))?;
    Ok((id, name.to_owned()))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CategoryDto {
    pub id: String,
    pub name: String,
    pub sort_order: i64,
    pub count: i64,
    pub thumb_webp_s: Option<String>,
    pub created_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StickerDto {
    pub id: String,
    pub title: String,
    pub original_filename: String,
    pub original_path: String,
    pub gif_path: Option<String>,
    pub webp_l: String,
    pub webp_m: String,
    pub webp_s: String,
    pub webp_xs: String,
    pub anim_m: Option<String>,
    pub anim_xs: Option<String>,
    pub mime_type: String,
    pub file_ext: String,
    pub file_size: i64,
    pub width: i64,
    pub height: i64,
    pub is_animated: bool,
    pub frame_count: i64,
    pub duration_ms: i64,
    pub category_id: Option<String>,
    pub is_favorite: bool,
    pub created_at: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LibrarySnapshot {
    pub revision: u64,
    pub categories: Vec<CategoryDto>,
    pub stickers: Vec<StickerDto>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImportOutcome {
    /// `"ok"`, `"cancelled"`, `"password_required"`, `"wrong_password"`, or `"error"`.
    pub status: String,
    pub imported: i64,
    pub updated: i64,
    pub skipped: i64,
    pub errors: Vec<String>,
    pub category_id: Option<String>,
    pub category_name: Option<String>,
    pub pending_id: Option<String>,
    pub archive_name: Option<String>,
}

impl ImportOutcome {
    pub fn cancelled() -> Self {
        Self {
            status: "cancelled".into(),
            ..Self::default()
        }
    }

    pub fn ok() -> Self {
        Self {
            status: "ok".into(),
            ..Self::default()
        }
    }

    pub fn to_json(&self) -> String {
        serde_json::to_string(self).unwrap_or_else(|_| "{\"status\":\"error\"}".into())
    }
}

pub fn load_snapshot(store: &LibraryStore) -> Result<LibrarySnapshot, String> {
    let media_root = store.media_root();
    let conn = store.conn.lock().map_err(|e| e.to_string())?;
    let revision = store.revision.load(Ordering::SeqCst);

    let mut cat_stmt = conn
        .prepare(
            "SELECT c.id, c.name, c.sort_order, c.created_at,
                    (SELECT COUNT(*) FROM stickers s WHERE s.category_id = c.id),
                    (SELECT s2.webp_s_key FROM stickers s2 WHERE s2.category_id = c.id ORDER BY s2.created_at DESC LIMIT 1)
             FROM categories c
             ORDER BY c.sort_order ASC, c.created_at ASC",
        )
        .map_err(|e| format!("prepare categories: {e}"))?;
    let categories = cat_stmt
        .query_map([], |row| {
            let thumb_rel: Option<String> = row.get(5)?;
            Ok(CategoryDto {
                id: row.get(0)?,
                name: row.get(1)?,
                sort_order: row.get(2)?,
                created_at: row.get(3)?,
                count: row.get(4)?,
                thumb_webp_s: thumb_rel.map(|r| abs_media_path(&media_root, &r)),
            })
        })
        .map_err(|e| format!("query categories: {e}"))?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| format!("collect categories: {e}"))?;

    let mut st_stmt = conn
        .prepare(
            "SELECT id, title, original_filename, original_key, gif_key,
                    webp_l_key, webp_m_key, webp_s_key, webp_xs_key,
                    anim_m_key, anim_xs_key,
                    mime_type, file_ext, file_size, width, height,
                    is_animated, frame_count, duration_ms, category_id,
                    is_favorite, created_at
             FROM stickers
             ORDER BY created_at DESC, id ASC",
        )
        .map_err(|e| format!("prepare stickers: {e}"))?;
    let stickers = st_stmt
        .query_map([], |row| {
            let orig_rel: String = row.get(3)?;
            let gif_rel: Option<String> = row.get(4)?;
            let wl_rel: String = row.get(5)?;
            let wm_rel: String = row.get(6)?;
            let ws_rel: String = row.get(7)?;
            let wxs_rel: String = row.get(8)?;
            let am_rel: Option<String> = row.get(9)?;
            let axs_rel: Option<String> = row.get(10)?;
            Ok(StickerDto {
                id: row.get(0)?,
                title: row.get(1)?,
                original_filename: row.get(2)?,
                original_path: abs_media_path(&media_root, &orig_rel),
                gif_path: gif_rel.map(|r| abs_media_path(&media_root, &r)),
                webp_l: abs_media_path(&media_root, &wl_rel),
                webp_m: abs_media_path(&media_root, &wm_rel),
                webp_s: abs_media_path(&media_root, &ws_rel),
                webp_xs: abs_media_path(&media_root, &wxs_rel),
                anim_m: am_rel.map(|r| abs_media_path(&media_root, &r)),
                anim_xs: axs_rel.map(|r| abs_media_path(&media_root, &r)),
                mime_type: row.get(11)?,
                file_ext: row.get(12)?,
                file_size: row.get(13)?,
                width: row.get(14)?,
                height: row.get(15)?,
                is_animated: row.get::<_, i64>(16)? != 0,
                frame_count: row.get(17)?,
                duration_ms: row.get(18)?,
                category_id: row.get(19)?,
                is_favorite: row.get::<_, i64>(20)? != 0,
                created_at: row.get(21)?,
            })
        })
        .map_err(|e| format!("query stickers: {e}"))?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| format!("collect stickers: {e}"))?;

    Ok(LibrarySnapshot {
        revision,
        categories,
        stickers,
    })
}
