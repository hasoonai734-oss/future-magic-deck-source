package com.droiddeck.launcher.a11y

import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.R
import com.droiddeck.launcher.input.KeyboardHost
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/** Test 16: Jieshuo read "1-0-1-0-2" in Steam instead of item names. */
@RunWith(RobolectricTestRunner::class)
class SteamFocusLabelTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val words = SteamFocusLabel.Words(
        roles = mapOf("button" to "Button", "checkbox" to "Checkbox", "slider" to "Slider", "tab" to "Tab"),
        item = "Item", checked = "checked", unchecked = "not checked", selected = "selected",
    )

    private fun focus(name: String, role: String = "", value: String = "", checked: Boolean? = null, selected: Boolean = false) =
        SteamFocusLabel.Focus(name, role, value, checked, selected)

    @Test fun namedItemsReadTheirNameAndRole() {
        assertEquals("Library, Button", SteamFocusLabel.describe(focus("Library", "button"), words))
        assertEquals("Store", SteamFocusLabel.describe(focus("Store"), words))
    }

    @Test fun indexPathsAndCodesAreNeverRead() {
        for (code in listOf("1-0-1-0-2", "3.2", "12_4", "1/2/3", " 0-0 ")) assertTrue(code, SteamFocusLabel.isCode(code))
        for (text in listOf("Library", "2048", "Half-Life 2", "مكتبة", "F1 2024")) assertFalse(text, SteamFocusLabel.isCode(text))
        assertEquals("Button", SteamFocusLabel.describe(focus("1-0-1-0-2", "button"), words))
        assertEquals("Item", SteamFocusLabel.describe(focus("1-0-1-0-2"), words))
        assertEquals("Slider, 40", SteamFocusLabel.describe(focus("", "slider", "40"), words))
        assertEquals("Volume, 40, Slider", SteamFocusLabel.describe(focus("Volume", "slider", "40"), words))
        assertEquals("Volume, Slider", SteamFocusLabel.describe(focus("Volume", "slider", "1-0-2"), words))
    }

    @Test fun unnamedDecorativeNodesAreSkipped() {
        assertNull(SteamFocusLabel.describe(focus("", "presentation"), words))
        assertNull(SteamFocusLabel.describe(focus("2-1", "none"), words))
        assertNull(SteamFocusLabel.describe(null, words))
        assertEquals("Logo", SteamFocusLabel.describe(focus("Logo", "presentation"), words))
    }

    @Test fun statesAreRead() {
        assertEquals("Wi-Fi, Checkbox, checked", SteamFocusLabel.describe(focus("Wi-Fi", "checkbox", checked = true), words))
        assertEquals("Wi-Fi, Checkbox, not checked", SteamFocusLabel.describe(focus("Wi-Fi", "checkbox", checked = false), words))
        assertEquals("Home, Tab, selected", SteamFocusLabel.describe(focus("Home", "tab", selected = true), words))
    }

    @Test fun arabicPassesThroughAndWhitespaceIsTidied() {
        assertEquals("المكتبة الخاصة بي", SteamFocusLabel.clean("  المكتبة\n\tالخاصة   بي \u0000"))
        val ar = SteamFocusLabel.Words.from(context.createConfigurationContext(
            android.content.res.Configuration(context.resources.configuration).apply { setLocale(java.util.Locale("ar")) }))
        assertEquals("المتجر، زر", SteamFocusLabel.describe(focus("المتجر", "button"), ar))
        assertEquals("زر", SteamFocusLabel.describe(focus("1-0-1-0-2", "button"), ar))
        assertEquals(SteamFocusLabel.MAX_CHARS, SteamFocusLabel.clean("ب".repeat(1000)).length)
        assertEquals("😀x", SteamFocusLabel.clean("😀x"))
    }

    @Test fun parsesTheAgentAnswer() {
        val f = SteamFocusLabel.parse(JSONObject().put("name", " Play ").put("role", "BUTTON").put("value", "")
            .put("checked", JSONObject.NULL).put("selected", false))!!
        assertEquals(focus("Play", "button"), f)
        assertNull(SteamFocusLabel.parse(null))
        assertEquals(true, SteamFocusLabel.parse(JSONObject().put("checked", true))!!.checked)
    }

    @Test fun theSurfaceFollowsSteamsFocusAndFallsBackToItsPlainLabel() {
        val surface = View(context)
        var answer: JSONObject? = JSONObject().put("name", "Library").put("role", "button")
        var on = true
        val reader = SteamFocusReader(context, surface, active = { on }, fetch = { answer })
        reader.start()
        fun settle(expect: String) {
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                if (surface.contentDescription?.toString() == expect) return
                Thread.sleep(20)
            }
            assertEquals(expect, surface.contentDescription?.toString())
        }
        try {
            settle("Library, " + context.getString(R.string.steam_focus_role_button))
            answer = JSONObject().put("name", "1-0-1-0-2")
            settle(context.getString(R.string.steam_focus_role_item))
            answer = null
            settle(context.getString(R.string.steam_surface_label))
            answer = JSONObject().put("name", "Store")
            on = false
            settle(context.getString(R.string.steam_surface_label))
        } finally {
            reader.shutdown()
        }
    }

    @Test fun fetchErrorsKeepThePlainLabel() {
        val surface = View(context)
        val reader = SteamFocusReader(context, surface, active = { true }, fetch = { throw IllegalStateException("NO_DEVTOOLS") })
        reader.start()
        try {
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline && surface.contentDescription == null) {
                ShadowLooper.idleMainLooper(); Thread.sleep(20)
            }
            assertEquals(context.getString(R.string.steam_surface_label), surface.contentDescription?.toString())
        } finally {
            reader.shutdown()
        }
    }

    @Test fun theInvisibleKeyboardHostIsNotAScreenReaderStop() {
        val host = KeyboardHost(context) { false }
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, host.importantForAccessibility)
    }

    @Test fun everyNewStringHasArabic() {
        val ar = context.createConfigurationContext(
            android.content.res.Configuration(context.resources.configuration).apply { setLocale(java.util.Locale("ar")) })
        for (id in listOf(R.string.steam_surface_label, R.string.session_surface_label, R.string.steam_focus_role_button,
            R.string.steam_focus_role_item, R.string.onboarding_button_stalled, R.string.onboarding_stalled_announce,
            R.string.onboarding_steam_gave_up)) {
            assertTrue(ar.getString(id).any { it in '\u0600'..'\u06FF' })
        }
    }
}
