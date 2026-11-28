package com.droiddeck.launcher.runtime

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Audit A21: the Box64 build stamp. */
@RunWith(RobolectricTestRunner::class)
class Box64ComponentTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun staleStampWithoutAShippedPackKeepsWhatIsThere() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = tmp.newFolder("root")
        val pack = File(root, Box64Component.GUEST_PACK).apply { parentFile!!.mkdirs(); writeText("old pack") }
        File(root, Box64Component.STAMP).writeText("10")
        if (Box64Component.packAvailable(context)) return   // only meaningful for a build without a pack
        Box64Component.refreshIfStale(context, root, 32)
        assertTrue(pack.isFile)
        assertTrue(Box64Component.ensure(context, root, 32) == pack)
    }
}
