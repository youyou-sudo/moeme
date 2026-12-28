//! SQLite settings persistence in the app's data directory for desktop targets.

use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{Connection, params};

const DB_FILE_NAME: &str = "moemo_settings.db";

fn app_data_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Some(base) = std::env::var_os("LOCALAPPDATA").or_else(|| std::env::var_os("APPDATA")) {
            return PathBuf::from(base).join("app.moemo");
        }
    }
    #[cfg(target_os = "macos")]
    {
        if let Some(home) = std::env::var_os("HOME") {
            return PathBuf::from(home)
                .join("Library")
                .join("Application Support")
                .join("app.moemo");
        }
    }
    #[cfg(all(not(target_os = "windows"), not(target_os = "macos")))]
    {
        if let Some(xdg) = std::env::var_os("XDG_DATA_HOME") {
            return PathBuf::from(xdg).join("app.moemo");
        }
        if let Some(home) = std::env::var_os("HOME") {
            return PathBuf::from(home)
                .join(".local")
                .join("share")
                .join("app.moemo");
        }
    }
    std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."))
}

fn open_db() -> Result<Connection, String> {
    let dir = app_data_dir();
    std::fs::create_dir_all(&dir).map_err(|e| format!("settings db dir: {e}"))?;
    let path = dir.join(DB_FILE_NAME);
    let conn = Connection::open(&path).map_err(|e| format!("settings db open: {e}"))?;
    conn.execute(
        "CREATE TABLE IF NOT EXISTS app_settings (
            key TEXT PRIMARY KEY NOT NULL,
            value TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        )",
        [],
    )
    .map_err(|e| format!("settings db init: {e}"))?;
    Ok(conn)
}

fn push_json_escaped(out: &mut String, s: &str) {
    out.push('"');
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {
                use std::fmt::Write;
                let _ = write!(out, "\\u{:04x}", c as u32);
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

pub fn settings_get_all() -> Result<String, String> {
    let conn = open_db()?;
    let mut stmt = conn
        .prepare("SELECT key, value FROM app_settings")
        .map_err(|e| format!("settings db prepare: {e}"))?;
    let rows = stmt
        .query_map([], |row| Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?)))
        .map_err(|e| format!("settings db query: {e}"))?;

    let mut json = String::from("{");
    let mut first = true;
    for row in rows {
        let (k, v) = row.map_err(|e| format!("settings db row: {e}"))?;
        if !first {
            json.push(',');
        }
        first = false;
        push_json_escaped(&mut json, &k);
        json.push(':');
        push_json_escaped(&mut json, &v);
    }
    json.push('}');
    Ok(json)
}

use std::sync::atomic::{AtomicI64, Ordering};

static SETTINGS_REV: AtomicI64 = AtomicI64::new(0);

pub fn settings_version() -> Result<i64, String> {
    Ok(SETTINGS_REV.load(Ordering::Relaxed))
}

pub fn settings_set(key: &str, value: &str) -> Result<bool, String> {
    if key.is_empty() {
        return Ok(false);
    }
    let conn = open_db()?;
    let now_ms = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0);
    conn.execute(
        "INSERT OR REPLACE INTO app_settings (key, value, updated_at) VALUES (?1, ?2, ?3)",
        params![key, value, now_ms],
    )
    .map_err(|e| format!("settings db upsert: {e}"))?;
    SETTINGS_REV.fetch_add(1, Ordering::Relaxed);
    Ok(true)
}
