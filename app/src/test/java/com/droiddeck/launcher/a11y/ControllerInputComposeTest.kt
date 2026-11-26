package com.droiddeck.launcher.a11y

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.ui.DroidDeckTheme
import com.droiddeck.launcher.ui.ValueSlider
import com.droiddeck.launcher.ui.bumpers
import com.droiddeck.launcher.ui.controllerBack
import com.droiddeck.launcher.ui.controllerConfirm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Simulated gamepad key events (A/B, DPAD, L1/R1) driving the app's own controller modifiers. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ControllerInputComposeTest {
    @get:Rule val rule = createComposeRule()

    private fun theme(content: @Composable () -> Unit) { rule.setContent { DroidDeckTheme { content() } } }
    private fun tap(key: Key) = rule.onRoot().performKeyInput { keyDown(key); keyUp(key) }

    /** Render a sized focusable box carrying [mod]; focus it; return whether focus landed. */
    private fun focusedBox(mod: (Modifier) -> Modifier): () -> Boolean {
        var focused = false
        val fr = FocusRequester()
        theme {
            Box(mod(Modifier.size(48.dp).focusRequester(fr).onFocusChanged { focused = it.isFocused }).focusable())
        }
        rule.runOnIdle { fr.requestFocus() }
        rule.waitForIdle()
        return { focused }
    }

    @Test fun buttonA_confirmModifierFires() {
        var confirms = 0
        val isFocused = focusedBox { it.controllerConfirm { confirms++ } }
        assertTrue("box should be focused", isFocused())
        tap(Key.ButtonA); rule.waitForIdle()
        assertEquals("BUTTON_A should fire confirm once", 1, confirms)
    }

    @Test fun buttonB_triggersBack() {
        var backs = 0
        val isFocused = focusedBox { it.controllerBack { backs++ } }
        assertTrue("box should be focused", isFocused())
        tap(Key.ButtonB); rule.waitForIdle()
        assertEquals("BUTTON_B should invoke back once", 1, backs)
    }

    @Test fun buttonA_doesNotFireBack() {
        var backs = 0
        focusedBox { it.controllerBack { backs++ } }
        tap(Key.ButtonA); rule.waitForIdle()
        assertEquals("BUTTON_A must not trigger back", 0, backs)
    }

    @Test fun bumpers_L1R1_switchPrevNext() {
        var delta = 0
        val isFocused = focusedBox { it.bumpers(onPrevious = { delta-- }, onNext = { delta++ }) }
        assertTrue("box should be focused", isFocused())
        tap(Key.ButtonR1); rule.waitForIdle()
        tap(Key.ButtonR1); rule.waitForIdle()
        tap(Key.ButtonL1); rule.waitForIdle()
        assertEquals("R1,R1,L1 should net +1", 1, delta)
    }

    @Test fun dpadLeftRight_adjustsFocusedSlider() {
        var value by mutableStateOf(50)
        val fr = FocusRequester()
        theme { ValueSlider(value = value, range = 0..100, step = 5, enabled = true, label = "Brightness",
            format = { "$it%" }, modifier = Modifier.focusRequester(fr), onChange = { value = it }) }
        rule.runOnIdle { fr.requestFocus() }
        rule.waitForIdle()
        tap(Key.DirectionRight); rule.waitForIdle()
        assertEquals("DPAD right steps slider up", 55, value)
        tap(Key.DirectionLeft); tap(Key.DirectionLeft); rule.waitForIdle()
        assertEquals("DPAD left steps slider down", 45, value)
    }
}
