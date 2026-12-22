package com.healthexport.sync.google

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

/**
 * Google access for the sheet. Only two scopes: drive.file (the one spreadsheet this app creates, nothing else in
 * the user's Drive) and email (to show which account is connected). Both are non-sensitive, so no Google review.
 * The same call works in the background: once the user has allowed access, Google hands out fresh tokens silently.
 */
object GoogleAuth {
    private const val DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    private val SCOPES = listOf(
        Scope(DRIVE_FILE),
        Scope("email")
    )

    sealed class Result {
        data class Token(val accessToken: String, val email: String?) : Result()
        /** The user has to see a Google screen (first time, access removed, account gone). */
        data class NeedsUser(val intent: PendingIntent?) : Result()
        /** Signed in, but the Drive box on Google's screen was left unticked: the app cannot make or write the sheet. */
        object DriveNotTicked : Result()
    }

    fun isAvailable(context: Context): Boolean =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    private fun request(email: String?): AuthorizationRequest {
        val b = AuthorizationRequest.builder().setRequestedScopes(SCOPES)
        if (!email.isNullOrBlank()) b.setAccount(Account(email, "com.google"))
        return b.build()
    }

    /** Silent when possible. [email] pins the account chosen at setup, so a second Google account never asks. */
    suspend fun authorize(context: Context, email: String?): Result {
        val res = try {
            Identity.getAuthorizationClient(context).authorize(request(email)).await()
        } catch (e: ApiException) {
            // No connection, timeout, Play services busy: try again later, the user did nothing wrong
            if (e.statusCode in TRANSIENT) throw java.io.IOException("Could not reach Google sign-in (${e.statusCode}). Will retry.", e)
            throw AuthException("Google sign-in failed (${e.statusCode}). ${e.message ?: ""}".trim(), e)
        }
        return fromResult(res)
    }

    /** CommonStatusCodes: NETWORK_ERROR 7, INTERNAL_ERROR 8, INTERRUPTED 14, TIMEOUT 15, API_NOT_CONNECTED 17, CONNECTION_SUSPENDED 20, RECONNECTION_TIMED_OUT 22. */
    private val TRANSIENT = setOf(7, 8, 14, 15, 17, 20, 22)

    /** After the user went through Google's screen started from [Result.NeedsUser]. */
    fun fromIntent(context: Context, data: Intent?): Result {
        val res = try {
            Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        } catch (e: ApiException) {
            throw AuthException("Google sign-in was cancelled or failed (${e.statusCode}).", e)
        }
        return fromResult(res)
    }

    private fun fromResult(res: AuthorizationResult): Result {
        if (res.hasResolution()) return Result.NeedsUser(res.pendingIntent)
        val token = res.accessToken ?: return Result.NeedsUser(null)
        // Google shows the Drive permission as a checkbox; people often tap Continue without ticking it
        if (res.grantedScopes.none { it == DRIVE_FILE }) return Result.DriveNotTicked
        @Suppress("DEPRECATION")
        val email = runCatching { res.toGoogleSignInAccount()?.email }.getOrNull()
        return Result.Token(token, email)
    }

    /** Drops a token Google refused, so the next authorize() fetches a new one. */
    suspend fun clearToken(context: Context, token: String) {
        runCatching {
            Identity.getAuthorizationClient(context)
                .clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
        }
    }

    /** Disconnect: removes the app's access from the Google account. */
    suspend fun revoke(context: Context, email: String) {
        runCatching {
            Identity.getAuthorizationClient(context).revokeAccess(
                RevokeAccessRequest.builder()
                    .setAccount(Account(email, "com.google"))
                    .setScopes(SCOPES)
                    .build()
            ).await()
        }
    }
}

class AuthException(message: String, cause: Throwable? = null) : Exception(message, cause)
