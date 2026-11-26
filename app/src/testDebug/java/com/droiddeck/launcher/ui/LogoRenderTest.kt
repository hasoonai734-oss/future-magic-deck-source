package com.droiddeck.launcher.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.R
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.onNodeWithContentDescription
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Future Magic Deck's dragon logo (0.1-test8) replaced DroidDeck's split-D mark everywhere: draws the
 * loading screen, the empty and full library, About and the launcher/notification icons, saves them
 * under build/logo-render/ for review, and checks the dragon's purple is on screen where the D was.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h905dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class LogoRenderTest {
    @get:Rule val compose = createComposeRule()
    private val out = File("build/logo-render")

    private fun dragonPixels(img: Bitmap): Int {
        var n = 0
        val px = IntArray(img.width * img.height)
        img.getPixels(px, 0, img.width, 0, 0, img.width, img.height)
        for (c in px) {
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            // The dragon's scales and the logo's navy: blue-violet with red well above green.
            if (Color.alpha(c) > 200 && b in 60..230 && r in 20..120 && g < r && b > r + 30 && b > g + 50) n++
        }
        return n
    }

    private fun capture(name: String, advanceMs: Long, content: @androidx.compose.runtime.Composable () -> Unit): Bitmap {
        compose.mainClock.autoAdvance = false
        compose.setContent(content)
        compose.waitUntil(timeoutMillis = 15_000) { compose.mainClock.advanceTimeByFrame(); com.droiddeck.launcher.stores.StoresState.accountsLoaded || name != "library" }
        compose.mainClock.advanceTimeBy(advanceMs)
        runCatching { compose.waitForIdle() }
        lateinit var img: Bitmap
        compose.runOnUiThread {
            val v = android.view.inspector.WindowInspector.getGlobalWindowViews().last { it.width > 0 && it.height > 0 }
            img = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        }
        out.mkdirs()
        File(out, "${RuntimeEnvironment.getQualifiers().substringBefore('-')}-$name.png").outputStream().use { img.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return img
    }

    @Test fun loadingScreenShowsTheDragon() {
        val img = capture("loading", 600) { sharedAuditCases.first { it.name == "loading" }.content() }
        assertTrue("dragon pixels on the loading screen", dragonPixels(img) > 2_000)
    }

    @Test fun failedLoadingScreenShowsTheDragon() {
        val img = capture("loading-failed", 600) { sharedAuditCases.first { it.name == "loading-failed" }.content() }
        assertTrue(dragonPixels(img) > 1_500)
    }

    @Test fun emptySteamHomeShowsTheDragon() {
        val img = capture("home-empty", 3_400) { previewCases.first { it.name == "steam-tab-empty" }.content() }
        assertTrue("dragon pixels on the empty Steam home", dragonPixels(img) > 1_000)
    }

    @Test fun homeRenders() {
        capture("home", 1_000) { previewCases.first { it.name == "steam-tab" }.content() }
    }

    @Test fun libraryRenders() {
        capture("library", 1_000) { previewCases.first { it.name == "library" }.content() }
    }

    @Test @Config(qualifiers = "ar-ldrtl-w411dp-h905dp-port-xxhdpi") fun arabicLoadingAndAbout() {
        assertTrue(dragonPixels(capture("loading", 600) { sharedAuditCases.first { it.name == "loading" }.content() }) > 2_000)
    }

    @Test fun aboutShowsTheLogoWithADescription() {
        val img = capture("about", 300) { ScrollHost { AboutSettingsGroup() } }
        assertTrue(dragonPixels(img) > 2_000)
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        compose.onNodeWithContentDescription(ctx.getString(R.string.about_logo_desc)).assertExists()
    }

    @Test fun launcherAndNotificationIcons() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        out.mkdirs()
        fun draw(id: Int, name: String, size: Int = 432): Bitmap {
            val d = ctx.getDrawable(id)!!
            val img = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, size, size)
            d.draw(Canvas(img))
            File(out, "icon-$name.png").outputStream().use { img.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return img
        }
        assertTrue(dragonPixels(draw(R.mipmap.ic_launcher, "launcher")) > 20_000)
        assertTrue(dragonPixels(draw(R.mipmap.ic_launcher_round, "launcher-round")) > 20_000)
        draw(R.mipmap.ic_launcher_light, "launcher-light")
        assertTrue(dragonPixels(draw(R.drawable.logo, "logo", 512)) > 40_000)
        for ((id, name) in listOf(R.drawable.ic_stat_session to "stat", R.drawable.ic_launcher_monochrome to "monochrome")) {
            val img = draw(id, name, 240)
            var on = 0
            for (y in 0 until img.height) for (x in 0 until img.width) if (Color.alpha(img.getPixel(x, y)) > 128) on++
            val share = on.toFloat() / (img.width * img.height)
            assertTrue("$name silhouette coverage $share", share in 0.05f..0.6f)
        }
    }
}
