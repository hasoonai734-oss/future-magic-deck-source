package com.droiddeck.launcher.screenshots

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.droiddeck.launcher.BuildConfig
import com.droiddeck.launcher.gpu.FrameGen
import com.droiddeck.launcher.gpu.Lossless
import com.droiddeck.launcher.input.SecondScreenMode
import com.droiddeck.launcher.session.SessionService
import com.droiddeck.launcher.session.SessionState
import com.droiddeck.launcher.ui.*
import com.droiddeck.launcher.update.AppUpdates
import com.droiddeck.launcher.update.AppUpdates.Channel
import com.droiddeck.launcher.update.AppUpdates.Follow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Store screenshots of the real Future Magic Deck 0.1 UI (branch screenshots-0.1 only, never the release tag).
 * Phone portrait 1080x2400 = 432x960 dp at 400 dpi; landscape 2400x1080.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StoreScreenshots {
    @get:Rule val compose = createRobolectricComposeRule()
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val out = File("/workspace/fmd/releases/screenshots-0.1")

    @Before @After fun reset() {
        ctx.getSharedPreferences("session", Context.MODE_PRIVATE).edit().clear().commit()
        NavTabs.load(ctx)
        SessionState.running = false
        SessionState.mode = SessionService.MODE_STEAM
        // No third-party store art: never fetch Steam's featured list, so the wall shows the app's own blank capsules.
        val featured = com.droiddeck.launcher.frontend.SteamFeatured
        featured.javaClass.getDeclaredField("loading").apply { isAccessible = true }.let { (it.get(featured) as java.util.concurrent.atomic.AtomicBoolean).set(true) }
        featured.javaClass.getDeclaredMethod("setGames", List::class.java).apply { isAccessible = true }.invoke(featured, emptyList<Any>())
        // The published 0.1 APK is release-signed; the JVM test package is not.
        AppUpdates.javaClass.getDeclaredField("releaseSigned").apply { isAccessible = true }.setBoolean(AppUpdates, true)
    }

    private var view: android.view.View? = null

    private fun lang() = if (ctx.resources.configuration.locales[0].language == "ar") "ar" else "en"

    private fun shot(name: String, settle: Long = 3_000) {
        if (settle > 0) compose.mainClock.advanceTimeBy(settle)
        lateinit var bmp: Bitmap
        compose.runOnUiThread {
            val root = view!!.rootView
            bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(bmp))
        }
        val dir = File(out, lang()).apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent { view = androidx.compose.ui.platform.LocalView.current; DroidDeckTheme { content() } }
    }

    private fun release(): AppUpdates.Release {
        val commit = BuildConfig.SOURCE_COMMIT.ifEmpty { "cbd6c62f31758b43cc0cc664586b97b55323ac9a" }
        val apk = AppUpdates.Apk(
            "future-magic-deck-0.1.apk",
            "https://github.com/hasoonai734-oss/future-magic-deck-apk/releases/download/v0.1/future-magic-deck-0.1.apk",
            173_496_003, "66507f368c703dbaa37e2281fe647179518e2727a5cb3c52af9fbc12d28c382f",
            ctx.packageName, BuildConfig.VERSION_CODE, BuildConfig.RELEASE_SIGNER,
        )
        return AppUpdates.Release("v0.1", "Future Magic Deck 0.1", "", commit, 0, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE,
            System.currentTimeMillis() - 3 * 3600_000L, "https://github.com/hasoonai734-oss/future-magic-deck-apk/releases/tag/v0.1", apk)
    }

    private fun state(ready: Boolean = true, running: Boolean = false, installed: String? = "r9") = FrontEndState(
        installed = installed, ready = ready, available = null, busy = false, stage = "", percent = -1,
        desktopInstalled = ready, offlineAccount = null, offline = false, frameGenLabel = "", romsDir = null, logsEnabled = false,
        steamGames = emptyList(), emulators = emptyList(), running = null, sessionRunning = running,
        buildLabel = BuildConfig.BUILD_LABEL, buildWatermark = false,
        updates = UpdatesState(catalog = AppUpdates.Catalog(stable = release(), preview = null, tests = emptyList(), checkedAt = System.currentTimeMillis()),
            follow = Follow(Channel.STABLE)),
    )

    private fun actions() = FrontEndActions(
        onPlay = {}, onPlayDesktopUi = {}, onSteamGame = {}, onDesktop = {}, onEmulator = {}, onRom = {}, onResume = {},
        onSteamSettings = {}, onDesktopSettings = {}, onInstallPackage = {}, onRemovePackage = {},
        onRuntime = {}, onFrameGenPick = {}, onImportLossless = {}, onProtons = {}, onComponents = {},
        onPerformance = {}, onRoms = {}, onFiles = {}, onLogs = {}, onOffline = {},
        onSetPhantomProcessLimit = { _, _ -> }, onRemoveDesktop = {},
    )

    private fun frontEnd(s: FrontEndState, tab: String? = null, name: String, top: String? = null) {
        SessionState.running = s.sessionRunning
        show { FrontEndScreen(s, actions(), page = null) }
        compose.mainClock.advanceTimeBy(2_000)
        // The updater's build line is a marquee that starts after 700 ms; capture it before it scrolls.
        val quick = tab == "updates"
        if (tab != null) { compose.onNodeWithTag("rail-$tab").performClick(); compose.mainClock.advanceTimeBy(if (quick) 600 else 2_000) }
        if (top != null) scrollToTop(top)
        shot(name, if (quick) 0 else 3_000)
    }

    /** Scrolls the page's main vertical list so the group titled [title] sits near the top. */
    private fun scrollToTop(title: String) {
        val label = title.uppercase()
        val node = compose.onAllNodes(androidx.compose.ui.test.hasText(label), useUnmergedTree = true)[0]
        node.performScrollTo()
        compose.mainClock.advanceTimeBy(1_000)
        val target = node.fetchSemanticsNode().boundsInRoot
        val lists = compose.onAllNodes(androidx.compose.ui.test.hasScrollAction()).fetchSemanticsNodes()
        val list = lists.filter { it.boundsInRoot.top <= target.top && it.boundsInRoot.bottom >= target.bottom && it.boundsInRoot.left <= target.left && it.boundsInRoot.right >= target.right }
            .maxBy { it.boundsInRoot.height }
        val dy = target.top - list.boundsInRoot.top - 8f * ctx.resources.displayMetrics.density
        compose.runOnUiThread { list.config[androidx.compose.ui.semantics.SemanticsActions.ScrollBy].action?.invoke(0f, dy) }
        compose.mainClock.advanceTimeBy(1_000)
    }

    private fun drawerActions() = DrawerActions(steam = true, desktop = false, isHomeApp = false, androidApps = emptyList(), hudOn = false,
        frameGen = FrameGen.Mode.OFF, lossless = Lossless.State.NONE, oscMode = "auto",
        suspendPolicy = "auto", backActionsInverted = false,
        touchMode = "auto", touchAuto = "touchpad", pen = null, onPen = { _, _ -> }, fexPreset = "default",
        secondScreenMode = SecondScreenMode.NONE, secondScreenDisplays = emptyList(), selectedSecondScreenDisplay = 1,
        onHud = {}, onFrameGenPick = {}, onImportLossless = {}, onKeyboard = {}, onHardwareKeyboard = {},
        onSteamMenu = {}, onQam = {}, onOsc = {}, onSuspendPolicy = {}, onBackActionsInverted = {},
        onTouch = {}, onFexPreset = {}, onSecondScreenMode = {}, onSecondScreenDisplay = {},
        onLaunchAndroidApp = { _, _ -> }, onBackground = {}, onShareLogs = {}, onStop = {}, onEndSession = {}, onClose = {})

    private fun deviceMode(name: String) {
        show { Column(Modifier.fillMaxSize().background(Color(0xFF0E1015)).verticalScroll(rememberScrollState())) { DeviceModeSettingsGroup() } }
        shot(name)
    }

    private fun drawer(name: String) {
        SessionState.running = true
        show { Box(Modifier.fillMaxSize().background(Color.Black)) { SessionDrawer(true, SessionDrawerPage.CONTROLLER, false, {}, drawerActions()) } }
        shot(name)
    }

    @Test @Config(qualifiers = "en-w432dp-h960dp-port-400dpi") fun `en_01_firstrun`() { frontEnd(state(ready = false, installed = null), name = "01-firstrun") }
    @Test @Config(qualifiers = "en-w432dp-h960dp-port-400dpi") fun `en_02_home`() { frontEnd(state(running = true), name = "02-home") }
    @Test @Config(qualifiers = "en-w432dp-h960dp-port-400dpi") fun `en_03_settings`() { frontEnd(state(), "setup", "03-settings", top = ctx.getString(com.droiddeck.launcher.R.string.sr_group)) }
    @Test @Config(qualifiers = "en-w432dp-h960dp-port-400dpi") fun `en_04_device`() { frontEnd(state(), "setup", "04-device", top = ctx.getString(com.droiddeck.launcher.R.string.device_mode_group)) }
    @Test @Config(qualifiers = "en-w432dp-h960dp-port-400dpi") fun `en_05_updates`() { frontEnd(state(), "updates", "05-updates") }
    @Test @Config(qualifiers = "en-w432dp-h960dp-port-400dpi") fun `en_06_session_menu`() { drawer("06-session-menu") }
    @Test @Config(qualifiers = "en-w960dp-h432dp-land-400dpi") fun `en_07_session_menu_landscape`() { drawer("07-session-menu-landscape") }
    @Test @Config(qualifiers = "en-w960dp-h432dp-land-400dpi") fun `en_08_home_landscape`() { frontEnd(state(running = true), name = "08-home-landscape") }
    @Test @Config(qualifiers = "en-w960dp-h432dp-land-400dpi") fun `en_09_settings_landscape`() { frontEnd(state(), "setup", "09-settings-landscape", top = ctx.getString(com.droiddeck.launcher.R.string.sr_group)) }
    @Test @Config(qualifiers = "ar-w432dp-h960dp-port-400dpi") fun `ar_01_firstrun`() { frontEnd(state(ready = false, installed = null), name = "01-firstrun") }
    @Test @Config(qualifiers = "ar-w432dp-h960dp-port-400dpi") fun `ar_02_home`() { frontEnd(state(running = true), name = "02-home") }
    @Test @Config(qualifiers = "ar-w432dp-h960dp-port-400dpi") fun `ar_03_settings`() { frontEnd(state(), "setup", "03-settings", top = ctx.getString(com.droiddeck.launcher.R.string.sr_group)) }
    @Test @Config(qualifiers = "ar-w432dp-h960dp-port-400dpi") fun `ar_04_device`() { frontEnd(state(), "setup", "04-device", top = ctx.getString(com.droiddeck.launcher.R.string.device_mode_group)) }
    @Test @Config(qualifiers = "ar-w432dp-h960dp-port-400dpi") fun `ar_05_updates`() { frontEnd(state(), "updates", "05-updates") }
    @Test @Config(qualifiers = "ar-w432dp-h960dp-port-400dpi") fun `ar_06_session_menu`() { drawer("06-session-menu") }
    @Test @Config(qualifiers = "ar-w960dp-h432dp-land-400dpi") fun `ar_07_session_menu_landscape`() { drawer("07-session-menu-landscape") }
    @Test @Config(qualifiers = "ar-w960dp-h432dp-land-400dpi") fun `ar_08_home_landscape`() { frontEnd(state(running = true), name = "08-home-landscape") }
    @Test @Config(qualifiers = "ar-w960dp-h432dp-land-400dpi") fun `ar_09_settings_landscape`() { frontEnd(state(), "setup", "09-settings-landscape", top = ctx.getString(com.droiddeck.launcher.R.string.sr_group)) }
}
