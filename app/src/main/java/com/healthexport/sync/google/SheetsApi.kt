package com.healthexport.sync.google

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Google refused the token (expired or access removed). The caller drops it and asks again once. */
class TokenRejectedException(message: String) : IOException(message)

/** The sheet is gone for this app: deleted, trashed, or no longer shared with it. */
class SheetMissingException(message: String) : Exception(message)

/** The user did not grant the Drive permission on Google's screen. */
class MissingPermissionException(message: String) : Exception(message)

/** Google's 10 million cell limit. */
class SheetFullException(message: String) : Exception(message)

data class TabInfo(val sheetId: Int, val title: String, val index: Int, val rows: Int, val cols: Int)
data class SheetMeta(val title: String, val timeZone: String, val tabs: List<TabInfo>) {
    fun tab(title: String) = tabs.firstOrNull { it.title == title }
}

/** Plain HTTPS calls to the Sheets and Drive APIs (no Google client library). */
class SheetsApi(private val client: OkHttpClient = defaultClient(), private val token: () -> String) {
    private val json = "application/json; charset=utf-8".toMediaType()

    suspend fun createSpreadsheet(title: String, timeZone: String, firstTab: String): Pair<String, String> {
        val body = JSONObject()
            .put("properties", JSONObject().put("title", title).put("timeZone", timeZone).put("locale", "en_US"))
            .put("sheets", JSONArray().put(JSONObject().put("properties", JSONObject().put("title", firstTab))))
        val res = call("POST", "$SHEETS/spreadsheets", body)
        val id = res.getString("spreadsheetId")
        // A private label on the file, so the app can find its sheet again after a reinstall
        runCatching {
            call("PATCH", "$DRIVE/files/$id", JSONObject().put("appProperties", JSONObject().put(APP_PROPERTY, "1")))
        }
        return id to res.optString("spreadsheetUrl", "https://docs.google.com/spreadsheets/d/$id/edit")
    }

    /**
     * Every spreadsheet this app created in the user's Drive, newest first. With drive.file, Google only lists the
     * app's own files, so this does not depend on the private label (adding it can fail) or on the name.
     */
    suspend fun ownSpreadsheets(): List<String> {
        val url = "$DRIVE/files".toHttpUrl().newBuilder()
            .addQueryParameter("q", "mimeType='application/vnd.google-apps.spreadsheet' and trashed=false")
            .addQueryParameter("orderBy", "createdTime desc")
            .addQueryParameter("fields", "files(id)")
            .addQueryParameter("pageSize", "20")
            .build().toString()
        val files = call("GET", url, null).optJSONArray("files") ?: return emptyList()
        return (0 until files.length()).map { files.getJSONObject(it).getString("id") }
    }

