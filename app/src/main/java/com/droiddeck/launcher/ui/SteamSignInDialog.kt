package com.droiddeck.launcher.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.steamauth.SteamSignInController

/**
 * Future Magic Deck: accessible Steam sign-in. Every field is labelled; the status/error line is
 * an assertive live region so the screen reader speaks progress and errors without the user
 * hunting for them. No password is held longer than the call that encrypts it.
 */
@Composable
internal fun SteamSignInDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val controller = remember { SteamSignInController(scope) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { controller.dispose() } }
    val ui = controller.ui

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var storeToken by remember { mutableStateOf(true) }
    var code by remember { mutableStateOf("") }

    val liveMessage = ui.error ?: ui.status ?: ""

    GlideAlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.sr_signin_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (liveMessage.isNotEmpty()) Text(
                    liveMessage,
                    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Assertive },
                )
                when (ui.step) {
                    SteamSignInController.Step.CREDENTIALS -> {
                        Text(stringResource(R.string.sr_signin_hint))
                        OutlinedTextField(
                            username, { username = it.trim() },
                            label = { Text(stringResource(R.string.sr_signin_username)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().focusGlide()
                                .semantics { contentDescription = context.getString(R.string.sr_signin_username) },
                        )
                        OutlinedTextField(
                            password, { password = it },
                            label = { Text(stringResource(R.string.sr_signin_password)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth().focusGlide()
                                .semantics { contentDescription = context.getString(R.string.sr_signin_password) },
                        )
                        ToggleSwitchRowInline(
                            stringResource(R.string.sr_signin_store_token),
                            stringResource(R.string.sr_signin_store_token_hint),
                            storeToken,
                        ) { storeToken = it }
                    }
                    SteamSignInController.Step.EMAIL_CODE, SteamSignInController.Step.DEVICE_CODE -> {
                        OutlinedTextField(
                            code, { code = it.trim() },
                            label = { Text(stringResource(R.string.sr_signin_code)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            modifier = Modifier.fillMaxWidth().focusGlide()
                                .semantics { contentDescription = context.getString(R.string.sr_signin_code) },
                        )
                    }
                    SteamSignInController.Step.DEVICE_CONFIRMATION, SteamSignInController.Step.WORKING,
                    SteamSignInController.Step.DONE -> { /* status line only */ }
                }
            }
        },
        confirmButton = {
            when (ui.step) {
                SteamSignInController.Step.CREDENTIALS -> TextButton(
                    enabled = !ui.busy && username.isNotEmpty() && password.isNotEmpty(),
                    onClick = {
                        val secret = password.toCharArray()
                        password = ""
                        controller.signIn(context, username, secret, storeToken)
                    },
                ) { Text(stringResource(R.string.sr_signin_submit)) }
                SteamSignInController.Step.EMAIL_CODE, SteamSignInController.Step.DEVICE_CODE -> TextButton(
                    enabled = !ui.busy && code.isNotEmpty(),
                    onClick = { controller.submitCode(context, code); code = "" },
                ) { Text(stringResource(R.string.sr_signin_code_submit)) }
                SteamSignInController.Step.DONE -> TextButton(onClick = { controller.reset(); onClose() }) {
                    Text(stringResource(R.string.sr_signin_close))
                }
                else -> {}
            }
        },
        dismissButton = {
            if (ui.step != SteamSignInController.Step.DONE) TextButton(onClick = { controller.reset(); onClose() }) {
                Text(stringResource(R.string.sr_signin_cancel))
            }
        },
    )
}

@Composable
private fun ToggleSwitchRowInline(label: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.padding(end = 12.dp).fillMaxWidth(0.8f)) {
            Text(label)
            if (hint != null) Text(hint, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        }
        ToggleSwitch(checked = checked, label = label, onChange = onChange)
    }
}
