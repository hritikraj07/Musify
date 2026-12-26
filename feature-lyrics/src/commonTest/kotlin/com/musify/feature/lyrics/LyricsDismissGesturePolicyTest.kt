package com.musify.feature.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LyricsDismissGesturePolicyTest {

    @Test
    fun deliberateDownwardPullTriggersDismissExactlyOnce() {
        val policy = LyricsDismissGesturePolicy(dismissThresholdPx = 100f)
        assertFalse(policy.onPullDelta(dx = 0f, dy = 40f, allowDismiss = true))
        assertEquals(40f, policy.accumulatedPullPx)
        assertFalse(policy.onPullDelta(dx = 2f, dy = 35f, allowDismiss = true))
        assertTrue(policy.onPullDelta(dx = -5f, dy = 30f, allowDismiss = true))
        // Repeated drag events after trigger do not double-fire until reset.
        assertFalse(policy.onPullDelta(dx = 0f, dy = 50f, allowDismiss = true))

        // Reset enables repeated back-and-forth transitions.
        policy.reset()
        assertEquals(0f, policy.accumulatedPullPx)
        assertTrue(policy.onPullDelta(dx = 0f, dy = 110f, allowDismiss = true))
    }

    @Test
    fun horizontalDominantAndUpwardScrollGesturesDoNotDismiss() {
        val policy = LyricsDismissGesturePolicy(dismissThresholdPx = 100f)
        // Horizontal drag dominates -> ignored.
        assertFalse(policy.onPullDelta(dx = 120f, dy = 60f, allowDismiss = true))
        assertEquals(0f, policy.accumulatedPullPx)

        // Small downward pull followed by upward scrolling decays cleanly back to zero.
        assertFalse(policy.onPullDelta(dx = 0f, dy = 55f, allowDismiss = true))
        assertFalse(policy.onPullDelta(dx = 0f, dy = -40f, allowDismiss = true))
        assertEquals(15f, policy.accumulatedPullPx)
        assertFalse(policy.onPullDelta(dx = 0f, dy = -80f, allowDismiss = true))
        assertEquals(0f, policy.accumulatedPullPx)

        // Scrolling long lyrics when not at top boundary resets state and never closes.
        assertFalse(policy.onPullDelta(dx = 0f, dy = 150f, allowDismiss = false))
        assertEquals(0f, policy.accumulatedPullPx)
    }
}
