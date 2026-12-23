package com.healthexport.sync.update

import com.healthexport.sync.data.SyncPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** The app is not on the Play Store, so it looks on GitHub itself, at most once a day. It sends nothing about the user. */
object UpdateCheck {
    const val DOWNLOAD_URL = "https://github.com/yaqzans/health-export-sync/releases/latest/download/HealthExportSync.apk"
    private const val LATEST_URL = "https://api.github.com/repos/yaqzans/health-export-sync/releases/latest"
    private const val DAY_MS = 86_400_000L

    /** Quietly does nothing when offline or when GitHub does not answer. */
    suspend fun refresh(prefs: SyncPrefs, nowMs: Long = System.currentTimeMillis()) {
        if (nowMs - prefs.updateCheckedMs in 0 until DAY_MS) return
        val tag = withContext(Dispatchers.IO) {
            runCatching {
                val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
                client.newCall(Request.Builder().url(LATEST_URL).build()).execute().use {
                    if (it.isSuccessful) JSONObject(it.body?.string().orEmpty()).getString("tag_name") else null
                }
            }.getOrNull()
        } ?: return
        prefs.latestVersion = tag.removePrefix("v")
        prefs.updateCheckedMs = nowMs
    }

    /** "2.10.0" is newer than "2.9.1"; anything that is not a plain version number never is. */
    fun isNewer(latest: String, installed: String): Boolean {
        val a = parts(latest) ?: return false
        val b = parts(installed) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = (a.getOrNull(i) ?: 0) - (b.getOrNull(i) ?: 0)
            if (d != 0) return d > 0
        }
        return false
    }

    private fun parts(v: String): List<Int>? = v.trim().split(".").map { it.toIntOrNull() ?: return null }
}
