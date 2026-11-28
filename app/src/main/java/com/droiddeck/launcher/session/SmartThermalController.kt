package com.droiddeck.launcher.session

/**
 * Future Magic Deck: optional Smart thermal (off by default). Above [hotC] battery temperature (or Android's
 * thermal headroom / moderate status) it steps the frame cap down one level (60, 45, 30) at most every
 * [downDwellMs]; after [upDwellMs] below [coolC] it steps back up. The first step down is announced, at most
 * once every [noticeEveryMs].
 */
class SmartThermalController(
    private val hotC: Float = 40f,
    private val coolC: Float = 37f,
    private val hotHeadroom: Float = 0.85f,
    private val coolHeadroom: Float = 0.7f,
    private val downDwellMs: Long = 20_000L,
    private val upDwellMs: Long = 60_000L,
    private val noticeEveryMs: Long = 600_000L,
) {
    enum class Notice { NONE, THROTTLED }

    var level = 0
        private set
    private var lastStepMs = NEVER
    private var coolSinceMs = -1L
    private var lastNoticeMs = NEVER

    val cap: Int get() = CAPS[level]

    fun reset() {
        level = 0
        lastStepMs = NEVER
        coolSinceMs = -1L
    }

    fun update(nowMs: Long, batteryC: Float?, headroom: Float?, status: Int): Notice {
        val hot = (batteryC != null && batteryC >= hotC) || (headroom != null && headroom >= hotHeadroom) ||
            status >= ThermalPolicy.STATUS_MODERATE
        val cool = (batteryC != null || headroom != null) && (batteryC == null || batteryC < coolC) &&
            (headroom == null || headroom < coolHeadroom) && status < ThermalPolicy.STATUS_MODERATE
        if (hot) {
            coolSinceMs = -1L
            val previous = level
            if (previous >= MAX_LEVEL || nowMs - lastStepMs < downDwellMs) return Notice.NONE
            level = previous + 1
            lastStepMs = nowMs
            if (previous != 0 || nowMs - lastNoticeMs < noticeEveryMs) return Notice.NONE
            lastNoticeMs = nowMs
            return Notice.THROTTLED
        }
        if (!cool) {
            coolSinceMs = -1L
            return Notice.NONE
        }
        if (coolSinceMs < 0) coolSinceMs = nowMs
        if (level <= 0 || nowMs - coolSinceMs < upDwellMs) return Notice.NONE
        level--
        lastStepMs = nowMs
        coolSinceMs = nowMs
        return Notice.NONE
    }

    companion object {
        const val MAX_LEVEL = 3
        private val CAPS = intArrayOf(0, 60, 45, 30)
        private const val NEVER = Long.MIN_VALUE / 2

        /** BatteryManager's EXTRA_TEMPERATURE in tenths of a degree; null when missing or implausible. */
        fun batteryCelsius(tenths: Int): Float? {
            if (tenths == Int.MIN_VALUE) return null
            return (tenths / 10f).takeIf { it in -20f..90f }
        }

        fun headroomOrNull(value: Float): Float? = value.takeIf { !it.isNaN() && it >= 0f }
    }
}
