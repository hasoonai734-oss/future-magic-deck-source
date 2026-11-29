package com.droiddeck.launcher.session

import android.content.Context
import com.droiddeck.launcher.gpu.DeviceMode

/**
 * Future Magic Deck Test 14: optional Steam Gaming Mode (SteamOS-style, off by default).
 *
 * Off, the session starts Steam exactly as before. On, droiddeck-session adds the SteamOS Gaming Mode
 * switches (-steampal and the gamescope-session environment) and the SteamOS helper stubs speak a short
 * note once when Steam asks for something a phone does not have (OS/BIOS/dock updates, fan/TDP).
 *
 * In the experimental Tensor device mode (Mali or PowerVR GPUs) Gaming Mode also holds 60 fps, turns
 * HDR off, draws the Steam UI without GPU compositing and keeps Smart thermal on. Snapdragon is unchanged.
 */
object GamingMode {
    const val TENSOR_FPS_CAP = 60

    data class Plan(
        val enabled: Boolean,
        val tensorTuning: Boolean,
        val env: List<String>,
        val hdrAllowed: Boolean,
        val forceSmartThermal: Boolean,
        val fpsCap: Int,
    ) {
        companion object {
            val OFF = Plan(enabled = false, tensorTuning = false, env = emptyList(), hdrAllowed = true, forceSmartThermal = false, fpsCap = 0)
        }
    }

    fun plan(enabled: Boolean, mode: DeviceMode): Plan {
        if (!enabled) return Plan.OFF
        val tensor = mode == DeviceMode.TENSOR
        val env = buildList {
            add("DD_STEAM_GAMING_MODE=1")
            if (tensor) add("DD_STEAM_GAMING_TENSOR=1")
        }
        return Plan(
            enabled = true,
            tensorTuning = tensor,
            env = env,
            hdrAllowed = !tensor,
            forceSmartThermal = tensor,
            fpsCap = if (tensor) TENSOR_FPS_CAP else 0,
        )
    }

    fun plan(context: Context): Plan = plan(SessionPrefs.steamGamingMode(context), SessionPrefs.deviceMode(context))

    /**
     * Test 15: the plan the running session was started with. The guest's environment is fixed when the
     * session starts, so the app keeps the same Tensor caps and HDR choice until it ends even if the
     * setting or the device mode changes meanwhile. Null when no session runs.
     */
    @Volatile
    var sessionPlan: Plan? = null
        private set

    /**
     * Test 17: Tensor mode's game fps cap as the running session started with it. Before, the heat cap re-read
     * the device mode (and re-probed the phone) on every pacing update, so switching the mode mid-session changed
     * the cap at once while the guest kept the old environment. Null when no session runs.
     */
    @Volatile
    var sessionTensorCap: Int? = null
        private set

    /** Records the plan a session starts with: Gaming Mode applies to Steam sessions only. */
    fun beginSession(steamSession: Boolean, plan: Plan, tensorCap: Int = 0): Plan {
        val effective = if (steamSession) plan else Plan.OFF
        sessionPlan = effective
        sessionTensorCap = tensorCap.coerceAtLeast(0)
        return effective
    }

    fun endSession() {
        sessionPlan = null
        sessionTensorCap = null
    }

    /** The Tensor game cap for the running session, or what the next session would use. */
    fun tensorGameCap(context: Context): Int = sessionTensorCap ?: SessionPrefs.tensorPlan(context).thermalGameCap

    /** The running session's plan, or what the next session would use. */
    fun current(context: Context): Plan = sessionPlan ?: plan(context)

    /** Smart thermal as the session should run it: the player's switch, or forced by Tensor Gaming Mode. */
    fun smartThermal(context: Context): Boolean = SessionPrefs.smartThermal(context) || current(context).forceSmartThermal

    /** The game fps cap for [ThermalPolicy.extraCap]: the tighter of the Tensor plan's cap and Gaming Mode's. */
    fun tensorCap(planCap: Int, gaming: Plan): Int = listOf(planCap, gaming.fpsCap).filter { it > 0 }.minOrNull() ?: 0
}
