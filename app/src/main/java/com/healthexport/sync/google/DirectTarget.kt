package com.healthexport.sync.google

import android.content.Context
import com.healthexport.sync.data.HealthRow
import com.healthexport.sync.data.SheetTarget
import com.healthexport.sync.data.SyncPrefs
import com.healthexport.sync.data.UploadResult
import com.healthexport.sync.engine.EngineSource
import com.healthexport.sync.engine.JsEngine
import com.healthexport.sync.engine.LocalFiles
import com.healthexport.sync.engine.TzTable
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId

/** The user has to sign in with Google again (access removed, password changed, account gone). */
class SignInNeededException(message: String) : Exception(message)

/**
 * Sign-in route: the sheet's summary code runs on the phone (JsEngine) over a local copy of the sheet,
 * and only the cells that changed are written through the Sheets API. Opened once per sync run.
 */
class DirectTarget(private val context: Context, private val prefs: SyncPrefs) : SheetTarget {
    override val finalizeEveryRun = true

    private var token: String? = null
    private val api = SheetsApi { token ?: throw TokenRejectedException("not signed in") }
    private val files = LocalFiles(context)
    private var engine: JsEngine? = null
    private val sheetId get() = prefs.sheetId

    private suspend fun fetchToken(): String =
        when (val r = GoogleAuth.authorize(context, prefs.googleEmail.ifBlank { null })) {
            is GoogleAuth.Result.Token -> {
                if (!r.email.isNullOrBlank()) prefs.googleEmail = r.email
                r.accessToken
            }
            GoogleAuth.Result.DriveNotTicked -> throw SignInNeededException(
                "Google access to your sheet is missing. Open the app, tap Sign in again and tick the Google Drive box."
            )
            is GoogleAuth.Result.NeedsUser -> throw SignInNeededException(
                "Google needs you to sign in again. Open the app and tap Sign in with Google."
            )
        }

    /** Runs [block] with a token; if Google rejects it, gets a fresh one and tries once more. */
    private suspend fun <T> withGoogle(block: suspend () -> T): T {
        if (token == null) token = fetchToken()
        return try {
            block()
        } catch (e: TokenRejectedException) {
            token?.let { GoogleAuth.clearToken(context, it) }
            token = fetchToken()
            try {
                block()
            } catch (again: TokenRejectedException) {
                throw SignInNeededException("Google refused access to your sheet. Open the app and sign in again.")
            }
        }
    }

    /** Saves the app to believe first in My_Notes, where it survives a reinstall. Blank = no preference. */
    suspend fun saveTrustFirst(app: String) {
        val rows = withGoogle { api.readRanges(sheetId, listOf("My_Notes!A1:C500")) }.firstOrNull() ?: JSONArray()
        check(rows.length() > 0) { "Your sheet has no My_Notes tab yet. Tap Sync now first." }
        withGoogle { api.writeValues(sheetId, trustFirstWrite(rows, app)) }
    }

