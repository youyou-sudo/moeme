//! The JNI bridge to the `dev.moemo.overlay` AAR: start, stop, query and
//! permission guidance for the floating ball. The Kotlin side owns the
//! window and the drawing; Rust only forwards the app's calls.

use jni::{
    JavaVM,
    objects::{JClass, JObject, JString, JValue},
};

const CLASS: &str = "dev/moemo/overlay/MoemoFloating";

fn with_env<T>(f: impl FnOnce(&mut jni::JNIEnv<'_>) -> Result<T, String>) -> Result<T, String> {
    let context = ndk_context::android_context();
    let vm = unsafe { JavaVM::from_raw(context.vm().cast()) }
        .map_err(|e| format!("overlay: bad JavaVM: {e}"))?;
    let mut env = vm
        .attach_current_thread()
        .map_err(|e| format!("overlay: cannot attach the thread: {e}"))?;
    f(&mut env)
}

/// `FindClass` from a native thread uses the boot class loader, which does not
/// see an app's `classes2.dex`; the context's own loader does.
fn app_class<'local>(
    env: &mut jni::JNIEnv<'local>,
    context: &JObject<'local>,
) -> Result<JClass<'local>, String> {
    let loader = env
        .call_method(context, "getClassLoader", "()Ljava/lang/ClassLoader;", &[])
        .map_err(|e| format!("overlay: getClassLoader: {e}"))?
        .l()
        .map_err(|e| format!("overlay: getClassLoader returned no object: {e}"))?;
    let name = env
        .new_string(CLASS.replace('/', "."))
        .map_err(|e| format!("overlay: class name: {e}"))?;
    let class = env
        .call_method(
            &loader,
            "loadClass",
            "(Ljava/lang/String;)Ljava/lang/Class;",
            &[JValue::Object(&name)],
        )
        .map_err(|e| format!("overlay: loadClass {CLASS}: {e}"))?
        .l()
        .map_err(|e| format!("overlay: loadClass returned no class: {e}"))?;
    Ok(JClass::from(class))
}

fn call_bool(name: &str, signature: &str) -> Result<bool, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        env.call_static_method(class, name, signature, &[])
            .map_err(|e| format!("overlay: {name}: {e}"))?
            .z()
            .map_err(|e| format!("overlay: {name} returned no bool: {e}"))
    })
}

fn with_context(name: &str, signature: &str) -> Result<bool, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        env.call_static_method(class, name, signature, &[JValue::Object(&object)])
            .map_err(|e| format!("overlay: {name}: {e}"))?
            .z()
            .map_err(|e| format!("overlay: {name} returned no bool: {e}"))
    })
}

/// The ball's look while a slider is still moving: applied, never stored.
pub fn overlay_preview(size_dp: f32, radius_pct: f32) -> Result<bool, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        env.call_static_method(
            class,
            "preview",
            "(Landroid/content/Context;FF)Z",
            &[
                JValue::Object(&object),
                JValue::Float(size_dp),
                JValue::Float(radius_pct),
            ],
        )
        .map_err(|e| format!("overlay: preview: {e}"))?
        .z()
        .map_err(|e| format!("overlay: preview returned no bool: {e}"))
    })
}

pub fn overlay_start() -> Result<bool, String> {
    with_context("start", "(Landroid/content/Context;)Z")
}

pub fn overlay_stop() -> Result<bool, String> {
    with_context("stop", "(Landroid/content/Context;)Z")
}

pub fn overlay_running() -> Result<bool, String> {
    call_bool("isRunning", "()Z")
}

pub fn overlay_can_draw() -> Result<bool, String> {
    with_context("canDraw", "(Landroid/content/Context;)Z")
}

pub fn overlay_request_permission() -> Result<bool, String> {
    with_context("requestPermission", "(Landroid/content/Context;)Z")
}

