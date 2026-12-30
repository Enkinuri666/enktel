package tv.enktel.app.player

/** Whether the segment being loaded will arrive in time. Pure. See LateSegmentTest. */
object LateSegment {

    /** Too soon to tell before this. */
    const val SETTLE_MS = 1_500L

    /** A segment due to arrive this soon is worth waiting for, late or not. */
    const val NEARLY_THERE_MS = 1_500L

    /**
     * @param bitrate what the segment's quality is advertised at
     * @param neededInMs how long until the picture gets to this segment
     * @return the speed of the connection in bits a second, when the segment
     *   will be late and the lowest quality would arrive sooner; otherwise 0
     */
    fun rateWhenLate(
        bitrate: Int,
        lowestBitrate: Int,
        durationMs: Long,
        loadedBytes: Long,
        elapsedMs: Long,
        neededInMs: Long,
    ): Long {
        if (bitrate <= 0 || lowestBitrate <= 0 || lowestBitrate >= bitrate) return 0
        if (durationMs <= 0 || elapsedMs < SETTLE_MS) return 0
        // Nothing at all may be a server that is slow to answer, not a slow line.
        val rate = loadedBytes * 8_000 / elapsedMs
        if (rate <= 0) return 0
        val leftMs = (bitrate * durationMs / 1_000 - loadedBytes * 8) * 1_000 / rate
        if (leftMs < NEARLY_THERE_MS || leftMs < neededInMs) return 0
        val lowestMs = lowestBitrate * durationMs / rate
        return if (lowestMs < leftMs * 3 / 4) rate else 0
    }
}
