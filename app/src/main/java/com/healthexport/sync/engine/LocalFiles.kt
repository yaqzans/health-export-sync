package com.healthexport.sync.engine

import android.content.Context
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** The engine's script, read once from the app's assets (engine/sheet-mock.js, engine/phone.js and Code.gs, copied there at build time). */
object EngineSource {
    @Volatile private var cached: String? = null

    fun load(context: Context): String = cached ?: synchronized(this) {
        cached ?: run {
            val a = context.assets
            fun read(name: String) = a.open("engine/$name").bufferedReader().use { it.readText() }
            JsEngine.joinSources(read("sheet-mock.js"), read("Code.gs"), read("phone.js")).also { cached = it }
        }
    }
}

/**
 * On-phone copy of the sheet as last written (gzip JSON from hesState) and the dashboard numbers (hesDashboard).
 * Writes go to a temp file first, so a killed app never leaves half a file.
 */
class LocalFiles(context: Context) {
    private val dir = File(context.filesDir, "engine").apply { mkdirs() }
    private val stateFile = File(dir, "state.json.gz")
    private val dashFile = File(dir, "dashboard.json")

    fun loadState(): String? = runCatching {
        if (!stateFile.exists()) null
        else GZIPInputStream(stateFile.inputStream().buffered()).bufferedReader().use { it.readText() }
    }.getOrNull()

    fun saveState(json: String) {
        val tmp = File(dir, "state.json.gz.tmp")
        GZIPOutputStream(tmp.outputStream().buffered()).bufferedWriter().use { it.write(json) }
        if (!tmp.renameTo(stateFile)) {
            stateFile.delete()
            tmp.renameTo(stateFile)
        }
    }

    fun loadDashboard(): String? = runCatching { if (dashFile.exists()) dashFile.readText() else null }.getOrNull()

    fun saveDashboard(json: String) {
        val tmp = File(dir, "dashboard.json.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(dashFile)) {
            dashFile.delete()
            tmp.renameTo(dashFile)
        }
    }

    /** A different sheet (or disconnect): the old local copy must not be pushed into it. */
    fun clear() {
        stateFile.delete()
        dashFile.delete()
    }

    val stateBytes: Long get() = if (stateFile.exists()) stateFile.length() else 0L
}
