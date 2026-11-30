package com.droiddeck.launcher.ui

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.launcher.R

internal const val DRAWER_END_SESSION_TAG = "drawer-end-session"
internal const val QUICK_END_SESSION_TAG = "session-quick-end"
internal const val QUICK_SESSION_MENU_TAG = "session-quick-menu"

/**
 * "إنهاء الجلسة" / "End session" as the first item of the session menu (before Close and the icon
 * header), so Jieshuo reaches it on the first swipe after the menu opens. Future Magic Deck,
 * GPL-3.0 (DroidDeck fork).
 */
@Composable
internal fun DrawerEndSessionItem(modifier: Modifier = Modifier, onEnd: () -> Unit) {
    val label = stringResource(R.string.end_session)
    val colors = MaterialTheme.colorScheme
    CappedFontScale {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { traversalIndex = -1f }
                .testTag(DRAWER_END_SESSION_TAG)
                .semantics { contentDescription = label }
                .clip(RoundedCornerShape(12.dp))
                .background(colors.error.copy(alpha = 0.14f))
                .clickable(role = Role.Button, onClick = onEnd)
                .controllerConfirm(onClick = onEnd)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.error, maxLines = 1)
        }
    }
}

/** True while a touch-exploration screen reader (Jieshuo, TalkBack) is on; follows changes live. */
@Composable
internal fun rememberTouchExploration(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/**
 * Over Steam (Gaming Mode / Big Picture) with the menu closed, a screen-reader user has no edge
 * swipe and no gamepad button to open the session menu. While touch exploration is on, two named
 * buttons sit in the top corner, first in the overlay's focus order: "End session" and "Open the
 * session menu". Sighted finger use is unchanged (nothing is drawn when exploration is off).
 */
@Composable
internal fun SessionQuickAccess(visible: Boolean = rememberTouchExploration(), onEnd: () -> Unit, onMenu: () -> Unit) {
    if (!visible) return
    val end = stringResource(R.string.end_session)
    val menu = stringResource(R.string.drawer_handle)
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout), contentAlignment = Alignment.TopStart) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(8.dp).semantics { isTraversalGroup = true; traversalIndex = -1f },
        ) {
            QuickChip(end, QUICK_END_SESSION_TAG, -2f, onEnd)
            QuickChip(menu, QUICK_SESSION_MENU_TAG, -1f, onMenu)
        }
    }
}

@Composable
private fun QuickChip(label: String, tag: String, order: Float, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(tag)
            .semantics { contentDescription = label; role = Role.Button; traversalIndex = order }
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xCC101216))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
    }
}
