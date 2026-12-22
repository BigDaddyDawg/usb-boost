package com.usbboost.app

/**
 * Audio session IDs for other apps are not in the public SDK.
 * We recover them from effect-control broadcasts, dumpsys audio, and (rarely)
 * AudioPlaybackConfiguration.toString() when the system has not anonymized them.
 */
object SessionIds {
    private val STARTED = Regex("""\bstate:started\b""")
    private val MUSIC_USAGE = Regex("""\busage=USAGE_(MEDIA|GAME|UNKNOWN)\b""")
    private val TO_STRING = Regex("""(?i)sessionId\s*[:=]\s*(\d+)""")

    /**
     * Sessions playing music right now, from `dumpsys audio`. Paused players,
     * calls, alarms and navigation prompts are left alone.
     */
    fun playingFromDump(text: String): Set<Int> {
        return text.lineSequence()
            .filter { it.trimStart().startsWith("AudioPlaybackConfiguration") }
            .filter { STARTED.containsMatchIn(it) && MUSIC_USAGE.containsMatchIn(it) }
            .mapNotNull { fromPlaybackToString(it) }
            .toSet()
    }

    fun fromPlaybackToString(text: String): Int? {
        return TO_STRING.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    }
}
