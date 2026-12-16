package com.serdarkavri.upchord.playback.dsd

/**
 * Whether a DSD file should leave the extractor as DoP instead of decimated
 * PCM.
 *
 * The decision has to be made before the extractor builds its track format,
 * and it depends on two things the extractor cannot see: the setting, and
 * whether bit-perfect output can carry 24-bit PCM at the DoP wire rate right
 * now. PlaybackService installs both through [configure].
 *
 * A false answer is always the old path — 176.4 kHz float PCM — so a DAC that
 * is absent, unpermitted or set to normal output can never be fed DoP by
 * accident.
 */
object DsdOutputPolicy {

    @Volatile
    private var enabled = false

    @Volatile
    private var canCarry: ((wireRate: Int, channels: Int) -> Boolean)? = null

    fun configure(enabled: Boolean, canCarry: ((wireRate: Int, channels: Int) -> Boolean)?) {
        this.enabled = enabled
        this.canCarry = canCarry
    }

    /** [bitRate] is the DSD stream's own rate; DoP carries it at one sixteenth. */
    fun useDop(bitRate: Int, channels: Int): Boolean {
        if (!enabled || channels != DopPacker.CHANNELS || bitRate <= 0) return false
        val wireRate = bitRate / 16
        if (wireRate <= 0) return false
        return canCarry?.invoke(wireRate, channels) ?: false
    }
}
