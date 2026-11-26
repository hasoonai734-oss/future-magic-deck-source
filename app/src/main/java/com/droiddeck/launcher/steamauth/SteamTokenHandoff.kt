package com.droiddeck.launcher.steamauth

import android.content.Context
import android.util.Log
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState
import org.json.JSONObject

/**
 * Future Magic Deck: hands the refresh token from an accessible sign-in to the Linux Steam
 * client the way the client itself resumes a cached login, SteamClient.Auth.SetLoginToken(token,
 * accountName) followed by StartSignInFromCache(accountName, false). That is the supported, no-
 * password path; the password never reaches the guest.
 *
 * The token is passed once, over the existing in-session CDP channel (AgentGuest.steamEval), as a
 * JS argument. It is not written to a file on the guest. If no session is running, the caller
 * should start one in the signed-out client and hand off once it is up.
 */
object SteamTokenHandoff {
    private const val TAG = "SteamTokenHandoff"
    private const val EVAL_TIMEOUT_MS = 20_000L

    sealed class Result {
        object Applied : Result()
        object NoSession : Result()
        data class Failed(val reason: String) : Result()
    }

    fun clientRunning(): Boolean =
        SessionState.running && SessionState.mode == SessionService.MODE_STEAM &&
            !SessionState.stopRequested && !SessionState.suspended

    fun apply(context: Context, accountName: String, refreshToken: String): Result {
        if (!clientRunning()) return Result.NoSession
        // Steam's own login screen calls these; SetLoginToken caches the token, StartSignInFromCache
        // resumes with it. JSON.quote keeps the token inside a JS string literal (no interpolation).
        val js = """
            (async () => {
              try {
                const name = ${JSONObject.quote(accountName)};
                const token = ${JSONObject.quote(refreshToken)};
                if (!SteamClient?.Auth?.SetLoginToken) return 'no-auth-api';
                await SteamClient.Auth.SetLoginToken(token, name);
                if (SteamClient.Auth.StartSignInFromCache) await SteamClient.Auth.StartSignInFromCache(name, false);
                return 'ok';
              } catch (e) { return 'error:' + (e && e.message ? e.message : e); }
            })()
        """.trimIndent()
        val answer = try {
            com.droiddeck.launcher.agent.AgentGuest.steamEval(context, js, EVAL_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.w(TAG, "handoff eval failed: ${e.javaClass.simpleName}")
            return Result.Failed("eval-failed")
        }
        if (!answer.optBoolean("ok")) return Result.Failed("eval-error")
        return when (val value = answer.opt("value")?.toString()) {
            "ok" -> Result.Applied
            "no-auth-api" -> Result.Failed("The Steam client build has no Auth.SetLoginToken; cannot hand off a token.")
            else -> Result.Failed(value ?: "unknown")
        }
    }
}