/// The ball's size (dp), corner radius (0–100% of half its side) and icon
/// path (`""` for the default face), pushed to the running ball too.
pub fn overlay_configure(size_dp: f32, radius_pct: f32, icon: &str) -> Result<bool, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let icon = env
            .new_string(icon)
            .map_err(|e| format!("overlay: icon path: {e}"))?;
        env.call_static_method(
            class,
            "configure",
            "(Landroid/content/Context;FFLjava/lang/String;)Z",
            &[
                JValue::Object(&object),
                JValue::Float(size_dp),
                JValue::Float(radius_pct),
                JValue::Object(&icon),
            ],
        )
        .map_err(|e| format!("overlay: configure: {e}"))?
        .z()
        .map_err(|e| format!("overlay: configure returned no bool: {e}"))
    })
}

/// Reads all persisted settings from Android `<filesDir>/moemo_settings.db` as JSON.
pub fn settings_get_all() -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let raw = env
            .call_static_method(
                class,
                "settingsGetAll",
                "(Landroid/content/Context;)Ljava/lang/String;",
                &[JValue::Object(&object)],
            )
            .map_err(|e| format!("overlay: settingsGetAll: {e}"))?
            .l()
            .map_err(|e| format!("overlay: settingsGetAll returned no object: {e}"))?;
        if raw.is_null() {
            return Ok("{}".to_string());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: settingsGetAll decode: {e}"))?
            .into();
        Ok(text)
    })
}

/// Persists a single setting in `<filesDir>/moemo_settings.db` and notifies any live overlay panel.
pub fn settings_set(key: &str, value: &str) -> Result<bool, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let jkey = env
            .new_string(key)
            .map_err(|e| format!("overlay: settingsSet key: {e}"))?;
        let jval = env
            .new_string(value)
            .map_err(|e| format!("overlay: settingsSet value: {e}"))?;
        env.call_static_method(
            class,
            "settingsSet",
            "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)Z",
            &[
                JValue::Object(&object),
                JValue::Object(&jkey),
                JValue::Object(&jval),
            ],
        )
        .map_err(|e| format!("overlay: settingsSet: {e}"))?
        .z()
        .map_err(|e| format!("overlay: settingsSet returned no bool: {e}"))
    })
}

/// Returns the monotonic settings revision counter from Android `MoemoFloating`.
pub fn settings_version() -> Result<i64, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        env.call_static_method(class, "settingsVersion", "()J", &[])
            .map_err(|e| format!("overlay: settingsVersion: {e}"))?
            .j()
            .map_err(|e| format!("overlay: settingsVersion returned no long: {e}"))
    })
}

/// Notifies Android's MediaStore about created, deleted, or timestamp-updated slot files.
pub fn scan_media_paths(paths: &[String]) {
    if paths.is_empty() {
        return;
    }
    let _ = with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let string_class = env
            .find_class("java/lang/String")
            .map_err(|e| format!("scan_media: String class: {e}"))?;
        let arr = env
            .new_object_array(paths.len() as i32, string_class, JObject::null())
            .map_err(|e| format!("scan_media: array: {e}"))?;
        for (i, p) in paths.iter().enumerate() {
            let jp = env
                .new_string(p)
                .map_err(|e| format!("scan_media: path string: {e}"))?;
            env.set_object_array_element(&arr, i as i32, jp)
                .map_err(|e| format!("scan_media: set element: {e}"))?;
        }
        let scanner_class = env
            .find_class("android/media/MediaScannerConnection")
            .map_err(|e| format!("scan_media: MediaScannerConnection: {e}"))?;
        let null_obj = JObject::null();
        env.call_static_method(
            scanner_class,
            "scanFile",
            "(Landroid/content/Context;[Ljava/lang/String;[Ljava/lang/String;Landroid/media/MediaScannerConnection$OnScanCompletedListener;)V",
            &[
                JValue::Object(&object),
                JValue::Object(&arr),
                JValue::Object(&null_obj),
                JValue::Object(&null_obj),
            ],
        )
        .map_err(|e| format!("scan_media: scanFile: {e}"))?;
        Ok(())
    });
}

