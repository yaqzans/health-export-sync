package com.healthexport.sync.data

/** Where synced rows go: the user's sheet via Google sign-in (DirectTarget) or via the setup-code script (ScriptTarget). */
interface SheetTarget {
    /** Puts rows into the raw tabs (upsert by ID). */
    suspend fun upload(rows: List<HealthRow>, onProgress: (sent: Int, total: Int) -> Unit): UploadResult

    /** Rebuilds the summary tabs. */
    suspend fun finalize(onProgress: (String) -> Unit)

    /** True: rebuild after every run, even with no new rows (keeps "last synced" in the sheet fresh). */
    val finalizeEveryRun: Boolean

    fun close() {}
}

class ScriptTarget(private val prefs: SyncPrefs) : SheetTarget {
    private val uploader = SheetsUploader()
    override val finalizeEveryRun = false

    override suspend fun upload(rows: List<HealthRow>, onProgress: (Int, Int) -> Unit): UploadResult =
        uploader.uploadRows(prefs.webhookUrl, prefs.secretToken, rows, finalize = false, onBatchProgress = onProgress)

    override suspend fun finalize(onProgress: (String) -> Unit) {
        uploader.finalizeSummary(prefs.webhookUrl, prefs.secretToken)
    }
}
