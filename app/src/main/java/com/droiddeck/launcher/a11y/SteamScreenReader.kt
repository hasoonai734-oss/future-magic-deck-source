package com.droiddeck.launcher.a11y

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.droiddeck.launcher.runtime.LinuxRuntime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File

private val Context.steamScreenReaderStore: DataStore<Preferences> by preferencesDataStore(name = "steam_screen_reader")

/**
 * Future Magic Deck: the app's own switch for Steam's Gaming Mode screen reader.
 *
 * The values live in DataStore. They reach the guest through one JSON request file in the guest
 * home that droiddeck-screenreader (the ScreenReader0/1 stand-in) polls, so the switch works
 * before a session (read at start) and during one (applied live). When Steam's own Accessibility
 * page changes a value, the service records it in a state file and [syncFromGuest] adopts it.
 */
object SteamScreenReader {
    private const val TAG = "SteamScreenReader"

    data class Settings(
        val enabled: Boolean = true,
        /** Steam/Orca scale: 0 slowest … 100 fastest. */
        val rate: Int = 50,
        /** 0 … 10. */
        val pitch: Int = 5,
        /** 0 … 10. */
        val volume: Int = 10,
        val locale: String = "ar",
        val updatedAt: Long = 0L,
    )

    data class GuestState(
        val enabled: Boolean,
        val orcaRunning: Boolean,
        val orcaInstalled: Boolean,
        val status: String,
        val source: String,
        val updated: Long,
        val rate: Int,
        val pitch: Int,
        val volume: Int,
    )

    private val ENABLED = booleanPreferencesKey("enabled")
    private val RATE = intPreferencesKey("rate")
    private val PITCH = intPreferencesKey("pitch")
    private val VOLUME = intPreferencesKey("volume")
    private val LOCALE = stringPreferencesKey("locale")
    private val UPDATED = longPreferencesKey("updated_at")

    private fun read(p: Preferences) = Settings(
        enabled = p[ENABLED] ?: true,
        rate = (p[RATE] ?: 50).coerceIn(0, 100),
        pitch = (p[PITCH] ?: 5).coerceIn(0, 10),
        volume = (p[VOLUME] ?: 10).coerceIn(0, 10),
        locale = p[LOCALE] ?: "ar",
        updatedAt = p[UPDATED] ?: 0L,
    )

    fun settings(context: Context): Flow<Settings> =
        context.applicationContext.steamScreenReaderStore.data.map(::read)

    fun current(context: Context): Settings = runBlocking { settings(context).first() }

    suspend fun update(context: Context, change: (Settings) -> Settings) {
        var next: Settings? = null
        context.applicationContext.steamScreenReaderStore.edit { p ->
            val changed = change(read(p)).copy(updatedAt = System.currentTimeMillis())
            p[ENABLED] = changed.enabled
            p[RATE] = changed.rate.coerceIn(0, 100)
            p[PITCH] = changed.pitch.coerceIn(0, 10)
            p[VOLUME] = changed.volume.coerceIn(0, 10)
            p[LOCALE] = changed.locale
            p[UPDATED] = changed.updatedAt
            next = changed
        }
        next?.let { publish(context, it) }
    }

    private fun configDir(context: Context) = File(LinuxRuntime.rootDir(context), "root/.config/futuremagic-deck")

    fun requestFile(context: Context) = File(configDir(context), "screenreader.json")

    fun stateFile(context: Context) = File(configDir(context), "screenreader-state.json")

    internal fun requestJson(settings: Settings, announce: String? = null): JSONObject {
        val json = JSONObject()
            .put("enabled", settings.enabled)
            .put("rate", settings.rate)
            .put("pitch", settings.pitch)
            .put("volume", settings.volume)
            .put("locale", settings.locale)
            .put("updated", settings.updatedAt)
        if (announce != null) json.put("announce", announce)
        return json
    }

    /** Writes the request the guest service applies; called at session start and on every change. */
    fun publish(context: Context, settings: Settings = current(context), announce: String? = null) {
        if (!File(LinuxRuntime.rootDir(context), "root").isDirectory) return
        val text = requestJson(settings, announce).toString()
        val target = requestFile(context)
        try {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not publish the screen reader request", e)
        }
    }

    fun publishForSession(context: Context) = publish(context, current(context))

    internal fun parseState(text: String): GuestState? = try {
        val o = JSONObject(text)
        GuestState(
            enabled = o.optBoolean("enabled"),
            orcaRunning = o.optBoolean("orcaRunning"),
            orcaInstalled = o.optBoolean("orcaInstalled"),
            status = o.optString("status"),
            source = o.optString("source"),
            updated = o.optLong("updated"),
            rate = o.optDouble("rate", 50.0).toInt(),
            pitch = o.optDouble("pitch", 5.0).toInt(),
            volume = o.optDouble("volume", 10.0).toInt(),
        )
    } catch (_: Exception) {
        null
    }

    fun guestState(context: Context): GuestState? =
        runCatching { stateFile(context).readText() }.getOrNull()?.let(::parseState)

    /** Adopts a change made from Steam's own Accessibility page, so both switches agree. */
    suspend fun syncFromGuest(context: Context) {
        val state = guestState(context) ?: return
        if (state.source != "steam") return
        val mine = settings(context).first()
        if (state.updated <= mine.updatedAt) return
        context.applicationContext.steamScreenReaderStore.edit { p ->
            p[ENABLED] = state.enabled
            p[RATE] = state.rate.coerceIn(0, 100)
            p[PITCH] = state.pitch.coerceIn(0, 10)
            p[VOLUME] = state.volume.coerceIn(0, 10)
            p[UPDATED] = state.updated
        }
    }
}