/// Launches Android's SAF folder picker (`ACTION_OPEN_DOCUMENT_TREE`) with persisted read/write
/// permissions and returns the tree `content://` URI (or `""` if cancelled).
pub fn pick_slot_folder() -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let raw = env
            .call_static_method(
                class,
                "pickSlotFolder",
                "(Landroid/content/Context;)Ljava/lang/String;",
                &[JValue::Object(&object)],
            )
            .map_err(|e| format!("overlay: pickSlotFolder: {e}"))?
            .l()
            .map_err(|e| format!("overlay: pickSlotFolder returned no object: {e}"))?;
        if raw.is_null() {
            return Ok(String::new());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: pickSlotFolder decode: {e}"))?
            .into();
        Ok(text)
    })
}

/// Writes, replaces, or refreshes a single-slot sticker inside `<folder_uri>/slot/` via Android SAF.
pub fn save_to_slot(
    folder_uri: &str,
    source_path: &str,
    sticker_key: &str,
) -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let juri = env
            .new_string(folder_uri)
            .map_err(|e| format!("overlay: saveToSlot uri: {e}"))?;
        let jsrc = env
            .new_string(source_path)
            .map_err(|e| format!("overlay: saveToSlot src: {e}"))?;
        let jkey = env
            .new_string(sticker_key)
            .map_err(|e| format!("overlay: saveToSlot key: {e}"))?;
        let raw = env
            .call_static_method(
                class,
                "saveToSlot",
                "(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                &[
                    JValue::Object(&object),
                    JValue::Object(&juri),
                    JValue::Object(&jsrc),
                    JValue::Object(&jkey),
                ],
            )
            .map_err(|e| format!("overlay: saveToSlot: {e}"))?
            .l()
            .map_err(|e| format!("overlay: saveToSlot returned no object: {e}"))?;
        if raw.is_null() {
            return Err("overlay: saveToSlot returned null".into());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: saveToSlot decode: {e}"))?
            .into();
        Ok(text)
    })
}

/// Returns and clears staged image paths shared from external apps via Android's Share Sheet.
pub fn take_pending_shared_images() -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let raw = env
            .call_static_method(
                class,
                "takePendingSharedImages",
                "(Landroid/content/Context;)Ljava/lang/String;",
                &[JValue::Object(&object)],
            )
            .map_err(|e| format!("overlay: takePendingSharedImages: {e}"))?
            .l()
            .map_err(|e| format!("overlay: takePendingSharedImages returned no object: {e}"))?;
        if raw.is_null() {
            return Ok(String::new());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: takePendingSharedImages decode: {e}"))?
            .into();
        Ok(text)
    })
}

/// Returns and clears shared non-media text/link payloads queued by `ShareReceiveActivity`.
pub fn take_pending_shared_text() -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let raw = env
            .call_static_method(
                class,
                "takePendingSharedText",
                "(Landroid/content/Context;)Ljava/lang/String;",
                &[JValue::Object(&object)],
            )
            .map_err(|e| format!("overlay: takePendingSharedText: {e}"))?
            .l()
            .map_err(|e| format!("overlay: takePendingSharedText returned no object: {e}"))?;
        if raw.is_null() {
            return Ok(String::new());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: takePendingSharedText decode: {e}"))?
            .into();
        Ok(text)
    })
}

/// Extracts sampled PNG frames from a local MP4 file using Android's `MediaMetadataRetriever`.
pub fn extract_video_frames(
    video_path: &str,
    out_dir: &str,
    max_side: i32,
    max_frames: i32,
    target_fps: i32,
) -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let jvideo = env
            .new_string(video_path)
            .map_err(|e| format!("overlay: extractVideoFrames videoPath: {e}"))?;
        let jout = env
            .new_string(out_dir)
            .map_err(|e| format!("overlay: extractVideoFrames outDir: {e}"))?;
        let raw = env
            .call_static_method(
                class,
                "extractVideoFrames",
                "(Ljava/lang/String;Ljava/lang/String;III)Ljava/lang/String;",
                &[
                    JValue::Object(&jvideo),
                    JValue::Object(&jout),
                    JValue::Int(max_side),
                    JValue::Int(max_frames),
                    JValue::Int(target_fps),
                ],
            )
            .map_err(|e| format!("overlay: extractVideoFrames: {e}"))?
            .l()
            .map_err(|e| format!("overlay: extractVideoFrames returned no object: {e}"))?;
        if raw.is_null() {
            return Err("overlay: extractVideoFrames returned null".into());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: extractVideoFrames decode: {e}"))?
            .into();
        Ok(text)
    })
}

