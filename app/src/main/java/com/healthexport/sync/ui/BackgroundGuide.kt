package com.healthexport.sync.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Some phone brands stop background apps harder than Android itself. Per brand: what to switch on, and the
 * settings screens to try opening (they move between versions, so each is tried in turn, then app info).
 */
object BackgroundGuide {
    data class Guide(val brand: String, val steps: List<String>, val screens: List<ComponentName>)

    private fun c(pkg: String, cls: String) = ComponentName(pkg, cls)

    fun forThisPhone(): Guide {
        val m = (Build.MANUFACTURER ?: "").lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> Guide(
                "Xiaomi / Redmi / POCO",
                listOf(
                    "Turn on Autostart for Health Export Sync.",
                    "Battery saver for this app: choose No restrictions.",
                    "In Recent apps, pull the app down to lock it so cleaning does not close it."
                ),
                listOf(c("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
            )
            m.contains("huawei") || m.contains("honor") -> Guide(
                "Huawei / Honor",
                listOf(
                    "Battery > App launch: find Health Export Sync and switch it to Manage manually.",
                    "Leave Auto-launch, Secondary launch and Run in background all on."
                ),
                listOf(
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                    c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
                    c("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
                )
            )
            m.contains("oppo") || m.contains("realme") || m.contains("oneplus") -> Guide(
                "OPPO / realme / OnePlus",
                listOf(
                    "Allow Auto launch (or Auto-start) for Health Export Sync.",
                    "Battery usage for this app: Allow background activity."
                ),
                listOf(
                    c("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                    c("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                    c("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                    c("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity")
                )
            )
            m.contains("vivo") || m.contains("iqoo") -> Guide(
                "vivo / iQOO",
                listOf(
                    "Allow Autostart (Background startup) for Health Export Sync.",
                    "Battery > Background power consumption: allow this app."
                ),
                listOf(
                    c("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                    c("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")
                )
            )
            m.contains("samsung") -> Guide(
                "Samsung",
                listOf(
                    "Settings > Battery > Background usage limits: make sure the app is not in Sleeping or Deep sleeping apps.",
                    "App info > Battery: choose Unrestricted."
                ),
                listOf(c("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"))
            )
            else -> Guide(
                Build.MANUFACTURER?.replaceFirstChar { it.uppercase() } ?: "Your phone",
                listOf("App info > Battery: choose Unrestricted (or Don't optimise)."),
                emptyList()
            )
        }
    }

    fun ignoringBatteryOptimizations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    /** Android's own "let this app run in the background" prompt. */
    fun openBatteryPrompt(context: Context) {
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(direct) }.onFailure { openAppInfo(context) }
    }

    /** The brand's own screen if one opens, else app info. */
    fun openBrandScreen(context: Context, guide: Guide) {
        for (cn in guide.screens) {
            val ok = runCatching {
                context.startActivity(Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (ok) return
        }
        openAppInfo(context)
    }

    fun openAppInfo(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
