package com.droiddeck.launcher.steamauth

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Future Magic Deck: drives the accessible Steam sign-in screen. One place owns the flow so the
 * UI stays a thin, fully labelled view with a live region for status and errors.
 *
 * Steps: enter username + password -> Steam Guard (email code, authenticator code, or "approve in
 * the Steam mobile app") -> tokens -> hand off to the running Linux client. The password lives
 * only in a CharArray that is wiped as soon as begin() has encrypted it.
 */
class SteamSignInController(private val scope: CoroutineScope) {
    enum class Step { CREDENTIALS, EMAIL_CODE, DEVICE_CODE, DEVICE_CONFIRMATION, WORKING, DONE }

    data class UiState(
        val step: Step = Step.CREDENTIALS,
        val busy: Boolean = false,
        val status: String? = null,
        val error: String? = null,
        val account: String = "",
        val canStoreToken: Boolean = true,
        val finished: Boolean = false,
    )

    var ui by mutableStateOf(UiState())
        private set

    private var begin: SteamAuthApi.BeginResult? = null
    private var accountName: String = ""
    private var pollJob: Job? = null
    private var guardData: String? = null

    private fun deviceName(): String = "Future Magic Deck (${Build.MODEL ?: "Android"})"

    fun reset() {
        pollJob?.cancel()
        begin = null
        ui = UiState()
    }

    /** Password is taken as a CharArray and wiped here; the caller must not keep its own copy. */
    fun signIn(context: Context, username: String, password: CharArray, storeToken: Boolean) {
        val app = context.applicationContext
        accountName = username.trim()
        if (accountName.isEmpty() || password.isEmpty()) {
            ui = ui.copy(error = app.getString(com.droiddeck.launcher.R.string.sr_signin_need_credentials))
            password.fill('\u0000')
            return
        }
        ui = ui.copy(busy = true, error = null, status = app.getString(com.droiddeck.launcher.R.string.sr_signin_contacting), account = accountName, canStoreToken = storeToken)
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    try {
                        SteamAuthApi.begin(accountName, password, deviceName(), guardData)
                    } finally {
                        password.fill('\u0000')
                    }
                }
                begin = result
                when {
                    result.needsDeviceConfirmation -> { ui = ui.copy(busy = true, step = Step.DEVICE_CONFIRMATION, status = app.getString(com.droiddeck.launcher.R.string.sr_signin_approve_mobile)); startPolling(app) }
                    result.needsDeviceCode -> ui = ui.copy(busy = false, step = Step.DEVICE_CODE, status = app.getString(com.droiddeck.launcher.R.string.sr_signin_enter_app_code))
                    result.needsEmailCode -> ui = ui.copy(busy = false, step = Step.EMAIL_CODE, status = app.getString(com.droiddeck.launcher.R.string.sr_signin_enter_email_code))
                    else -> { ui = ui.copy(busy = true, step = Step.WORKING, status = app.getString(com.droiddeck.launcher.R.string.sr_signin_finishing)); startPolling(app) }
                }
            } catch (e: SteamAuthApi.SteamAuthException) {
                password.fill('\u0000')
                ui = ui.copy(busy = false, error = friendlyError(app, e))
            } catch (e: kotlinx.coroutines.CancellationException) {
                password.fill('\u0000')
                throw e   // a cancelled sign-in is not a network error
            } catch (e: Exception) {
                password.fill('\u0000')
                ui = ui.copy(busy = false, error = app.getString(com.droiddeck.launcher.R.string.sr_signin_network_error))
            }
        }
    }

    fun submitCode(context: Context, code: String) {
        val app = context.applicationContext
        val current = begin ?: return
        val type = if (ui.step == Step.EMAIL_CODE) SteamAuthApi.GuardType.EMAIL_CODE else SteamAuthApi.GuardType.DEVICE_CODE
        ui = ui.copy(busy = true, error = null, status = app.getString(com.droiddeck.launcher.R.string.sr_signin_checking_code))
        scope.launch {
            try {
                withContext(Dispatchers.IO) { SteamAuthApi.submitGuardCode(current.clientId, current.steamId, code, type) }
                ui = ui.copy(step = Step.WORKING, status = app.getString(com.droiddeck.launcher.R.string.sr_signin_finishing))
                startPolling(app)
            } catch (e: SteamAuthApi.SteamAuthException) {
                ui = ui.copy(busy = false, error = app.getString(com.droiddeck.launcher.R.string.sr_signin_bad_code))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ui = ui.copy(busy = false, error = app.getString(com.droiddeck.launcher.R.string.sr_signin_network_error))
            }
        }
    }

    private fun startPolling(context: Context) {
        val current = begin ?: return
        val intervalMs = (current.intervalSeconds.coerceAtLeast(1f) * 1000).toLong()
        pollJob?.cancel()
        pollJob = scope.launch {
            repeat(120) {
                try {
                    val poll = withContext(Dispatchers.IO) { SteamAuthApi.poll(current.clientId, current.requestId) }
                    val token = poll.refreshToken
                    if (!token.isNullOrEmpty()) {
                        finish(context, poll.accountName ?: accountName, token)
                        return@launch
                    }
                } catch (_: Exception) {
                    // Keep polling; a transient error here is normal while waiting on the user.
                }
                delay(intervalMs)
            }
            ui = ui.copy(busy = false, error = context.getString(com.droiddeck.launcher.R.string.sr_signin_timed_out))
        }
    }

    private suspend fun finish(context: Context, account: String, refreshToken: String) {
        ui = ui.copy(step = Step.WORKING, status = context.getString(com.droiddeck.launcher.R.string.sr_signin_signing_in_client))
        if (ui.canStoreToken) {
            runCatching { SteamCredentialStore.save(context, account, refreshToken) }
        }
        val result = withContext(Dispatchers.IO) { SteamTokenHandoff.apply(context, account, refreshToken) }
        ui = when (result) {
            is SteamTokenHandoff.Result.Applied ->
                ui.copy(busy = false, step = Step.DONE, finished = true, status = context.getString(com.droiddeck.launcher.R.string.sr_signin_done, account), error = null)
            is SteamTokenHandoff.Result.NoSession ->
                // A13: the token was not applied; say so instead of claiming a later sign-in.
                ui.copy(busy = false, error = context.getString(com.droiddeck.launcher.R.string.sr_signin_saved_no_session))
            is SteamTokenHandoff.Result.Failed ->
                ui.copy(busy = false, error = context.getString(com.droiddeck.launcher.R.string.sr_signin_handoff_failed))
        }
    }

    private fun friendlyError(context: Context, e: SteamAuthApi.SteamAuthException): String = when (e.eresult) {
        5 -> context.getString(com.droiddeck.launcher.R.string.sr_signin_bad_password)
        else -> e.message ?: context.getString(com.droiddeck.launcher.R.string.sr_signin_network_error)
    }

    fun dispose() {
        pollJob?.cancel()
    }
}
