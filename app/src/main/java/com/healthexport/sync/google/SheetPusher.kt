package com.healthexport.sync.google

import org.json.JSONArray
import org.json.JSONObject

/**
 * Turns the engine's change plan (engine/phone.js hesPlan) into Sheets API calls:
 * 1. one batchUpdate for structure: new tabs, grid sizes, header formatting;
 * 2. one batchClear for rows that disappeared;
 * 3. value writes, split so no request gets too big.
 */
object SheetPusher {
    /** Tabs people type into: never shrunk or reformatted by the app. */
    private val USER_TABS = setOf("My_Notes", "Events")
    private const val MAX_CELLS_PER_WRITE = 60_000

    data class Steps(
        val structure: JSONArray,
        val clears: List<String>,
        val writes: List<JSONArray>,
        val newTabs: List<String>
    ) {
        val isEmpty get() = structure.length() == 0 && clears.isEmpty() && writes.isEmpty()
    }

    /**
     * [existing] maps tab title to (sheetId, rows, cols) on the real sheet. New tabs get ids chosen here
     * (the API accepts a caller-chosen sheetId), so formatting can go in the same batch as addSheet.
     */
    fun build(planJson: String, existing: Map<String, TabInfo>): Steps {
        val plan = JSONObject(planJson)
        val structure = JSONArray()
        val newTabs = mutableListOf<String>()
        val ids = existing.mapValues { it.value.sheetId }.toMutableMap()
        var nextId = (existing.values.maxOfOrNull { it.sheetId } ?: 0) + 1001

        val tabs = plan.getJSONArray("tabs")
        var tabCount = existing.size
        for (i in 0 until tabs.length()) {
            val t = tabs.getJSONObject(i)
            val name = t.getString("name")
            val rows = t.getInt("rows").coerceAtLeast(1)
            val cols = t.getInt("cols").coerceAtLeast(1)
            val meta = t.optJSONObject("meta") ?: JSONObject()
            val have = existing[name]
            if (have == null) {
                val id = nextId++
                ids[name] = id
                newTabs += name
                val grid = JSONObject().put("rowCount", rows).put("columnCount", cols)
                if (meta.optInt("frozen", 0) > 0) grid.put("frozenRowCount", meta.optInt("frozen"))
                structure.put(JSONObject().put("addSheet", JSONObject().put("properties",
                    JSONObject().put("sheetId", id).put("title", name)
                        // people may have added or removed tabs: never ask for a position past the end
                        .put("index", minOf(t.optInt("index"), tabCount)).put("gridProperties", grid))))
                tabCount++
                formatting(structure, id, name, meta)
            } else {
                val wantRows = if (name in USER_TABS) maxOf(rows, have.rows) else rows
                val wantCols = maxOf(cols, have.cols)
                if (t.optBoolean("isNew")) {
                    // e.g. the first tab of a brand-new spreadsheet: give it the formatting a new tab gets
                    if (meta.optInt("frozen", 0) > 0) {
                        structure.put(JSONObject().put("updateSheetProperties", JSONObject()
                            .put("properties", JSONObject().put("sheetId", have.sheetId)
                                .put("gridProperties", JSONObject().put("frozenRowCount", meta.optInt("frozen"))))
                            .put("fields", "gridProperties.frozenRowCount")))
                    }
                    formatting(structure, have.sheetId, name, meta)
                }
                if (wantRows != have.rows || wantCols != have.cols) {
                    structure.put(JSONObject().put("updateSheetProperties", JSONObject()
                        .put("properties", JSONObject().put("sheetId", have.sheetId)
                            .put("gridProperties", JSONObject().put("rowCount", wantRows).put("columnCount", wantCols)))
                        .put("fields", "gridProperties.rowCount,gridProperties.columnCount")))
                }
            }
        }

        // Rows past the tab's new size are removed by the resize itself; clearing them would point outside the grid.
        val finalRows = HashMap<String, Int>()
        for (i in 0 until tabs.length()) {
            val t = tabs.getJSONObject(i)
            val name = t.getString("name")
            val have = existing[name]
            val rows = t.getInt("rows").coerceAtLeast(1)
            finalRows[name] = if (have != null && name in USER_TABS) maxOf(rows, have.rows) else rows
        }
        val clears = mutableListOf<String>()
        val c = plan.getJSONArray("clears")
        for (i in 0 until c.length()) {
            val x = c.getJSONObject(i)
            val tab = x.getString("tab")
            val from = x.getInt("from")
            val to = minOf(x.getInt("to"), finalRows[tab] ?: x.getInt("to"))
            if (from <= to) clears += "${SheetsApi.quote(tab)}!$from:$to"
        }

        val writes = mutableListOf<JSONArray>()
        var batch = JSONArray()
        var cells = 0
        val u = plan.getJSONArray("updates")
        for (i in 0 until u.length()) {
            val x = u.getJSONObject(i)
            val tab = x.getString("tab")
            val values = x.getJSONArray("values")
            val width = if (values.length() > 0) values.getJSONArray(0).length().coerceAtLeast(1) else 1
            // split long runs so one request stays small
            val rowsPerPart = (MAX_CELLS_PER_WRITE / width).coerceAtLeast(1)
            var start = 0
            while (start < values.length()) {
                val end = minOf(values.length(), start + rowsPerPart)
                val part = JSONArray()
                for (r in start until end) part.put(values.get(r))
                val firstRow = x.getInt("row") + start
                val partCells = (end - start) * width
                if (cells > 0 && cells + partCells > MAX_CELLS_PER_WRITE) {
                    writes += batch; batch = JSONArray(); cells = 0
                }
                batch.put(JSONObject().put("range", "${SheetsApi.quote(tab)}!A$firstRow").put("values", part))
                cells += partCells
                start = end
            }
        }
        if (batch.length() > 0) writes += batch
        return Steps(structure, clears, writes, newTabs)
    }

