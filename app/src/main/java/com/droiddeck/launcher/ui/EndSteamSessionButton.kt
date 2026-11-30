package com.droiddeck.launcher.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.droiddeck.launcher.R
import com.droiddeck.launcher.session.EndSteamSessionActivity
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState

internal const val END_STEAM_SESSION_TAG = "end-steam-session"

/**
 * "End Steam session" beside Play on the Steam home while a session is open (it recomposes on
 * SessionState.running). Plain words only: the screen reader hears "End Steam session, button" —
 * never an index code. Future Magic Deck, GPL-3.0 (DroidDeck fork).
 */
@Composable
internal fun EndSteamSessionButton(
    visible: Boolean = SessionState.running && SessionState.mode == SessionService.MODE_STEAM,
    onEnd: (() -> Unit)? = null,
) {
    if (!visible) return
    val context = LocalContext.current
    val label = stringResource(R.string.end_steam_session)
    val end = onEnd ?: { runCatching { context.startActivity(EndSteamSessionActivity.intent(context)) } }
    SecondaryButton(
        label,
        modifier = Modifier
            .testTag(END_STEAM_SESSION_TAG)
            .semantics { contentDescription = label },
        onClick = { end() },
    )
}
