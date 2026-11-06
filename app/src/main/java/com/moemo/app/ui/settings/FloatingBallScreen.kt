package com.moemo.app.ui.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.moemo.app.AppContainer
import com.moemo.app.accessibility.InputCaptureStatus
import com.moemo.app.data.repo.OverlaySettings
import com.moemo.app.ui.components.SettingsRow
import com.moemo.app.ui.components.SettingsSection
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * 悬浮球 — the second-level page behind 设置's 悬浮球 entry.
 *
 * The ball is the only setting in the app that cannot be switched on with one tap: it needs the
 * draw-over-other-apps permission, and its best feature — long-pressing for a recommendation that
 * matches what you are typing — needs 输入读取 as well. Grouping the switch with the permissions it
 * depends on, and the two sliders that make it usable, is what makes that legible: before, the
 * explanation of *why* the switch does nothing sat three rows below it.
 *
 * The permissions are re-read on resume rather than captured once, because the user leaves for the
 * system settings pages to grant them. That is also what `pendingOverlayEnable` carries across the
 * trip: a switch that was turned on and could not take effect yet becomes a switch that takes effect
 * the moment the user comes back with the permission, instead of one that silently reverted.
 */
@Composable
fun FloatingBallScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val overlay by container.settings.overlay.collectAsStateWithLifecycle(initialValue = OverlaySettings())
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var canDrawOverlays by remember { mutableStateOf(container.overlay.canDrawOverlays()) }
    var inputCaptureEnabled by remember { mutableStateOf(InputCaptureStatus.isEnabled(context)) }
    var pendingOverlayEnable by remember { mutableStateOf(false) }
    var notificationsEnabled by remember {
        mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    // Android 13+ hides the foreground-service notification without this permission, and that
    // notification is the only way to stop the overlay from outside the app. Asked once here, where
    // the user has just asked for the feature; the ball works either way.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    // The sliders answer the drag locally and write once, on release. Writing per step put a
    // DataStore round-trip between the finger and the overlay on every frame. What the eye
    // follows is the ball itself, so both sliders preview live through the container instead —
    // see OverlayBallState.previewSizeDp and previewCornerPercent.
    var ballSize by remember { mutableFloatStateOf(overlay.ballSizeDp.toFloat()) }
    LaunchedEffect(overlay.ballSizeDp) { ballSize = overlay.ballSizeDp.toFloat() }
    var ballCorner by remember { mutableFloatStateOf(overlay.ballCornerPercent.toFloat()) }
    LaunchedEffect(overlay.ballCornerPercent) { ballCorner = overlay.ballCornerPercent.toFloat() }

    // A drag interrupted by leaving the page must not leave the ball stuck at a shape the setting
    // never took.
    DisposableEffect(Unit) {
        onDispose {
            container.overlayBall.previewSizeDp = null
            container.overlayBall.previewCornerPercent = null
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canDrawOverlays = container.overlay.canDrawOverlays()
        // Re-read on return from the system accessibility page, where the user enables 输入读取。
        inputCaptureEnabled = InputCaptureStatus.isEnabled(context)
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (pendingOverlayEnable && canDrawOverlays) {
            pendingOverlayEnable = false
            scope.launch { container.settings.setOverlayEnabled(true) }
            container.overlay.showBall()
        }
    }

    val ballImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch { container.overlay.setBallImage(uri) }
        }
    }

    SettingsSubPage(title = "悬浮球", onBack = onBack) {
        SettingsSection("开关") {
            SettingsRow(
                title = "开启悬浮球",
                subtitle = "在其他应用上快速取表情",
                action = {
                    val ballRunning = overlay.enabled && container.overlay.isRunning()
                    StateSwitch(
                        checked = ballRunning,
                        onCheckedChange = { checked ->
                            if (checked) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                if (container.overlay.canDrawOverlays()) {
                                    scope.launch { container.settings.setOverlayEnabled(true) }
                                    container.overlay.showBall()
                                } else {
                                    pendingOverlayEnable = true
                                    container.overlay.requestPermission()
                                }
                            } else {
                                scope.launch { container.settings.setOverlayEnabled(false) }
                                container.overlay.hide()
                            }
                        },
                    )
                },
            )

            HorizontalDivider()

            SettingsRow(
                title = "窗口打开时隐藏悬浮球",
                action = {
                    StateSwitch(
                        checked = overlay.hideBallOnWindowOpen,
                        onCheckedChange = { hide ->
                            scope.launch { container.settings.setHideBallOnWindowOpen(hide) }
                        },
                    )
                },
            )

            HorizontalDivider()

            SettingsRow(
                title = "贴边半隐藏",
                subtitle = "贴边后只露一半，点一下恢复；悬浮窗关闭 2 秒后自动收起",
                action = {
                    Switch(
                        checked = overlay.edgeHalfHide,
                        onCheckedChange = { enabled ->
                            scope.launch { container.settings.setEdgeHalfHide(enabled) }
                        },
                    )
                },
            )
        }

        SettingsSection("样式") {
            SettingsRow(
                title = "悬浮球大小",
                subtitle = "${ballSize.roundToInt()} dp",
                action = {
                    Slider(
                        value = ballSize,
                        onValueChange = {
                            ballSize = it
                            // The ball itself follows the finger; the setting is written on release.
                            container.overlayBall.previewSizeDp = it
                        },
                        onValueChangeFinished = {
                            scope.launch {
                                container.settings.setBallSizeDp(ballSize.roundToInt())
                                // Drop the preview only once the setting is stored: clearing it
                                // first would snap the ball back to the old size for a frame.
                                container.overlayBall.previewSizeDp = null
                            }
                        },
                        valueRange = OverlaySettings.MIN_BALL_SIZE_DP.toFloat()..OverlaySettings.MAX_BALL_SIZE_DP.toFloat(),
                        modifier = Modifier
                            .fillMaxWidth(0.5f)
                            .semantics {
                                contentDescription = "悬浮球大小"
                                stateDescription = "${ballSize.roundToInt()} dp"
                            },
                    )
                },
            )

            HorizontalDivider()

            SettingsRow(
                title = "图片圆角",
                subtitle = "${ballCorner.roundToInt()}%（100% 为圆形）",
                action = {
                    Slider(
                        value = ballCorner,
                        onValueChange = {
                            ballCorner = it
                            container.overlayBall.previewCornerPercent = it
                        },
                        onValueChangeFinished = {
                            scope.launch {
                                container.settings.setBallCornerPercent(ballCorner.roundToInt())
                                container.overlayBall.previewCornerPercent = null
                            }
                        },
                        valueRange = OverlaySettings.MIN_BALL_CORNER_PERCENT.toFloat()..
                            OverlaySettings.MAX_BALL_CORNER_PERCENT.toFloat(),
                        modifier = Modifier
                            .fillMaxWidth(0.5f)
                            .semantics {
                                contentDescription = "图片圆角"
                                stateDescription = "${ballCorner.roundToInt()}%"
                            },
                    )
                },
            )

            HorizontalDivider()

            SettingsRow(
                title = "悬浮球图片",
                subtitle = if (overlay.ballImagePath != null) "已自定义" else "默认",
                action = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                ballImagePicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                        ) { Text("选择") }
                        if (overlay.ballImagePath != null) {
                            TextButton(onClick = { scope.launch { container.overlay.clearBallImage() } }) {
                                Text("恢复默认")
                            }
                        }
                    }
                },
            )
        }

        SettingsSection("悬浮窗") {
            SettingsRow(
                title = "同步小窗与主应用的图片列数",
                subtitle = "实时跟随主界面的每行图片数量；关闭时小窗单独设置（捏合 2–9 列）",
                action = {
                    StateSwitch(
                        checked = overlay.syncWindowColumnsWithGrid,
                        onCheckedChange = { sync ->
                            scope.launch { container.settings.setSyncWindowColumnsWithGrid(sync) }
                        },
                    )
                },
            )
        }

        SettingsSection("权限") {
            // Only while it is missing: once granted, a row that only ever says "已开启" is a row the
            // user learns to swipe past. The divider hangs off this row rather than sitting between
            // the two unconditionally, so the section never ends in a line.
            if (!canDrawOverlays) {
                SettingsRow(
                    title = "显示在其他应用上层",
                    subtitle = "需要该权限才能显示悬浮球",
                    action = {
                        TextButton(onClick = { container.overlay.requestPermission() }) { Text("去授权") }
                    },
                )
                HorizontalDivider()
            }

            SettingsRow(
                title = "输入读取",
                subtitle = if (inputCaptureEnabled) {
                    "已开启，长按悬浮球可按当前输入推荐"
                } else {
                    "长按推荐需要开启无障碍「输入读取」"
                },
                action = {
                    TextButton(onClick = { InputCaptureStatus.openSettings(context) }) {
                        Text(if (inputCaptureEnabled) "已开启" else "去开启")
                    }
                },
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationsEnabled) {
                HorizontalDivider()
                SettingsRow(
                    title = "通知",
                    subtitle = "关掉后通知栏看不到悬浮球，也没有「关闭」按钮",
                    action = {
                        TextButton(
                            onClick = {
                                // The permission dialog only appears before the first decision;
                                // after a denial this page is the way back on.
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                    )
                                }
                            },
                        ) { Text("去开启") }
                    },
                )
            }
        }
    }
}

/**
 * The app's binary setting control.
 *
 * A Material switch already separates its states by thumb position, size and track tone. The
 * checked thumb also carries the check mark supported by Material 3, so the state remains obvious
 * in greyscale and when colour perception is limited.
 */
@Composable
private fun StateSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        thumbContent = {
            if (checked) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = null,
                    modifier = Modifier.size(SwitchDefaults.IconSize),
                )
            }
        },
    )
}
