package dev.moemo.overlay

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Helpers for per-app fill-format rules on Android:
 * - Checking / requesting Usage Access permission (`PACKAGE_USAGE_STATS`)
 * - Detecting the current foreground app behind the floating overlay
 * - Listing installed launchable apps for the Rules page
 */
internal object AppRulesHelper {
    private const val TAG = "MoemoAppRules"

    fun canReadUsageStats(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName,
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName,
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (t: Throwable) {
            Log.w(TAG, "canReadUsageStats failed: ${t.message}")
            false
        }
    }

    fun requestUsageStatsPermission(context: Context): Boolean {
        return try {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "requestUsageStatsPermission failed: ${t.message}")
            false
        }
    }

    fun getForegroundAppJson(context: Context): String {
        if (!canReadUsageStats(context)) return ""
        return try {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return ""
            val now = System.currentTimeMillis()
            val selfPkg = context.packageName
            var detectedPkg: String? = null

            // Primary: inspect UsageEvents over the last 2 minutes for the latest resumed activity.
            val events = usm.queryEvents(now - 120_000L, now)
            val event = UsageEvents.Event()
            var latestTs = 0L
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val isForegroundEvent =
                    event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                        @Suppress("DEPRECATION")
                        (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND)
                if (isForegroundEvent && !event.packageName.isNullOrEmpty() && event.packageName != selfPkg) {
                    if (event.timeStamp >= latestTs) {
                        latestTs = event.timeStamp
                        detectedPkg = event.packageName
                    }
                }
            }

            // Fallback: check recent UsageStats if no event fell within the short window.
            if (detectedPkg == null) {
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 600_000L, now)
                detectedPkg = stats
                    ?.filter { it.packageName != selfPkg && it.lastTimeUsed > 0L }
                    ?.maxByOrNull { it.lastTimeUsed }
                    ?.packageName
            }

            if (detectedPkg.isNullOrEmpty()) return ""
            val label = resolveAppLabel(context.packageManager, detectedPkg)
            JSONObject()
                .put("packageName", detectedPkg)
                .put("label", label)
                .toString()
        } catch (t: Throwable) {
            Log.w(TAG, "getForegroundAppJson failed: ${t.message}")
            ""
        }
    }

    fun listInstalledAppsJson(context: Context): String {
        return try {
            val pm = context.packageManager
            val selfPkg = context.packageName
            val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }

            val seen = HashSet<String>()
            val items = ArrayList<Pair<String, String>>(resolved.size)
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == selfPkg || !seen.add(pkg)) continue
                val label = runCatching { ri.loadLabel(pm)?.toString()?.trim() }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?: resolveAppLabel(pm, pkg)
                items.add(pkg to label)
            }

            items.sortBy { it.second.lowercase() }
            val arr = JSONArray()
            for ((pkg, label) in items) {
                arr.put(
                    JSONObject()
                        .put("packageName", pkg)
                        .put("label", label),
                )
            }
            arr.toString()
        } catch (t: Throwable) {
            Log.w(TAG, "listInstalledAppsJson failed: ${t.message}")
            "[]"
        }
    }

    private fun resolveAppLabel(pm: PackageManager, packageName: String): String {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(packageName, 0)
            }
            pm.getApplicationLabel(info)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: packageName
    }
}
