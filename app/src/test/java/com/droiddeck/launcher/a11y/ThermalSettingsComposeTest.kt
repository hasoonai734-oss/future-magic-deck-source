package com.droiddeck.launcher.a11y

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.session.SessionPrefs
import com.droiddeck.launcher.ui.DroidDeckTheme
import com.droiddeck.launcher.ui.ThermalSettingsGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThermalSettingsComposeTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun show() {
        rule.setContent { DroidDeckTheme { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { ThermalSettingsGroup() } } }
        rule.waitForIdle()
    }

    private fun switchState(tag: String): Triple<String?, String?, Role?> {
        val config = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config
        return Triple(
            config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
            config.getOrNull(SemanticsProperties.StateDescription),
            config.getOrNull(SemanticsProperties.Role),
        )
    }

    @Test fun defaults_menuCap60_powerSavingAndSmartOff() {
        assertEquals(60, SessionPrefs.steamUiFpsCap(context))
        assertFalse(SessionPrefs.powerSaving(context))
        assertFalse(SessionPrefs.smartThermal(context))
    }

    @Test fun switches_areLabelledWithAnOnOffState() {
        show()
        val (label, state, role) = switchState("setting-power-saving")
        assertEquals("Power saving mode", label)
        assertEquals("Off", state)
        assertEquals(Role.Switch, role)
        val (smartLabel, smartState, smartRole) = switchState("setting-smart-thermal")
        assertEquals("Smart thermal mode", smartLabel)
        assertEquals("Off", smartState)
        assertEquals(Role.Switch, smartRole)
    }

    @Test fun toggling_savesTheSettingAndUpdatesTheSpokenState() {
        show()
        rule.onNodeWithTag("setting-power-saving", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(SessionPrefs.powerSaving(context))
        assertEquals("On", switchState("setting-power-saving").second)
        assertFalse("the two modes are independent", SessionPrefs.smartThermal(context))
        rule.onNodeWithTag("setting-smart-thermal", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        assertTrue(SessionPrefs.smartThermal(context))
        assertEquals("On", switchState("setting-smart-thermal").second)
    }
}
