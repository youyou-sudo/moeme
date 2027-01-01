//! Native bridge for the Android floating ball & overlay panel (`dev.moemo.overlay`)
//! and the cross-platform sticker/image media library (`MediaLibrary`).

#[cfg(target_os = "android")]
pub(crate) mod android;
#[cfg(not(target_os = "android"))]
pub(crate) mod desktop_db;
pub mod library;

use nsh_core::prelude::*;

pub use library::MediaLibrary;

/// Diameter bounds of the floating ball in dp.
pub const FLOATING_SIZE_MIN: f64 = 44.0;
pub const FLOATING_SIZE_MAX: f64 = 96.0;

/// Android floating ball & overlay window controller.
#[module]
pub struct Overlay;

#[module]
impl Overlay {
    /// Starts the Android floating ball foreground service (`false` elsewhere).
    pub async fn start() -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_start()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(false)
        }
    }

    /// Stops the floating ball and its foreground service.
    pub async fn stop() -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_stop()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(false)
        }
    }

    /// Whether the floating ball foreground service is currently running.
    pub async fn running() -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_running()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(false)
        }
    }

    /// Whether this app holds the "display over other apps" permission.
    pub async fn can_draw() -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_can_draw()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(false)
        }
    }

    /// Opens the system's "display over other apps" settings screen for this app.
    pub async fn request_permission() -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_request_permission()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(false)
        }
    }

    /// Repaints the running ball while a slider is dragged (`size` 44–96 dp, `radius` 0–100%) without writing preferences.
    pub async fn preview(size: f64, radius: f64) -> Result<bool, String> {
        let size = size.clamp(FLOATING_SIZE_MIN, FLOATING_SIZE_MAX);
        let radius = radius.clamp(0.0, 100.0);
        #[cfg(target_os = "android")]
        {
            android::overlay_preview(size as f32, radius as f32)
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (size, radius);
            Ok(false)
        }
    }

    /// Persists the ball's size (`44–96` dp), corner radius (`0–100`%), and optional icon path to Android SharedPreferences and updates any running ball.
    pub async fn configure(size: f64, radius: f64, icon: String) -> Result<bool, String> {
        let size = size.clamp(FLOATING_SIZE_MIN, FLOATING_SIZE_MAX);
        let radius = radius.clamp(0.0, 100.0);
        #[cfg(target_os = "android")]
        {
            android::overlay_configure(size as f32, radius as f32, &icon)
        }
        #[cfg(not(target_os = "android"))]
        {
            let _ = (size, radius, icon);
            Ok(false)
        }
    }

    /// Reads all persisted app settings from the SQLite database in the app directory as a JSON object string.
    pub async fn settings_get_all() -> Result<String, String> {
        #[cfg(target_os = "android")]
        {
            android::settings_get_all()
        }
        #[cfg(not(target_os = "android"))]
        {
            desktop_db::settings_get_all()
        }
    }

    /// Persists one setting key/value into the SQLite database in the app directory and notifies the overlay panel.
    pub async fn settings_set(key: String, value: String) -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::settings_set(&key, &value)
        }
        #[cfg(not(target_os = "android"))]
        {
            desktop_db::settings_set(&key, &value)
        }
    }

    /// Monotonic revision counter incremented on every `settings_set` write (for lightweight cross-view sync).
    pub async fn settings_version() -> Result<i64, String> {
        #[cfg(target_os = "android")]
        {
            android::settings_version()
        }
        #[cfg(not(target_os = "android"))]
        {
            desktop_db::settings_version()
        }
    }

    /// Whether Usage Access permission (`PACKAGE_USAGE_STATS`) is granted on Android.
    pub async fn can_read_usage_stats() -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_can_read_usage_stats()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(false)
        }
    }

    /// Opens Android Usage Access settings screen.
    pub async fn request_usage_stats_permission() -> Result<bool, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_request_usage_stats_permission()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(false)
        }
    }

    /// Returns the current foreground app (`{"packageName","label"}` JSON) or `""`.
    pub async fn get_foreground_app() -> Result<String, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_get_foreground_app()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok(String::new())
        }
    }

    /// Lists installed launchable apps as a JSON array of `{"packageName","label"}`.
    pub async fn list_installed_apps() -> Result<String, String> {
        #[cfg(target_os = "android")]
        {
            android::overlay_list_installed_apps()
        }
        #[cfg(not(target_os = "android"))]
        {
            Ok("[]".to_string())
        }
    }
}

/// Exported to TSX as `moemo-overlay`.
#[native_module("moemo-overlay")]
fn native(registry: &mut Registry) {
    registry.module::<Overlay>();
    registry.module::<MediaLibrary>();
}
