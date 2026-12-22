package com.usbboost.app

import kotlin.math.pow

data class MaximizerParams(
    val useDynamics: Boolean,
    val inputGainDb: Float,
    val presenceDb: Float,
    val bassPostGainDb: Float,
    val midPostGainDb: Float,
    val highPostGainDb: Float,
    val mbcRatio: Float,
    val mbcThresholdDb: Float,
    val limiterThresholdDb: Float,
    val limiterPostGainDb: Float,
    val loudnessEnhancerMb: Int
) {
    /** Headline: vocal/music-band makeup. 19 dB ≈ 9× vs dry, 3× on top of 2.5.0. */
    val displayedDb: Float
        get() = if (useDynamics) midPostGainDb else loudnessEnhancerMb / 100f

    val enabled: Boolean get() = displayedDb > 0.05f
}

object BoostLogic {
    /** 6 dB = 2× amplitude, 9.5 dB ≈ 3×. 2.5.0 car max was THREE_X_DB. */
    const val TWO_X_DB = 6f
    const val THREE_X_DB = 9.5f
    /** Another 2× on top of 2.5.0's +9.5 dB. */
    const val EXTRA_2X_DB = 15.5f
    /** Usable extra ~3× vs 2.5.0 (~9× vs dry). Full-slider car target. */
    const val EXTRA_3X_DB = 19f
    /** Extra ~6× vs 2.5.0 if a device can take it (~18× vs dry). */
    const val EXTRA_6X_DB = 25.1f

    fun millibels(percent: Int): Int {
        return ((percent.coerceIn(0, 100) / 100f) * BoostSettings.MAX_BOOST_DB * 100f).toInt()
    }

    fun boostDecibels(percent: Int): Float {
        return (percent.coerceIn(0, 100) / 100f) * BoostSettings.MAX_BOOST_DB
    }

    fun appliedDecibels(percent: Int, carActive: Boolean): Float =
        maximizerParams(percent, carActive).displayedDb

    fun amplitudeMultiplier(db: Float): Float = 10f.pow(db / 20f)

    /**
     * LoudnessEnhancer target when DynamicsProcessing is missing.
     * AOSP has no millibel cap — request the same headline as the car maximizer.
     */
    fun loudnessFallbackMb(percent: Int, carActive: Boolean): Int {
        val t = percent.coerceIn(0, 100) / 100f
        if (t <= 0f) return 0
        val db = if (carActive) EXTRA_3X_DB * t else 8f * t
        return (db * 100f).toInt()
    }

    /**
     * USB/car: upward-loudness maximizer (MBC makeup on mids + limiter).
     * Peaks stay near 0 dBFS; full slider is another ~3× vs 2.5.0 (~9× vs dry).
     * Input drive + stronger MBC lift RMS toward ~6× extra on dynamic tracks.
     * Phone speaker: LoudnessEnhancer only, so pockets do not get the car treatment.
     */
    fun maximizerParams(percent: Int, carActive: Boolean): MaximizerParams {
        val t = percent.coerceIn(0, 100) / 100f
        if (t <= 0f) {
            return MaximizerParams(
                useDynamics = false,
                inputGainDb = 0f,
                presenceDb = 0f,
                bassPostGainDb = 0f,
                midPostGainDb = 0f,
                highPostGainDb = 0f,
                mbcRatio = 1f,
                mbcThresholdDb = 0f,
                limiterThresholdDb = -0.3f,
                limiterPostGainDb = 0f,
                loudnessEnhancerMb = 0
            )
        }
        if (!carActive) {
            return MaximizerParams(
                useDynamics = false,
                inputGainDb = 0f,
                presenceDb = 0f,
                bassPostGainDb = 0f,
                midPostGainDb = 0f,
                highPostGainDb = 0f,
                mbcRatio = 1f,
                mbcThresholdDb = 0f,
                limiterThresholdDb = -0.3f,
                limiterPostGainDb = 0f,
                loudnessEnhancerMb = (8f * t * 100f).toInt()
            )
        }
        return MaximizerParams(
            useDynamics = true,
            inputGainDb = 6.5f * t,
            presenceDb = 2.6f * t,
            bassPostGainDb = 11.5f * t,
            midPostGainDb = EXTRA_3X_DB * t,
            highPostGainDb = 14.5f * t,
            mbcRatio = 1.8f + 1.6f * t,
            mbcThresholdDb = -16f - 12f * t,
            limiterThresholdDb = -0.3f,
            limiterPostGainDb = 2.2f * t,
            loudnessEnhancerMb = 0
        )
    }

    /**
     * Never returns the whole-phone mix (0) alongside a player's own session:
     * that would boost the same music twice.
     */
    fun sessionsToProcess(
        discovered: Set<Int>,
        legacyMode: Boolean,
        source: MusicSource = MusicSource.SPOTIFY,
        packages: Map<Int, String> = emptyMap(),
        playing: Set<Int> = emptySet()
    ): Set<Int> {
        // Knowing exactly what is playing beats any guess, whichever app it is.
        if (playing.isNotEmpty()) return playing
        if (source == MusicSource.YOUTUBE) return setOf(0)
        // Skip sessions left behind by the other player, or we would report
        // "Live" while attached to something that is no longer playing.
        val real = discovered.filter { id ->
            val fromYouTubeMusic = packages[id] == MusicSource.YOUTUBE_MUSIC.packageName
            id > 0 && fromYouTubeMusic == (source == MusicSource.YOUTUBE_MUSIC)
        }.toSet()
        if (real.isNotEmpty()) return real
        if (legacyMode) return setOf(0)
        return emptySet()
    }

    fun shouldApplyEffects(enabled: Boolean, autoCarMode: Boolean, carActive: Boolean): Boolean {
        if (!enabled) return false
        return !autoCarMode || carActive
    }

    fun isRealSession(id: Int): Boolean = id > 0

    /** The whole-phone mix is a proper target for YouTube, only a stopgap for the rest. */
    fun countsAsAttached(id: Int, source: MusicSource): Boolean =
        isRealSession(id) || (id == 0 && source == MusicSource.YOUTUBE)

    fun eqWantsOn(boostPercent: Int, eq: EqBands): Boolean =
        boostPercent > 0 || !eq.isFlat()

    fun eqToneWantsOn(eq: EqBands): Boolean = !eq.isFlat()

    /**
     * Tone shape only. Boost/volume lives on the maximizer — stuffing the same
     * preamp into every EQ band clips on USB DACs and a limiter then ducks the mix.
     */
    fun eqBandMillibels(
        centerHz: Float,
        eq: EqBands,
        min: Short,
        max: Short
    ): Short {
        val mb = EqShapes.dbFor(centerHz, eq) * 100
        return mb.coerceIn(min.toInt(), max.toInt()).toShort()
    }

    /** Last-resort when neither maximizer nor LoudnessEnhancer can attach. */
    fun eqBandMillibelsWithPreamp(
        centerHz: Float,
        boostPercent: Int,
        eq: EqBands,
        min: Short,
        max: Short
    ): Short {
        val mb = millibels(boostPercent) + EqShapes.dbFor(centerHz, eq) * 100
        return mb.coerceIn(min.toInt(), max.toInt()).toShort()
    }

    fun bumpBoost(percent: Int, delta: Int): Int = (percent + delta).coerceIn(0, 100)
}
