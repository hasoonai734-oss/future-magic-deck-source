package com.droiddeck.launcher.fuzz

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.droiddeck.launcher.FrontEndActivity
import com.droiddeck.launcher.frontend.GameLaunchIntent
import com.droiddeck.launcher.frontend.GameRequest
import com.droiddeck.launcher.frontend.SoundtrackShortcuts
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * Test 21 (pre-launch): FrontEndActivity is exported with BROWSABLE droiddeck:// links and the
 * LAUNCH_GAME action, so any web page or app can hand it an intent. Random actions, links and extras
 * are either read as a valid game/soundtrack or ignored; they never throw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class IntentFuzzTest {
    private val random = Random(0x543231)
    private val context get() = RuntimeEnvironment.getApplication()
    private val actions = listOf(Intent.ACTION_VIEW, GameLaunchIntent.ACTION, "app.gamenative.LAUNCH_GAME", Intent.ACTION_MAIN,
        Intent.ACTION_CREATE_SHORTCUT, null, "x")
    private val pieces = listOf("droiddeck://", "game/", "soundtrack/", "settings/", "steam", "epic:", "gog", "-", "0", "1",
        "4294967296", "18446744073709551616", "9".repeat(40), "%00", "%2e%2e/", "../", "?", "#", "&", "=", "/", "://", " ",
        "ب", "😀", "\u0000", "file:///sdcard/a.exe", "content://x/y", "javascript:", "\n")

    private fun randomLink() = buildString { repeat(random.nextInt(0, 8)) { append(pieces[random.nextInt(pieces.size)]) } }

    private fun randomValue(): Any? = when (random.nextInt(7)) {
        0 -> null
        1 -> random.nextInt()
        2 -> random.nextLong()
        3 -> randomLink()
        4 -> random.nextBytes(4)
        5 -> Bundle().apply { putString("k", randomLink()) }
        else -> random.nextDouble()
    }

    private fun randomIntent(): Intent {
        val intent = Intent(actions[random.nextInt(actions.size)])
        if (random.nextBoolean()) intent.data = Uri.parse(randomLink())
        val extras = Bundle()
        repeat(random.nextInt(0, 4)) {
            val key = listOf(GameLaunchIntent.EXTRA_APP_ID, GameLaunchIntent.EXTRA_GAME_SOURCE, "nav", randomLink())[random.nextInt(4)]
            when (val v = randomValue()) {
                null -> extras.putString(key, null)
                is Int -> extras.putInt(key, v)
                is Long -> extras.putLong(key, v)
                is String -> extras.putString(key, v)
                is ByteArray -> extras.putByteArray(key, v)
                is Bundle -> extras.putBundle(key, v)
                is Double -> extras.putDouble(key, v)
            }
        }
        intent.putExtras(extras)
        return intent
    }

    @Test fun randomIntentsAreReadOrIgnoredNeverThrown() {
        repeat(4_000) {
            val intent = randomIntent()
            val game: GameRequest? = GameLaunchIntent.read(context, intent)
            if (game != null) assertTrue(intent.action in setOf(Intent.ACTION_VIEW, GameLaunchIntent.ACTION, "app.gamenative.LAUNCH_GAME"))
            SoundtrackShortcuts.read(intent)
        }
    }

    @Test fun nonPositiveOrOversizedIdsAreRejected() {
        for (bad in listOf("0", "-1", "", "18446744073709551616", "1 1", "1/../2", "%31")) {
            val intent = Intent(GameLaunchIntent.ACTION).putExtra(GameLaunchIntent.EXTRA_APP_ID, bad)
            assertTrue("accepted '$bad'", GameLaunchIntent.read(context, intent) == null)
        }
        assertTrue(GameLaunchIntent.read(context, Intent(GameLaunchIntent.ACTION).putExtra(GameLaunchIntent.EXTRA_APP_ID, 0)) == null)
        assertTrue(GameLaunchIntent.read(context, Intent(GameLaunchIntent.ACTION).putExtra(GameLaunchIntent.EXTRA_APP_ID, -5)) == null)
    }

    @Test fun anUnstartedFrontEndSurvivesRandomReplacementIntents() {
        val activity = org.robolectric.Robolectric.buildActivity(FrontEndActivity::class.java).get()
        val method = FrontEndActivity::class.java.getDeclaredMethod("onNewIntent", Intent::class.java).apply { isAccessible = true }
        repeat(200) {
            try {
                method.invoke(activity, randomIntent().setClass(activity, FrontEndActivity::class.java))
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw AssertionError("onNewIntent threw for a random intent", e.targetException)
            }
        }
    }
}
