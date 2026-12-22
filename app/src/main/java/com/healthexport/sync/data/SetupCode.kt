package com.healthexport.sync.data

/** Result of reading a setup code: either url + token, or a plain error message for the user. */
data class SetupCode(
    val url: String = "",
    val token: String = "",
    val error: String? = null
)

private const val TOKEN_MARKER = "#k="
private const val SCRIPT_PREFIX = "https://script.google.com/"

/**
 * Parses the code shown by the sheet's "Health Sync > Connect your phone" menu:
 * "<web app /exec URL>#k=<token>". Spaces and line breaks picked up while copying are ignored.
 */
fun parseSetupCode(raw: String): SetupCode {
    val code = raw.filterNot { it.isWhitespace() }
    if (code.isEmpty()) {
        return SetupCode(error = "Paste the setup code from your sheet first.")
    }
    val markerAt = code.indexOf(TOKEN_MARKER)
    if (markerAt < 0) {
        return if (code.startsWith("https://")) {
            SetupCode(
                error = "This is only part of the code. Copy the whole setup code from your sheet, " +
                    "including the part that starts with #k="
            )
        } else {
            SetupCode(
                error = "That does not look like a setup code. In your sheet, open Health Sync > " +
                    "Connect your phone and copy the code it shows."
            )
        }
    }
    val url = code.substring(0, markerAt)
    val token = code.substring(markerAt + TOKEN_MARKER.length)

    if (!url.startsWith(SCRIPT_PREFIX)) {
        return SetupCode(
            error = "The code should start with https://script.google.com/. Copy it again from " +
                "Health Sync > Connect your phone in your sheet."
        )
    }
    if (url.endsWith("/dev")) {
        return SetupCode(
            error = "This code uses a test link (it ends in /dev), which only works for the sheet owner " +
                "in a browser. In your sheet, deploy the script as a web app, then copy the code from " +
                "Health Sync > Connect your phone again."
        )
    }
    if (!url.endsWith("/exec")) {
        return SetupCode(
            error = "The web address in this code looks wrong (it should end in /exec). Copy the code " +
                "again from Health Sync > Connect your phone."
        )
    }
    if (token.isEmpty()) {
        return SetupCode(
            error = "The code is missing its secret part after #k=. Copy the whole code again."
        )
    }
    return SetupCode(url = url, token = token)
}

/** Shows enough of the web app address to recognise it without revealing all of it. */
fun maskWebAppUrl(url: String): String {
    val id = url.substringAfter("/s/", "").substringBefore("/")
    if (id.length < 12) return url
    return url.replace(id, id.take(6) + "..." + id.takeLast(4))
}
