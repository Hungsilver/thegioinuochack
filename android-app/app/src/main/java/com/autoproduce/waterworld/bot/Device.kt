package com.autoproduce.waterworld.bot

import com.autoproduce.waterworld.core.Frame
import com.autoproduce.waterworld.core.PointF2

/**
 * What a bot needs from the phone. All coordinates are reference coordinates (screen scaled to
 * 1080 px wide, see [Frame]). Implemented by the capture service; faked in unit tests.
 */
interface Device {
    /** A frame newer than [afterSeq] (waits up to [timeoutMs]); falls back to the latest frame. */
    suspend fun frame(afterSeq: Long = -1L, timeoutMs: Long = 1500L): Frame

    suspend fun tap(p: PointF2, holdMs: Long = 45L): Boolean

    /**
     * Smooth one-finger drag through [points]. [holdStartMs] keeps the finger still first (lets the
     * game "pick up" a seed/sickle); [holdEndMs] keeps it still before release (no fling inertia).
     */
    suspend fun drag(points: List<PointF2>, moveMs: Long, holdStartMs: Long = 0L, holdEndMs: Long = 0L): Boolean

    /** Moves our own bubble elsewhere: it may hide just what would tell which screen this is. */
    suspend fun uncover() {}
}

/** Thrown to stop a bot safely with a message for the user. */
class StopBot(message: String) : Exception(message)