    private suspend fun open(): JsEngine {
        engine?.let { return it }
        require(sheetId.isNotBlank()) { "No sheet yet. Open the app and tap Sign in with Google." }
        val zone = ZoneId.systemDefault()
        val meta = withGoogle { api.meta(sheetId) }
        if (runCatching { withGoogle { api.isTrashed(sheetId) } }.getOrDefault(false)) {
            throw SheetMissingException("Your sheet is in the Google Drive bin. Restore it from the bin, or make a new one.")
        }
        if (meta.timeZone != zone.id) runCatching {
            // Cosmetic only (the summaries use the phone's zone): never let it stop a sync
            withGoogle {
                api.batchUpdate(sheetId, JSONArray().put(JSONObject().put("updateSpreadsheetProperties", JSONObject()
                    .put("properties", JSONObject().put("timeZone", zone.id)).put("fields", "timeZone"))))
            }
        }

        val state = files.loadState()
        val onSheet = meta.tabs.map { it.title }.toSet()
        val sheetTabs = JSONObject()
        // The tabs people type into are always read fresh, so their edits are kept
        val userTabs = USER_TABS.filter { it in onSheet }
        if (userTabs.isNotEmpty()) {
            withGoogle { api.readTabs(sheetId, userTabs, formatted = true) }.forEach { (k, v) -> sheetTabs.put(k, v) }
        }
        var missing = JSONArray()
        if (state == null) {
            // No local copy (new phone, reinstall, cleared data): take over what the sheet already has
            // Only the raw data tabs: the summary tabs are rebuilt from them, and a tab the user made stays theirs
            val raw = meta.tabs.map { it.title }.filter { it in RAW_TABS }
            if (raw.isNotEmpty()) {
                withGoogle { api.readTabs(sheetId, raw, formatted = false) }.forEach { (k, v) -> sheetTabs.put(k, v) }
            }
        } else {
            // Tab names from the saved copy, without parsing the whole (large) file
            val local = Regex("\\{\"name\":\"((?:[^\"\\\\]|\\\\.)*)\",\"maxRows\"").findAll(state)
                .map { JSONObject("{\"n\":\"${it.groupValues[1]}\"}").getString("n") }.toList()
            missing = JSONArray(local.filter { it !in onSheet })
        }

        val input = StringBuilder()
            .append("{\"tz\":").append(JSONObject.quote(zone.id))
            .append(",\"zones\":").append(TzTable.zonesJson(zone))
            .append(",\"state\":").append(state ?: "null")
            .append(",\"sheetTabs\":").append(sheetTabs.toString())
            .append(",\"missingTabs\":").append(missing.toString())
            .append('}').toString()
        val e = JsEngine.create(EngineSource.load(context))
        try {
            val res = JSONObject(e.call("hesOpen", input))
            check(res.optBoolean("ok")) { "Could not load the local copy of your sheet." }
        } catch (t: Throwable) {
            e.close()
            throw t
        }
        if (state != null) verifyEnds(e, meta)
        engine = e
        return e
    }

    /**
     * The local copy assumes the sheet looks as it was last written. If someone cleared a tab, deleted rows or
     * restored an old version, the tab's last row no longer matches: write that tab again in full.
     */
    private suspend fun verifyEnds(e: JsEngine, meta: SheetMeta) {
        val onSheet = meta.tabs.map { it.title }.toSet()
        val ends = JSONArray(e.call("hesTabEnds"))
        data class Check(val name: String, val lastRow: Int, val first: String, val header: JSONArray)
        val checks = mutableListOf<Check>()
        for (i in 0 until ends.length()) {
            val t = ends.getJSONObject(i)
            val name = t.getString("name")
            if (name !in APP_TABS || name !in onSheet) continue
            checks += Check(name, t.getInt("lastRow"), t.opt("first").toString(), t.optJSONArray("header") ?: JSONArray())
        }
        if (checks.isEmpty()) return
        // A tab with fewer rows than our data had rows deleted by hand: rewrite it without asking for rows that are gone
        val stale = mutableListOf<String>()
        checks.removeAll { c -> ((meta.tab(c.name)?.rows ?: 0) < c.lastRow).also { if (it) stale += c.name } }
        // Per tab: its header row, and its last row plus the row after it
        val ranges = checks.flatMap { c -> listOf("${SheetsApi.quote(c.name)}!1:1", "${SheetsApi.quote(c.name)}!A${c.lastRow}:A${minOf(c.lastRow + 1, meta.tab(c.name)?.rows ?: c.lastRow)}") }
        val got = if (ranges.isEmpty()) emptyList()
        else runCatching { withGoogle { api.readRanges(sheetId, ranges) } }.getOrNull() ?: return
        fun same(a: String, b: String) = a == b || (a.toDoubleOrNull() != null && a.toDoubleOrNull() == b.toDoubleOrNull())
        checks.forEachIndexed { i, c ->
            val head = got.getOrNull(2 * i)?.optJSONArray(0) ?: JSONArray()
            val tail = got.getOrNull(2 * i + 1) ?: JSONArray()
            val last = tail.optJSONArray(0)?.opt(0)?.toString().orEmpty()
            val after = tail.optJSONArray(1)?.opt(0)?.toString().orEmpty()
            // A column inserted or deleted by hand shifts the header; rows removed, added or sorted move the last row
            // Extra columns the user added to the right are fine; only the app's own header cells must match
            var headOk = true
            for (j in 0 until c.header.length()) if (!same(head.opt(j)?.toString().orEmpty(), c.header.opt(j)?.toString().orEmpty())) headOk = false
            if (!headOk || !same(last, c.first) || after.isNotEmpty()) stale += c.name
        }
        if (stale.isEmpty()) return
        // Rewritten in full on the next push: clear the whole tab first, so nothing shifted or extra is left behind
        // Clear only the app's columns, so anything the user keeps to the right survives
        val widths = checks.associate { it.name to it.header.length() } + ends.let { a ->
            (0 until a.length()).associate { a.getJSONObject(it).getString("name") to (a.getJSONObject(it).optJSONArray("header")?.length() ?: 1) }
        }
        runCatching { withGoogle { api.clear(sheetId, stale.map { "${SheetsApi.quote(it)}!A:${columnLetter(widths[it] ?: 26)}" }) } }
        e.call("hesForget", JSONArray(stale).toString())
    }

