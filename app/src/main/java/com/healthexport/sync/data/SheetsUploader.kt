package com.healthexport.sync.data

import com.healthexport.sync.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.TimeUnit

data class HealthRow(
    val id: String,
    val category: String,
    val date: String,
    val startTime: String,
    val endTime: String,
    val metric: String,
    val value: String,
    val unit: String,
    val details: String,
    val source: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("category", category)
        put("date", date)
        put("startTime", startTime)
        put("endTime", endTime)
        put("metric", metric)
        put("value", value)
        put("unit", unit)
        put("details", details)
        put("source", source)
    }
}

data class UploadResult(
    val uploadedCount: Int,
    val insertedCount: Int,
    val updatedCount: Int = 0
)

class SheetsUploader {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(2, 30, TimeUnit.SECONDS))
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun uploadRows(
        webhookUrl: String,
        secretToken: String,
        rows: List<HealthRow>,
        finalize: Boolean = false,
        onBatchProgress: ((sent: Int, total: Int) -> Unit)? = null
    ): UploadResult = withContext(Dispatchers.IO) {
        require(webhookUrl.startsWith("https://")) {
            "Webhook URL must start with https://"
        }
        if (rows.isEmpty()) {
            return@withContext UploadResult(uploadedCount = 0, insertedCount = 0, updatedCount = 0)
        }

        val batchSize = 400
        val chunks = rows.chunked(batchSize)
        var totalInserted = 0
        var totalUpdated = 0
        var sentSoFar = 0

        for ((idx, chunk) in chunks.withIndex()) {
            val isLastChunk = idx == chunks.lastIndex
            val payload = basePayload(secretToken).apply {
                put("finalize", finalize && isLastChunk)
                put("rows", JSONArray().apply {
                    chunk.forEach { put(it.toJson()) }
                })
            }

            val parsed = postWithRetry(webhookUrl, payload)
            totalInserted += parsed.optInt("inserted", 0)
            totalUpdated += parsed.optInt("updated", 0)
            sentSoFar += chunk.size
            onBatchProgress?.invoke(sentSoFar, rows.size)
        }

        UploadResult(uploadedCount = rows.size, insertedCount = totalInserted, updatedCount = totalUpdated)
    }

    suspend fun finalizeSummary(webhookUrl: String, secretToken: String) =
        withContext(Dispatchers.IO) {
            require(webhookUrl.startsWith("https://")) {
                "Webhook URL must start with https://"
            }
            val payload = basePayload(secretToken).apply {
                put("finalizeOnly", true)
            }
            postWithRetry(webhookUrl, payload)
        }

    suspend fun testConnection(webhookUrl: String, secretToken: String): String =
        withContext(Dispatchers.IO) {
            require(webhookUrl.startsWith("https://")) {
                "Webhook URL must start with https://"
            }
            val payload = basePayload(secretToken).apply {
                put("ping", true)
            }
            val parsed = postWithRetry(webhookUrl, payload)
            val msg = parsed.optString("message", "Connected to your sheet!")
            if (parsed.optBoolean("tzChanged", false)) {
                "$msg Your sheet's time zone now matches your phone."
            } else {
                msg
            }
        }

    /** Fields every request carries: the secret, the phone's time zone and the app version. */
    private fun basePayload(secretToken: String): JSONObject = JSONObject().apply {
        put("secret", secretToken)
        put("tz", ZoneId.systemDefault().id)
        put("appVersion", BuildConfig.VERSION_NAME)
    }

    private suspend fun postWithRetry(webhookUrl: String, payload: JSONObject): JSONObject {
        val bodyStr = payload.toString()
        var lastError: Throwable? = null

        for (attempt in 1..3) {
            try {
                val request = Request.Builder()
                    .url(webhookUrl)
                    .post(bodyStr.toRequestBody(jsonMediaType))
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyText = response.body?.string().orEmpty()
                    if (response.code in RETRYABLE_HTTP_CODES) {
                        // Google's servers are busy or timed out; worth another try.
                        throw IOException("Google's server did not answer in time (HTTP ${response.code}). Try again later.")
                    }
                    if (!response.isSuccessful) {
                        throw IllegalStateException(
                            "Could not reach your sheet (HTTP ${response.code}). Check that the setup code is " +
                                "current and the script is deployed as a web app with access set to Anyone."
                        )
                    }

                    val parsed = runCatching { JSONObject(bodyText) }.getOrNull()
                        ?: throw IllegalStateException(
                            "Unexpected response from Google Sheet script. Make sure Web App access is set to 'Anyone'."
                        )

                    if (!parsed.optBoolean("ok", false)) {
                        val err = parsed.optString("error", "Unknown script error")
                        // Busy is temporary: retried here, and after the last attempt it stays an
                        // IOException so WorkManager retries the job instead of reporting a failure.
                        if (err.startsWith("Busy:")) {
                            throw IOException(err)
                        }
                        throw IllegalStateException("Google Sheet script error: $err")
                    }

                    return parsed
                }
            } catch (ioe: IOException) {
                lastError = ioe
                if (attempt < 3) {
                    delay(2000L * attempt)
                }
            }
        }

        throw lastError ?: IOException("Network request failed after retries")
    }

    companion object {
        private val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
    }
}
