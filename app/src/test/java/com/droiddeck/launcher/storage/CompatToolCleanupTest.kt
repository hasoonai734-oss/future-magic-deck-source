package com.droiddeck.launcher.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Audit A11: the cleanup log stays bounded and keeps its newest lines. */
class CompatToolCleanupTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun logIsTrimmedToItsNewestLines() {
        val file = tmp.newFile("cleanup.log")
        file.writeText((1..200).joinToString("\n", postfix = "\n") { "line %03d".format(it) })
        CompatToolCleanup.trimLog(file, limit = 400)
        val lines = file.readLines()
        assertTrue(file.length() <= 200)
        assertEquals("line 200", lines.last())
        assertEquals((200 - lines.size + 1..200).map { "line %03d".format(it) }, lines)
    }

    @Test fun smallLogIsLeftAlone() {
        val file = tmp.newFile("small.log")
        file.writeText("one\ntwo\n")
        CompatToolCleanup.trimLog(file, limit = 400)
        assertEquals("one\ntwo\n", file.readText())
    }
}