    override suspend fun upload(rows: List<HealthRow>, onProgress: (Int, Int) -> Unit): UploadResult {
        val e = open()
        var inserted = 0
        var updated = 0
        var sent = 0
        for (part in rows.chunked(INGEST_BATCH)) {
            val payload = JSONObject()
                .put("tz", ZoneId.systemDefault().id)
                .put("rows", JSONArray().apply { part.forEach { put(it.toJson()) } })
            val res = JSONObject(e.call("hesIngest", payload.toString()))
            if (!res.optBoolean("ok")) {
                val err = res.optString("error", "unknown error")
                if (err.contains("10 million")) throw SheetFullException(err)
                throw IllegalStateException(err)
            }
            inserted += res.optInt("inserted")
            updated += res.optInt("updated")
            sent += part.size
            onProgress(sent, rows.size)
        }
        push()
        return UploadResult(uploadedCount = rows.size, insertedCount = inserted, updatedCount = updated)
    }

    override suspend fun finalize(onProgress: (String) -> Unit) {
        val e = open()
        onProgress("Working out your summaries...")
        val res = JSONObject(e.call("hesFinalize"))
        check(res.optBoolean("ok")) { "Could not build the summary tabs." }
        onProgress("Updating your sheet...")
        push()
        files.saveDashboard(e.call("hesDashboard"))
    }

    /** Writes what changed, then makes it the new baseline and saves the local copy. */
    private suspend fun push() {
        val e = engine ?: return
        val plan = e.call("hesPlan")
        // Inside the retry: after a token refresh the plan is rebuilt against the sheet as it is now
        withGoogle {
            val meta = api.meta(sheetId)
            val steps = SheetPusher.build(plan, meta.tabs.associateBy { it.title })
            if (!steps.isEmpty) SheetPusher.apply(api, sheetId, steps)
        }
        e.call("hesCommit")
        files.saveState(e.call("hesState"))
    }

    override fun close() {
        engine?.close()
        engine = null
    }

    companion object {
        val USER_TABS = listOf("My_Notes", "Events")

        /** Raw data tabs (Code.gs RAW_TABS): the only ones read back after a reinstall. */
        val RAW_TABS = setOf("Activity", "Sleep", "Vitals", "BodyMeasurements", "Nutrition", "CycleTracking")

        /** Tabs the app writes (Code.gs OUTPUT_ORDER minus the user tabs, plus RAW_TABS). Anything else is the user's. */
        val APP_TABS = setOf(
            "START_HERE_for_AI", "LLM_Packet", "Current_State", "Weekly_Summary", "Daily_Summary", "Workouts",
            "Insights", "Data_Health", "Activity", "Sleep", "Vitals", "BodyMeasurements", "Nutrition", "CycleTracking"
        )

        /** Changes the value beside Trust_first, or adds that row under the last one. No other cell is touched. */
        internal fun trustFirstWrite(rows: JSONArray, app: String): JSONArray {
            val at = (0 until rows.length()).firstOrNull { rows.optJSONArray(it)?.optString(0).orEmpty().trim().equals("Trust_first", true) }
            val write = if (at != null) JSONObject().put("range", "My_Notes!B${at + 1}").put("values", JSONArray().put(JSONArray().put(app)))
            else JSONObject().put("range", "My_Notes!A${rows.length() + 1}:B${rows.length() + 1}")
                .put("values", JSONArray().put(JSONArray().put("Trust_first").put(app)))
            return JSONArray().put(write)
        }

        /** 1 -> A, 26 -> Z, 27 -> AA. */
        fun columnLetter(n: Int): String {
            var x = n.coerceAtLeast(1)
            val sb = StringBuilder()
            while (x > 0) {
                val r = (x - 1) % 26
                sb.insert(0, ('A' + r))
                x = (x - 1) / 26
            }
            return sb.toString()
        }
        private const val INGEST_BATCH = 2000
    }
}
