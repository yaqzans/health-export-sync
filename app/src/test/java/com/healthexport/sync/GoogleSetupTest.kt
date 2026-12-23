package com.healthexport.sync

import com.healthexport.sync.google.DirectTarget
import com.healthexport.sync.google.GoogleSetup
import com.healthexport.sync.google.SheetsApi
import com.healthexport.sync.google.TokenRejectedException
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Which sheet the app carries on with, against a pretend Google Drive. */
class GoogleSetupTest {
    private val calls = mutableListOf<String>()

    /** sheets: id -> "ok", "bin", "gone" or "refused" (a passing error); listed: what Drive's search returns. */
    private fun api(sheets: Map<String, String>, listed: List<String>, dataHealth: String = "[]") = SheetsApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            calls += chain.request().method + " " + url.encodedPath
            val path = url.encodedPath
            val (code, body) = when {
                path.endsWith("/files") -> {
                    // Must not depend on the private label, and must skip the bin
                    val q = url.queryParameter("q")!!
                    assertTrue(q, q.contains("spreadsheet") && q.contains("trashed=false") && !q.contains("appProperties"))
                    assertEquals("createdTime desc", url.queryParameter("orderBy"))
                    200 to """{"files":[${listed.joinToString(",") { """{"id":"$it"}""" }}]}"""
                }
                path.endsWith("values:batchGet") -> 200 to """{"valueRanges":[{"values":$dataHealth}]}"""
                else -> when (sheets[path.substringAfterLast('/')]) {
                    "ok" -> 200 to """{"trashed":false,"properties":{"title":"x","timeZone":"UTC"},"sheets":[]}"""
                    "bin" -> 200 to """{"trashed":true,"properties":{"title":"x","timeZone":"UTC"},"sheets":[]}"""
                    "refused" -> 401 to "{}"
                    else -> 404 to "{}"
                }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
    ) { "token" }

    private fun pick(sheets: Map<String, String>, listed: List<String>, current: String? = null) =
        runBlocking { GoogleSetup.existingSheet(api(sheets, listed), current) }

    @Test fun reinstallFindsTheOldSheet() = assertEquals("old", pick(mapOf("old" to "ok"), listOf("old")))

    @Test fun firstEverInstallFindsNothing() = assertNull(pick(emptyMap(), emptyList()))

    @Test fun keepsTheSheetInUse() = assertEquals("mine", pick(mapOf("mine" to "ok", "newer" to "ok"), listOf("newer", "mine"), "mine"))

    @Test fun binnedOrDeletedSheetsAreSkipped() {
        assertEquals("b", pick(mapOf("a" to "bin", "b" to "ok"), listOf("a", "gone", "b")))
        assertNull(pick(mapOf("a" to "bin"), listOf("a"), "a"))
    }

    @Test fun aPassingErrorNeverMeansNoSheet() {
        for (current in listOf(null, "old")) {
            try {
                pick(mapOf("old" to "refused"), listOf("old"), current)
                fail("must not report 'no sheet', that would create a second one")
            } catch (_: TokenRejectedException) {
            }
        }
        assertTrue(calls.none { it.startsWith("POST") })
    }

    @Test fun readsTheLastSyncFromTheSheet() {
        val rows = """[["Tab","Source"],["Activity","x"],[],["Last sync received","2026-09-20 09:41"],["Rows inserted in last sync","4"]]"""
        val got = runBlocking { GoogleSetup.lastSync(api(emptyMap(), emptyList(), rows), "s") }
        assertEquals(LocalDateTime.of(2026, 9, 20, 9, 41).atZone(ZoneId.systemDefault()).toInstant(), got)
        assertNull(runBlocking { GoogleSetup.lastSync(api(emptyMap(), emptyList()), "s") })
    }

    @Test fun trustFirstTouchesOnlyItsOwnCell() {
        fun check(expected: String, rows: String, app: String) =
            assertTrue(DirectTarget.trustFirstWrite(JSONArray(rows), app).similar(JSONArray(expected)))
        // The row exists: only its value changes
        check("""[{"range":"My_Notes!B3","values":[["a.b"]]}]""", """[["Key","Value"],["Age",23],["trust_first","x","help"]]""", "a.b")
        // An older sheet without the row: added below the last one, blank rows in between left alone
        check("""[{"range":"My_Notes!A5:B5","values":[["Trust_first","a.b"]]}]""", """[["Key","Value"],["Age",23],[],["Diet"]]""", "a.b")
        check("""[{"range":"My_Notes!B2","values":[[""]]}]""", """[["Key"],["Trust_first"]]""", "")
    }

    @Test fun fillsTheGapButStaysWithinAYear() {
        val now = Instant.parse("2026-12-23T12:00:00Z")
        fun ago(days: Long) = now.minus(Duration.ofDays(days))
        assertEquals(ago(90).toEpochMilli(), GoogleSetup.resumeFrom(ago(90), now))
        assertEquals(ago(30).toEpochMilli(), GoogleSetup.resumeFrom(ago(2), now))
        assertEquals(ago(30).toEpochMilli(), GoogleSetup.resumeFrom(null, now))
        assertEquals(ago(365).toEpochMilli(), GoogleSetup.resumeFrom(ago(800), now))
    }
}
