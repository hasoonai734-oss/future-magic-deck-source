package com.droiddeck.launcher.input

import android.view.KeyEvent
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestTextTest {
    /** Runs nothing by itself; the test calls flush() when the batch would have fired. */
    private class ManualScheduler : ScheduledThreadPoolExecutor(1) {
        var scheduled = 0
        override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            scheduled++
            return super.schedule({}, 1, TimeUnit.DAYS)
        }
    }

    @Test
    fun longTextIsNeverCutInsideASurrogatePair() {
        val text = "a".repeat(1023) + "😀" + "b".repeat(5)
        val parts = GuestText.chunks(text)
        assertEquals(text, parts.joinToString(""))
        assertEquals(1023, parts[0].length)
        assertTrue(parts.all { it.isEmpty() || !Character.isLowSurrogate(it[0]) })
        assertEquals(listOf("ab", "c"), GuestText.chunks("abc", 2))
        assertEquals(listOf("a", "😀", "b"), GuestText.chunks("a😀b", 2))
    }

    @Test
    fun arabicLettersAreBatchedIntoOneRequest() {
        val sent = mutableListOf<String>()
        val scheduler = ManualScheduler()
        val text = GuestText({ sent += it }, scheduler)
        for (c in "مرحبا") assertTrue(text.offer(KeyEvent.ACTION_DOWN, c.code))
        assertEquals(1, scheduler.scheduled)
        text.flush()
        assertEquals(listOf("مرحبا"), sent)
        scheduler.shutdownNow()
    }

    @Test
    fun keyUpIsConsumedButNotTyped() {
        val sent = mutableListOf<String>()
        val scheduler = ManualScheduler()
        val text = GuestText({ sent += it }, scheduler)
        assertTrue(text.offer(KeyEvent.ACTION_UP, 'ع'.code))
        text.flush()
        assertTrue(sent.isEmpty())
        scheduler.shutdownNow()
    }

    @Test
    fun controlAndEmptyCharactersAreNotText() {
        assertFalse(GuestText.isText(0))
        assertFalse(GuestText.isText('\n'.code))
        assertFalse(GuestText.isText(0xFFFF))
        assertTrue(GuestText.isText('ب'.code))
        assertTrue(GuestText.isText(0x1F600))
    }

    @Test
    fun aFailingSendDoesNotThrow() {
        val scheduler = ManualScheduler()
        val text = GuestText({ throw IllegalStateException("guest down") }, scheduler)
        text.offer(KeyEvent.ACTION_DOWN, 'a'.code)
        text.flush()
        scheduler.shutdownNow()
    }
}
