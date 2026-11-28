package com.droiddeck.launcher.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class RootfsPruneTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun touch(root: File, path: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText("x") }

    @Test fun keepsEnglishArabicAndSpeech() {
        val root = tmp.newFolder("linuxfs")
        listOf("usr/share/locale/ar/LC_MESSAGES/a.mo", "usr/share/locale/fr/LC_MESSAGES/a.mo", "usr/share/locale/en_GB/x.mo",
            "usr/lib/locale/C.utf8/LC_CTYPE", "usr/lib/locale/de_DE.utf8/LC_CTYPE", "usr/share/doc/bash/README",
            "usr/share/man/man1/ls.1", "usr/share/espeak-ng-data/voices/!v/f1", "usr/share/espeak-ng-data/lang/fr",
            "usr/share/espeak-ng-data/lang/ar", "usr/share/espeak-ng-data/fr_dict", "usr/share/espeak-ng-data/ar_dict",
            "usr/share/espeak-ng-data/en_dict", "usr/share/fonts/truetype/noto/a.ttf").forEach { touch(root, it) }
        assertTrue(RootfsPrune.apply(root))
        assertTrue(File(root, "usr/share/locale/ar/LC_MESSAGES/a.mo").isFile)
        assertTrue(File(root, "usr/share/locale/en_GB/x.mo").isFile)
        assertFalse(File(root, "usr/share/locale/fr").exists())
        assertTrue(File(root, "usr/lib/locale/C.utf8").isDirectory)
        assertFalse(File(root, "usr/lib/locale/de_DE.utf8").exists())
        assertTrue(File(root, "usr/share/doc").isDirectory)
        assertEquals(0, File(root, "usr/share/doc").list()!!.size)
        assertFalse(File(root, "usr/share/espeak-ng-data/fr_dict").exists())
        assertTrue(File(root, "usr/share/espeak-ng-data/ar_dict").isFile)
        assertTrue(File(root, "usr/share/espeak-ng-data/lang/ar").isFile)
        assertTrue(File(root, "usr/share/espeak-ng-data/voices/!v").isDirectory)
        assertTrue(File(root, "usr/share/fonts/truetype/noto/a.ttf").isFile)
        assertEquals("1", File(root, RootfsPrune.MARKER).readText().trim())
        assertFalse(RootfsPrune.apply(root))
    }

    @Test fun neverFollowsALinkOutOfTheRoot() {
        val outside = tmp.newFolder("outside")
        val victim = touch(outside, "fr/keep.mo")
        val root = tmp.newFolder("root")
        File(root, "usr/share/locale").mkdirs()
        Files.createSymbolicLink(File(root, "usr/share/locale/fr").toPath(), File(outside, "fr").toPath())
        RootfsPrune.apply(root)
        assertTrue(victim.isFile)
        assertFalse(Files.exists(File(root, "usr/share/locale/fr").toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
    }

    @Test fun localeArchiveAndLocaledefSourcesStayUntilBothLocalesAreCompiled() {
        val root = tmp.newFolder("locales")
        listOf("usr/lib/locale/locale-archive", "usr/share/i18n/locales/i18n", "usr/share/i18n/locales/translit_combining",
            "usr/share/i18n/locales/iso14651_t1_common", "usr/share/i18n/locales/en_US", "usr/share/i18n/locales/ar_AE",
            "usr/share/i18n/locales/fr_FR").forEach { touch(root, it) }
        RootfsPrune.apply(root)
        assertTrue(File(root, "usr/lib/locale/locale-archive").isFile)
        listOf("i18n", "translit_combining", "iso14651_t1_common", "en_US", "ar_AE").forEach {
            assertTrue(it, File(root, "usr/share/i18n/locales/$it").isFile)
        }
        assertFalse(File(root, "usr/share/i18n/locales/fr_FR").exists())

        val compiled = tmp.newFolder("compiled")
        listOf("usr/lib/locale/locale-archive", "usr/lib/locale/en_US.utf8/LC_CTYPE", "usr/lib/locale/ar_AE.utf8/LC_CTYPE").forEach { touch(compiled, it) }
        RootfsPrune.apply(compiled)
        assertFalse(File(compiled, "usr/lib/locale/locale-archive").exists())
        assertTrue(File(compiled, "usr/lib/locale/ar_AE.utf8/LC_CTYPE").isFile)
    }

    @Test fun localeRules() {
        assertTrue(RootfsPrune.keptLocale("en_US.UTF-8"))
        assertTrue(RootfsPrune.keptLocale("ar_AE.utf8"))
        assertFalse(RootfsPrune.keptLocale("ar_EG.utf8"))
        assertTrue(RootfsPrune.keptLang("ar"))
        assertTrue(RootfsPrune.keptLang("en-us"))
        assertFalse(RootfsPrune.keptLang("arn"))
    }
}
