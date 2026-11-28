package com.droiddeck.launcher.input

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import com.droiddeck.launcher.agent.AgentGuest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * Future Magic Deck: characters the phone keyboard types that have no evdev key on the guest's US layout
 * (Arabic, accented letters, emoji). They are batched and handed to the guest agent's `type-text`, which
 * inserts them into Steam's focused text field (or types them with xdotool).
 */
class GuestText(
    private val send: (String) -> Unit,
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "guest-text").apply { isDaemon = true }
    },
) {
    private val pending = StringBuilder()
    private var scheduled = false

    fun offer(event: KeyEvent): Boolean = offer(event.action, event.unicodeChar)

    fun offer(action: Int, unicodeChar: Int): Boolean {
        if (!isText(unicodeChar)) return false
        if (action != KeyEvent.ACTION_DOWN) return true
        synchronized(pending) {
            pending.appendCodePoint(unicodeChar)
            if (!scheduled) {
                scheduled = true
                scheduler.schedule({ flush() }, BATCH_MS, TimeUnit.MILLISECONDS)
            }
        }
        return true
    }

    fun flush() {
        val text = synchronized(pending) {
            scheduled = false
            pending.toString().also { pending.setLength(0) }
        }
        if (text.isEmpty()) return
        for (chunk in chunks(text)) {
            runCatching { send(chunk) }.onFailure { Log.w(TAG, "typed text not delivered", it) }
        }
    }

    companion object {
        private const val TAG = "GuestText"
        const val BATCH_MS = 40L
        private const val MAX_CHARS = 1024

        /** A12: splits [text] into requests of at most [max] units without cutting a surrogate pair. */
        fun chunks(text: String, max: Int = MAX_CHARS): List<String> {
            require(max >= 2)
            val out = ArrayList<String>()
            var start = 0
            while (start < text.length) {
                var end = minOf(start + max, text.length)
                if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
                out.add(text.substring(start, end))
                start = end
            }
            return out
        }

        @Volatile
        private var shared: GuestText? = null

        fun isText(unicodeChar: Int): Boolean =
            unicodeChar > 0 && !Character.isISOControl(unicodeChar) && unicodeChar != 0xFFFF

        fun forSession(context: Context): GuestText = shared ?: synchronized(this) {
            shared ?: GuestText({ text ->
                AgentGuest.call(context.applicationContext,
                    JSONObject().put("kind", "type-text").put("text", text).put("timeout", 3), 6_000L, true)
            }).also { shared = it }
        }
    }
}