/// Opens the Android system Share Sheet (`ACTION_SEND` / `ACTION_SEND_MULTIPLE`) for local files.
pub fn share_files(paths_json: &str) -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let jpaths = env
            .new_string(paths_json)
            .map_err(|e| format!("overlay: shareFiles paths: {e}"))?;
        let raw = env
            .call_static_method(
                class,
                "shareFiles",
                "(Landroid/content/Context;Ljava/lang/String;)Ljava/lang/String;",
                &[JValue::Object(&object), JValue::Object(&jpaths)],
            )
            .map_err(|e| format!("overlay: shareFiles: {e}"))?
            .l()
            .map_err(|e| format!("overlay: shareFiles returned no object: {e}"))?;
        if raw.is_null() {
            return Err("overlay: shareFiles returned null".into());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: shareFiles decode: {e}"))?
            .into();
        Ok(text)
    })
}

pub fn overlay_can_read_usage_stats() -> Result<bool, String> {
    with_context("canReadUsageStats", "(Landroid/content/Context;)Z")
}

pub fn overlay_request_usage_stats_permission() -> Result<bool, String> {
    with_context("requestUsageStatsPermission", "(Landroid/content/Context;)Z")
}

pub fn overlay_get_foreground_app() -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let raw = env
            .call_static_method(
                class,
                "getForegroundApp",
                "(Landroid/content/Context;)Ljava/lang/String;",
                &[JValue::Object(&object)],
            )
            .map_err(|e| format!("overlay: getForegroundApp: {e}"))?
            .l()
            .map_err(|e| format!("overlay: getForegroundApp returned no object: {e}"))?;
        if raw.is_null() {
            return Ok(String::new());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: getForegroundApp decode: {e}"))?
            .into();
        Ok(text)
    })
}

pub fn overlay_list_installed_apps() -> Result<String, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let raw = env
            .call_static_method(
                class,
                "listInstalledApps",
                "(Landroid/content/Context;)Ljava/lang/String;",
                &[JValue::Object(&object)],
            )
            .map_err(|e| format!("overlay: listInstalledApps: {e}"))?
            .l()
            .map_err(|e| format!("overlay: listInstalledApps returned no object: {e}"))?;
        if raw.is_null() {
            return Ok("[]".to_string());
        }
        let jstr = JString::from(raw);
        let text: String = env
            .get_string(&jstr)
            .map_err(|e| format!("overlay: listInstalledApps decode: {e}"))?
            .into();
        Ok(text)
    })
}

/// Downloads a remote `http(s)://` URL directly to `dest_path` via Android `HttpURLConnection`.
pub fn download_url_to_file(url: &str, dest_path: &str) -> Result<u64, String> {
    with_env(|env| {
        let context = ndk_context::android_context();
        let object = unsafe { JObject::from_raw(context.context().cast()) };
        let class = app_class(env, &object)?;
        let jurl = env
            .new_string(url)
            .map_err(|e| format!("overlay: downloadUrlToFile url: {e}"))?;
        let jdest = env
            .new_string(dest_path)
            .map_err(|e| format!("overlay: downloadUrlToFile destPath: {e}"))?;
        let res = env.call_static_method(
            class,
            "downloadUrlToFile",
            "(Ljava/lang/String;Ljava/lang/String;)J",
            &[JValue::Object(&jurl), JValue::Object(&jdest)],
        );
        match res {
            Ok(val) => {
                let n = val
                    .j()
                    .map_err(|e| format!("overlay: downloadUrlToFile returned no long: {e}"))?;
                if n <= 0 {
                    Err("下载的媒体数据为空".into())
                } else {
                    Ok(n as u64)
                }
            }
            Err(e) => {
                let _ = env.exception_clear();
                Err(format!("下载媒体失败: {e}"))
            }
        }
    })
}
