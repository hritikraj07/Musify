package com.musify.feature.lyrics

import kotlin.math.abs

/**
 * Pure gesture accumulator coordinating downward swipe-to-Song-Controller navigation on Lyrics
 * without hijacking normal vertical lyric scrolling or horizontal scrubbing.
 */
class LyricsDismissGesturePolicy(
    private val dismissThresholdPx: Float
) {
    var accumulatedPullPx: Float = 0f
        private set

    var triggered: Boolean = false
        private set

    /**
     * Feeds a scroll/drag delta. Only vertically dominant unconsumed downward motion accumulates.
     * Returns `true` exactly once when the pull exceeds [dismissThresholdPx].
     */
    fun onPullDelta(dx: Float, dy: Float, allowDismiss: Boolean): Boolean {
        if (triggered) return false
        if (!allowDismiss) {
            reset()
            return false
        }
        // Ignore predominantly horizontal gestures (e.g. accidental side swipes / scrubbing).
        if (abs(dx) > abs(dy)) {
            return false
        }
        if (dy < 0f) {
            // User scrolled back upward into lyrics; decay pull cleanly.
            accumulatedPullPx = (accumulatedPullPx + dy).coerceAtLeast(0f)
            return false
        }
        accumulatedPullPx += dy
        if (accumulatedPullPx >= dismissThresholdPx) {
            triggered = true
            return true
        }
        return false
    }

    fun reset() {
        accumulatedPullPx = 0f
        triggered = false
    }
}
