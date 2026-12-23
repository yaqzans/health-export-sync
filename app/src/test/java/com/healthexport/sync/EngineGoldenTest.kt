package com.healthexport.sync

import com.healthexport.sync.engine.JsEngine
import com.healthexport.sync.engine.TzTable
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * The phone engine (real QuickJS, time zones from java.time) must produce exactly the tabs Code.gs produces in
 * the Node harness for the same rows. Golden files come from `node tests/gas/phone-test.js`.
 */
class EngineGoldenTest {
    private val root = File(System.getProperty("repoRoot") ?: "..")

    private fun source(): String = JsEngine.joinSources(
        File(root, "engine/sheet-mock.js").readText(),
        File(root, "google-apps-script/Code.gs").readText(),
        File(root, "engine/phone.js").readText()
    )

    private fun runGolden(name: String) = runBlocking {
        val golden = JSONObject(File(root, "tests/fixtures/golden-$name.json").readText())
        val input = golden.getJSONObject("input")
        val tz = input.getString("tz")
        val nowMs = input.getLong("nowMs")
        input.put("zones", JSONObject(TzTable.zonesJson(ZoneId.of(tz), nowMs)))

        val t0 = System.currentTimeMillis()
        JsEngine.create(source()).use { eng ->
            val open = JSONObject(eng.call("hesOpen", input.toString()))
            assertTrue(open.toString(), open.getBoolean("ok"))
            val ingest = JSONObject(eng.call("hesIngest", golden.getJSONObject("payload").toString()))
            assertTrue(ingest.toString(), ingest.getBoolean("ok"))
            val fin = JSONObject(eng.call("hesFinalize"))
            assertTrue(fin.toString(), fin.getBoolean("ok"))
            val tabs = JSONObject(eng.call("hesAllTabs"))
            val expected = golden.getJSONObject("tabs")
            assertEquals(expected.keySet().sorted(), tabs.keySet().sorted())
            for (tab in expected.keySet()) {
                val e = expected.getJSONArray(tab)
                val a = tabs.getJSONArray(tab)
                assertEquals("$tab row count", e.length(), a.length())
                for (i in 0 until e.length()) assertRow("$tab row ${i + 1}", e.getJSONArray(i), a.getJSONArray(i))
            }
            // the plan for a brand-new sheet covers every row, and the dashboard export parses
            val plan = JSONObject(eng.call("hesPlan"))
            assertTrue(plan.getJSONArray("updates").length() > 0)
            val dash = JSONObject(eng.call("hesDashboard"))
            assertTrue(dash.getJSONArray("daily").length() > 10)
            // "Copy for AI" gives the very text that sits in the sheet's LLM_Packet cell
            assertEquals(golden.getJSONObject("tabs").getJSONArray("LLM_Packet").getJSONArray(0).getString(0), dash.getJSONArray("packet").getJSONArray(0).getString(0))
            val state = eng.call("hesState")
            assertTrue(state.length > 1000)
        }
        println("golden $name: ${System.currentTimeMillis() - t0} ms")
    }

    private fun assertRow(label: String, e: JSONArray, a: JSONArray) {
        assertEquals("$label width", e.length(), a.length())
        for (j in 0 until e.length()) {
            val ev = e.get(j)
            val av = a.get(j)
            if (ev is Number && av is Number) {
                assertEquals("$label col ${j + 1}", ev.toDouble(), av.toDouble(), 0.0)
            } else {
                assertEquals("$label col ${j + 1}", ev.toString(), av.toString())
            }
        }
    }

    @Test
    fun dhakaMatchesCodeGs() = runGolden("dhaka")

    @Test
    fun newYorkAcrossDstMatchesCodeGs() = runGolden("newyork")

    /** Timing only, when runs/perf-fixture.json exists (HES_PERF_DAYS=365 node tests/gas/phone-test.js). */
    @Test
    fun perfFixtureIfPresent() = runBlocking {
        val f = File(root, "runs/perf-fixture.json")
        if (!f.exists()) return@runBlocking
        val fx = JSONObject(f.readText())
        val input = fx.getJSONObject("input")
        input.put("zones", JSONObject(TzTable.zonesJson(ZoneId.of(input.getString("tz")), input.getLong("nowMs"))))
        val payload = fx.getJSONObject("payload")
        val rows = payload.getJSONArray("rows")
        JsEngine.create(source()).use { eng ->
            var t = System.currentTimeMillis()
            eng.call("hesOpen", input.toString())
            // in 7-day sized pieces, like the app sends them
            var i = 0
            while (i < rows.length()) {
                val part = JSONArray()
                for (j in i until minOf(i + 4000, rows.length())) part.put(rows.get(j))
                eng.call("hesIngest", JSONObject().put("tz", input.getString("tz")).put("rows", part).toString())
                i += 4000
            }
            println("perf ingest ${rows.length()} rows: ${System.currentTimeMillis() - t} ms")
            t = System.currentTimeMillis(); eng.call("hesFinalize")
            println("perf finalize: ${System.currentTimeMillis() - t} ms")
            t = System.currentTimeMillis(); val plan = eng.call("hesPlan"); eng.call("hesCommit")
            println("perf plan+commit: ${System.currentTimeMillis() - t} ms, plan ${plan.length / 1024} KB")
            t = System.currentTimeMillis(); val state = eng.call("hesState")
            println("perf state: ${System.currentTimeMillis() - t} ms, ${state.length / 1024} KB")
            t = System.currentTimeMillis()
            JsEngine.create(source()).use { e2 ->
                e2.call("hesOpen", input.put("state", JSONObject(state)).toString())
                e2.call("hesFinalize")
                val p2 = JSONObject(e2.call("hesPlan"))
                println("perf reopen+finalize: ${System.currentTimeMillis() - t} ms, changed updates ${p2.getJSONArray("updates").length()}")
            }
        }
    }

    @Test
    fun tzTableMatchesJavaTime() {
        val zone = ZoneId.of("America/New_York")
        val json = JSONObject(TzTable.json(zone, 1735689600000L, 1798761600000L)) // 2025 to 2027
        val starts = json.getJSONArray("starts")
        assertEquals(4, starts.length()) // two DST changes a year
        assertEquals(-300, json.getInt("base"))
        assertEquals(-240, json.getJSONArray("offsets").getInt(0))
    }
}
