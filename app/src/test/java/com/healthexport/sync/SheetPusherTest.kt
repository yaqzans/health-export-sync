package com.healthexport.sync

import com.healthexport.sync.google.SheetPusher
import com.healthexport.sync.google.TabInfo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetPusherTest {
    private fun tab(name: String, rows: Int = 10, cols: Int = 3, isNew: Boolean = false, meta: String = "{}", index: Int = 0) =
        """{"name":${JSONObject.quote(name)},"index":$index,"rows":$rows,"cols":$cols,"meta":$meta,"isNew":$isNew}"""

    private fun plan(tabs: List<String> = emptyList(), updates: List<String> = emptyList(), clears: List<String> = emptyList()) =
        """{"tabs":[${tabs.joinToString(",")}],"updates":[${updates.joinToString(",")}],"clears":[${clears.joinToString(",")}]}"""

    private fun requests(a: JSONArray) = (0 until a.length()).map { a.getJSONObject(it) }
    private fun kinds(a: JSONArray) = requests(a).map { it.keys().next() }

    private fun grid(rows: Int, cols: Int, start: Int = 2, tabName: String = "Daily_Summary"): String {
        val row = (1..cols).joinToString(",", "[", "]")
        val vals = (1..rows).joinToString(",", "[", "]") { row }
        return """{"tab":"$tabName","row":$start,"values":$vals}"""
    }

    @Test fun emptyPlanIsEmpty() {
        val s = SheetPusher.build(plan(), emptyMap())
        assertTrue(s.isEmpty)
        assertTrue(s.newTabs.isEmpty())
    }

    @Test fun newTabGetsAddSheetWithFreshIdAndFormattingUsesIt() {
        val existing = mapOf("Other" to TabInfo(5, "Other", 0, 100, 5), "X" to TabInfo(42, "X", 1, 100, 5))
        val meta = """{"frozen":1,"boldHeader":true,"wrap":true,"colWidths":{"1":950}}"""
        val s = SheetPusher.build(plan(listOf(tab("Daily_Summary", 50, 8, true, meta, 2))), existing)
        assertEquals(listOf("Daily_Summary"), s.newTabs)
        val reqs = requests(s.structure)
        val add = reqs.single { it.has("addSheet") }.getJSONObject("addSheet").getJSONObject("properties")
        val id = add.getInt("sheetId")
        assertTrue("id must exceed existing ids", id > 42)
        assertEquals("Daily_Summary", add.getString("title"))
        assertEquals(2, add.getInt("index"))
        assertEquals(50, add.getJSONObject("gridProperties").getInt("rowCount"))
        assertEquals(8, add.getJSONObject("gridProperties").getInt("columnCount"))
        assertEquals(1, add.getJSONObject("gridProperties").getInt("frozenRowCount"))
        val fmt = reqs.filter { !it.has("addSheet") }
        assertEquals(3, fmt.size) // bold, wrap, width
        for (r in fmt) {
            val key = r.keys().next()
            assertEquals(id, r.getJSONObject(key).getJSONObject("range").getInt("sheetId"))
        }
        assertEquals("addSheet", kinds(s.structure).first())
    }

    @Test fun newTabIdsAreUniqueAcrossTabs() {
        val s = SheetPusher.build(plan(listOf(tab("A"), tab("B"), tab("C"))), mapOf("Z" to TabInfo(7, "Z", 0, 1, 1)))
        val ids = requests(s.structure).map { it.getJSONObject("addSheet").getJSONObject("properties").getInt("sheetId") }
        assertEquals(3, ids.toSet().size)
        assertTrue(ids.all { it > 7 })
    }

    @Test fun newTabInEmptySpreadsheetStillGetsId() {
        val s = SheetPusher.build(plan(listOf(tab("A"))), emptyMap())
        assertEquals(1, s.structure.length())
        assertTrue(requests(s.structure)[0].getJSONObject("addSheet").getJSONObject("properties").getInt("sheetId") > 0)
    }

    @Test fun existingTabIsNewGetsFormattingNoAddSheet() {
        val meta = """{"frozen":1,"boldHeader":true}"""
        val s = SheetPusher.build(plan(listOf(tab("Sheet1", 10, 3, true, meta))), mapOf("Sheet1" to TabInfo(0, "Sheet1", 0, 10, 3)))
        val k = kinds(s.structure)
        assertFalse(k.contains("addSheet"))
        assertEquals(listOf("updateSheetProperties", "repeatCell"), k)
        assertTrue(s.newTabs.isEmpty())
        assertEquals(0, requests(s.structure)[1].getJSONObject("repeatCell").getJSONObject("range").getInt("sheetId"))
    }

    @Test fun existingTabNotNewGetsNoFormatting() {
        val s = SheetPusher.build(plan(listOf(tab("T", 10, 3, false, """{"frozen":1,"boldHeader":true}"""))), mapOf("T" to TabInfo(1, "T", 0, 10, 3)))
        assertTrue(s.isEmpty)
    }

    @Test fun resizeOnlyWhenDifferent() {
        val same = SheetPusher.build(plan(listOf(tab("T", 10, 3))), mapOf("T" to TabInfo(1, "T", 0, 10, 3)))
        assertEquals(0, same.structure.length())
        val diff = SheetPusher.build(plan(listOf(tab("T", 20, 3))), mapOf("T" to TabInfo(1, "T", 0, 10, 3)))
        assertEquals(1, diff.structure.length())
        val gp = requests(diff.structure)[0].getJSONObject("updateSheetProperties").getJSONObject("properties").getJSONObject("gridProperties")
        assertEquals(20, gp.getInt("rowCount"))
        assertEquals(3, gp.getInt("columnCount"))
    }

    @Test fun regularTabRowsMayShrink() {
        val s = SheetPusher.build(plan(listOf(tab("Daily_Summary", 5, 3))), mapOf("Daily_Summary" to TabInfo(1, "x", 0, 100, 3)))
        val gp = requests(s.structure)[0].getJSONObject("updateSheetProperties").getJSONObject("properties").getJSONObject("gridProperties")
        assertEquals(5, gp.getInt("rowCount"))
    }

    @Test fun userTabsNeverShrinkRows() {
        for (name in listOf("My_Notes", "Events")) {
            val s = SheetPusher.build(plan(listOf(tab(name, 5, 3))), mapOf(name to TabInfo(1, name, 0, 100, 3)))
            assertTrue(name, s.structure.length() == 0)
        }
        val grow = SheetPusher.build(plan(listOf(tab("My_Notes", 200, 3))), mapOf("My_Notes" to TabInfo(1, "My_Notes", 0, 100, 3)))
        val gp = requests(grow.structure)[0].getJSONObject("updateSheetProperties").getJSONObject("properties").getJSONObject("gridProperties")
        assertEquals(200, gp.getInt("rowCount"))
    }

    @Test fun columnsNeverShrink() {
        val s = SheetPusher.build(plan(listOf(tab("T", 10, 3))), mapOf("T" to TabInfo(1, "T", 0, 10, 12)))
        assertEquals(0, s.structure.length())
        val g = SheetPusher.build(plan(listOf(tab("T", 10, 15))), mapOf("T" to TabInfo(1, "T", 0, 10, 12)))
        val gp = requests(g.structure)[0].getJSONObject("updateSheetProperties").getJSONObject("properties").getJSONObject("gridProperties")
        assertEquals(15, gp.getInt("columnCount"))
    }

    @Test fun eventsGetsDateFormatOnCreate() {
        val s = SheetPusher.build(plan(listOf(tab("Events", 10, 4, true))), emptyMap())
        val dates = requests(s.structure).filter {
            it.optJSONObject("repeatCell")?.getJSONObject("cell")?.getJSONObject("userEnteredFormat")?.has("numberFormat") == true
        }
        assertEquals(1, dates.size)
        assertEquals("DATE", dates[0].getJSONObject("repeatCell").getJSONObject("cell").getJSONObject("userEnteredFormat").getJSONObject("numberFormat").getString("type"))
    }

    @Test fun otherTabsHaveNoDateFormat() {
        val s = SheetPusher.build(plan(listOf(tab("Daily_Summary", 10, 4, true))), emptyMap())
        assertEquals(1, s.structure.length()) // just addSheet
    }

    @Test fun apostropheTabNamesAreQuoted() {
        val s = SheetPusher.build(plan(updates = listOf("""{"tab":"It's","row":5,"values":[[1]]}"""),
            clears = listOf("""{"tab":"It's","from":3,"to":9}""")), emptyMap())
        assertEquals(listOf("'It''s'!3:9"), s.clears)
        assertEquals("'It''s'!A5", s.writes[0].getJSONObject(0).getString("range"))
    }

    @Test fun plainTabClearAndWriteRanges() {
        val s = SheetPusher.build(plan(updates = listOf("""{"tab":"Daily_Summary","row":2,"values":[[1,2]]}"""),
            clears = listOf("""{"tab":"Daily_Summary","from":10,"to":20}""")), emptyMap())
        assertEquals(listOf("'Daily_Summary'!10:20"), s.clears)
        assertEquals("'Daily_Summary'!A2", s.writes[0].getJSONObject(0).getString("range"))
        assertFalse(s.isEmpty)
    }

    @Test fun smallUpdatesShareOneBatch() {
        val s = SheetPusher.build(plan(updates = listOf(grid(10, 5), grid(10, 5, 2, "B"))), emptyMap())
        assertEquals(1, s.writes.size)
        assertEquals(2, s.writes[0].length())
    }

    @Test fun largeUpdateIsSplitWithCorrectOffsets() {
        val s = SheetPusher.build(plan(updates = listOf(grid(40000, 9, 2))), emptyMap())
        val parts = s.writes.flatMap { b -> (0 until b.length()).map { b.getJSONObject(it) } }
        assertEquals(listOf(2, 6668, 13334, 20000, 26666, 33332, 39998).map { "'Daily_Summary'!A$it" }, parts.map { it.getString("range") })
        assertEquals(40000, parts.sumOf { it.getJSONArray("values").length() })
        assertEquals(6666, parts[0].getJSONArray("values").length())
        for (b in s.writes) {
            var cells = 0
            for (i in 0 until b.length()) {
                val v = b.getJSONObject(i).getJSONArray("values")
                cells += v.length() * v.getJSONArray(0).length()
            }
            assertTrue("batch has $cells cells", cells <= 60_000)
        }
    }

    @Test fun batchBoundaryExactly60000IsOneBatch() {
        val s = SheetPusher.build(plan(updates = listOf(grid(6000, 10, 2))), emptyMap())
        assertEquals(1, s.writes.size)
        val t = SheetPusher.build(plan(updates = listOf(grid(6001, 10, 2))), emptyMap())
        assertEquals(2, t.writes.size)
        val ranges = t.writes.flatMap { b -> (0 until b.length()).map { b.getJSONObject(it).getString("range") } }
        assertEquals(listOf("'Daily_Summary'!A2", "'Daily_Summary'!A6002"), ranges)
    }

    @Test fun twoMediumUpdatesDoNotShareOverLimitBatch() {
        val s = SheetPusher.build(plan(updates = listOf(grid(3000, 10, 2), grid(4000, 10, 2, "B"))), emptyMap())
        assertEquals(2, s.writes.size)
    }

    @Test fun updateWithEmptyValuesWritesNothing() {
        val s = SheetPusher.build(plan(updates = listOf("""{"tab":"T","row":2,"values":[]}""")), emptyMap())
        assertTrue(s.isEmpty)
    }

    @Test fun zeroRowsClampedToOne() {
        val s = SheetPusher.build(plan(listOf(tab("T", 0, 0))), emptyMap())
        val gp = requests(s.structure)[0].getJSONObject("addSheet").getJSONObject("properties").getJSONObject("gridProperties")
        assertEquals(1, gp.getInt("rowCount")); assertEquals(1, gp.getInt("columnCount"))
    }

    /** Heart-rate roll-up shrinks Vitals: the clear must stay inside the new grid (review finding). */
    @Test fun shrinkingTabClipsClearsToNewGrid() {
        val existing = mapOf("Vitals" to TabInfo(7, "Vitals", 0, 57601, 9))
        val steps = SheetPusher.build(
            plan(tabs = listOf(tab("Vitals", rows = 6836, cols = 9)), clears = listOf("""{"tab":"Vitals","from":6837,"to":57601}""")),
            existing
        )
        assertTrue(steps.clears.isEmpty())
        val partial = SheetPusher.build(
            plan(tabs = listOf(tab("Vitals", rows = 9000, cols = 9)), clears = listOf("""{"tab":"Vitals","from":6837,"to":57601}""")),
            existing
        )
        assertEquals(listOf("'Vitals'!6837:9000"), partial.clears)
    }
}