    /** Bold, frozen header; wide wrapped text column for the two AI tabs; date columns in Events. */
    private fun formatting(out: JSONArray, id: Int, name: String, meta: JSONObject) {
        if (meta.optBoolean("boldHeader")) {
            out.put(JSONObject().put("repeatCell", JSONObject()
                .put("range", JSONObject().put("sheetId", id).put("startRowIndex", 0).put("endRowIndex", 1))
                .put("cell", JSONObject().put("userEnteredFormat", JSONObject().put("textFormat", JSONObject().put("bold", true))))
                .put("fields", "userEnteredFormat.textFormat.bold")))
        }
        if (meta.optBoolean("wrap")) {
            out.put(JSONObject().put("repeatCell", JSONObject()
                .put("range", JSONObject().put("sheetId", id).put("startColumnIndex", 0).put("endColumnIndex", 1))
                .put("cell", JSONObject().put("userEnteredFormat", JSONObject().put("wrapStrategy", "WRAP")))
                .put("fields", "userEnteredFormat.wrapStrategy")))
        }
        val widths = meta.optJSONObject("colWidths")
        if (widths != null) {
            for (key in widths.keys()) {
                val col = key.toIntOrNull() ?: continue
                out.put(JSONObject().put("updateDimensionProperties", JSONObject()
                    .put("range", JSONObject().put("sheetId", id).put("dimension", "COLUMNS")
                        .put("startIndex", col - 1).put("endIndex", col))
                    .put("properties", JSONObject().put("pixelSize", widths.getInt(key)))
                    .put("fields", "pixelSize")))
            }
        }
        if (name == "Events") {
            // Dates people type show as yyyy-mm-dd, which is how the app reads them back
            out.put(JSONObject().put("repeatCell", JSONObject()
                .put("range", JSONObject().put("sheetId", id).put("startRowIndex", 1).put("startColumnIndex", 0).put("endColumnIndex", 2))
                .put("cell", JSONObject().put("userEnteredFormat", JSONObject()
                    .put("numberFormat", JSONObject().put("type", "DATE").put("pattern", "yyyy-mm-dd"))))
                .put("fields", "userEnteredFormat.numberFormat")))
        }
    }

    /** Runs [steps] against spreadsheet [id]. Writing the same plan twice is harmless (every write is absolute). */
    suspend fun apply(api: SheetsApi, id: String, steps: Steps, onProgress: ((Int, Int) -> Unit)? = null) {
        // Clear first: the rows still exist then, whatever the resize does next
        api.clear(id, steps.clears)
        api.batchUpdate(id, steps.structure)
        steps.writes.forEachIndexed { i, w ->
            api.writeValues(id, w)
            onProgress?.invoke(i + 1, steps.writes.size)
        }
    }
}