    suspend fun meta(id: String): SheetMeta {
        val url = "$SHEETS/spreadsheets/$id".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "properties(title,timeZone),sheets.properties(sheetId,title,index,gridProperties)")
            .build().toString()
        val res = call("GET", url, null)
        val tabs = mutableListOf<TabInfo>()
        val sheets = res.optJSONArray("sheets") ?: JSONArray()
        for (i in 0 until sheets.length()) {
            val p = sheets.getJSONObject(i).getJSONObject("properties")
            val g = p.optJSONObject("gridProperties") ?: JSONObject()
            tabs += TabInfo(p.getInt("sheetId"), p.getString("title"), p.optInt("index"), g.optInt("rowCount"), g.optInt("columnCount"))
        }
        val props = res.optJSONObject("properties") ?: JSONObject()
        return SheetMeta(props.optString("title"), props.optString("timeZone"), tabs)
    }

    /** Values of whole tabs as text the user sees (dates as shown), keyed by tab title. */
    suspend fun readTabs(id: String, titles: List<String>, formatted: Boolean): Map<String, JSONArray> {
        if (titles.isEmpty()) return emptyMap()
        val b = "$SHEETS/spreadsheets/$id/values:batchGet".toHttpUrl().newBuilder()
            .addQueryParameter("valueRenderOption", if (formatted) "FORMATTED_VALUE" else "UNFORMATTED_VALUE")
            .addQueryParameter("dateTimeRenderOption", "FORMATTED_STRING")
            .addQueryParameter("majorDimension", "ROWS")
        for (t in titles) b.addQueryParameter("ranges", quote(t))
        val res = call("GET", b.build().toString(), null)
        val out = linkedMapOf<String, JSONArray>()
        val ranges = res.optJSONArray("valueRanges") ?: JSONArray()
        for (i in 0 until ranges.length()) {
            out[titles[i]] = ranges.getJSONObject(i).optJSONArray("values") ?: JSONArray()
        }
        return out
    }

    /** True when the user moved the sheet to the Drive bin (the Sheets API still works on it, so check Drive). */
    suspend fun isTrashed(id: String): Boolean =
        call("GET", "$DRIVE/files/$id?fields=trashed", null).optBoolean("trashed", false)

    /** Email of the signed-in account (needs the email scope). */
    suspend fun userEmail(): String? =
        call("GET", "https://www.googleapis.com/oauth2/v3/userinfo", null).optString("email").ifBlank { null }

    /** Values of A1 ranges, in order (unformatted). */
    suspend fun readRanges(id: String, ranges: List<String>): List<JSONArray> {
        val b = "$SHEETS/spreadsheets/$id/values:batchGet".toHttpUrl().newBuilder()
            .addQueryParameter("valueRenderOption", "UNFORMATTED_VALUE")
        for (r in ranges) b.addQueryParameter("ranges", r)
        val res = call("GET", b.build().toString(), null).optJSONArray("valueRanges") ?: JSONArray()
        return (0 until res.length()).map { res.getJSONObject(it).optJSONArray("values") ?: JSONArray() }
    }

    suspend fun batchUpdate(id: String, requests: JSONArray) {
        if (requests.length() == 0) return
        call("POST", "$SHEETS/spreadsheets/$id:batchUpdate", JSONObject().put("requests", requests))
    }

    suspend fun clear(id: String, ranges: List<String>) {
        if (ranges.isEmpty()) return
        call("POST", "$SHEETS/spreadsheets/$id/values:batchClear", JSONObject().put("ranges", JSONArray(ranges)))
    }

    /** data: [{range, values}] written as-is (RAW: never parsed as formulas or dates). */
    suspend fun writeValues(id: String, data: JSONArray) {
        if (data.length() == 0) return
        call(
            "POST", "$SHEETS/spreadsheets/$id/values:batchUpdate",
            JSONObject().put("valueInputOption", "RAW").put("data", data)
        )
    }

    private suspend fun call(method: String, url: String, body: JSONObject?): JSONObject = withContext(Dispatchers.IO) {
        var attempt = 0
        while (true) {
            attempt++
            val req = Request.Builder().url(url)
                .header("Authorization", "Bearer ${token()}")
                .method(method, body?.toString()?.toRequestBody(json))
                .build()
            val (code, text) = try {
                client.newCall(req).execute().use { it.code to (it.body?.string().orEmpty()) }
            } catch (e: IOException) {
                if (attempt < MAX_TRIES) {
                    delay(backoff(attempt)); continue
                }
                throw IOException("No connection to Google (${e.message ?: "network error"}). Will retry.", e)
            }
            if (code in 200..299) return@withContext if (text.isBlank()) JSONObject() else JSONObject(text)

            val err = runCatching { JSONObject(text).optJSONObject("error") }.getOrNull()
            val status = err?.optString("status").orEmpty()
            val message = err?.optString("message").orEmpty()
            val reasons = buildString {
                err?.optJSONArray("errors")?.let { a -> for (i in 0 until a.length()) append(a.optJSONObject(i)?.optString("reason")).append(' ') }
                err?.optJSONArray("details")?.let { a -> for (i in 0 until a.length()) append(a.optJSONObject(i)?.optString("reason")).append(' ') }
            }
            android.util.Log.w("HES", "$method ${url.substringBefore('?')} -> $code $status $reasons $message")
            val rateLimited = reasons.contains("RateLimit", ignoreCase = true) || reasons.contains("RATE_LIMIT") ||
                message.contains("quota", ignoreCase = true)
            val apiOff = reasons.contains("SERVICE_DISABLED") || reasons.contains("accessNotConfigured") ||
                message.contains("has not been used", ignoreCase = true)
            when {
                code == 401 -> throw TokenRejectedException("Google did not accept the sign-in ($message).")
                // The token lacks a permission (the user unticked it on Google's screen): only signing in again fixes it
                code == 403 && (reasons.contains("SCOPE_INSUFFICIENT") || message.contains("insufficient authentication scopes", true)) ->
                    throw MissingPermissionException("Google access to your sheet was not allowed. Sign in again and tick every box.")
                code == 404 -> throw SheetMissingException("Your sheet was not found. It may have been deleted.")
                code == 429 || code >= 500 || status == "RESOURCE_EXHAUSTED" || (code == 403 && rateLimited) -> {
                    if (attempt < MAX_TRIES) {
                        delay(backoff(attempt)); continue
                    }
                    throw IOException("Google is busy (HTTP $code). Will retry.")
                }
                code == 403 && apiOff -> throw IllegalStateException(
                    "Google Sheets access is not switched on for this app yet (developer setup). Please report this."
                )
                code == 403 -> throw SheetMissingException(
                    "This app can no longer open your sheet (${message.ifBlank { "permission denied" }})."
                )
                code == 400 && message.contains("10000000") ->
                    throw SheetFullException("Your sheet reached Google's 10 million cell limit.")
                else -> throw IllegalStateException("Google Sheets error $code: ${message.ifBlank { text.take(200) }}")
            }
        }
        @Suppress("UNREACHABLE_CODE")
        JSONObject()
    }

    private fun backoff(attempt: Int): Long = minOf(30_000L, 1_000L shl attempt) + (0..750).random()

    companion object {
        private const val SHEETS = "https://sheets.googleapis.com/v4"
        private const val DRIVE = "https://www.googleapis.com/drive/v3"
        private const val MAX_TRIES = 5

        private fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        const val APP_PROPERTY = "healthExportSyncSheet"

        /** A1 notation for a whole tab: 'My tab' with quotes doubled. */
        fun quote(title: String) = "'" + title.replace("'", "''") + "'"
    }
}
