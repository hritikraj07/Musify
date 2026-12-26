package com.musify.domain.model

/**
 * Separates display duration from premature end-of-track cutoff detection.
 *
 * - [computeDisplayDurationMs] trusts the decoded player duration once available so UI bars
 *   never flicker or retain stale lengths from a previous track.
 * - [evaluateCompletion] detects premature end-of-stream transitions against canonical full-track
 *   duration without ever masquerading a genuine 30-second promotional preview as a full track.
 */
object PlaybackDurationPolicy {

    const val PREMATURE_CUTOFF_THRESHOLD_MS = 3_000L
    const val MAX_CUTOFF_RETRIES = 2

    sealed interface CompletionDecision {
        data object AllowEnd : CompletionDecision
        data class RecoverPrematureCutoff(
            val resumePositionMs: Long,
            val retryAttempt: Int
        ) : CompletionDecision
    }

    fun computeDisplayDurationMs(canonicalDurationMs: Long, playerDurationMs: Long): Long {
        if (playerDurationMs > 0L) return playerDurationMs
        return canonicalDurationMs.coerceAtLeast(0L)
    }

    fun computeEffectiveDurationMs(canonicalDurationMs: Long, playerDurationMs: Long): Long =
        maxOf(canonicalDurationMs.coerceAtLeast(0L), playerDurationMs.coerceAtLeast(0L))

    fun evaluateCompletion(
        currentPositionMs: Long,
        canonicalDurationMs: Long,
        playerDurationMs: Long,
        isPreviewOnly: Boolean,
        retriesUsed: Int
    ): CompletionDecision {
        // Real preview clips are expected to end around 30s — never retry-loop them.
        if (isPreviewOnly) return CompletionDecision.AllowEnd
        val safePos = currentPositionMs.coerceAtLeast(0L)
        if (playerDurationMs > 0L && (playerDurationMs - safePos) <= PREMATURE_CUTOFF_THRESHOLD_MS) {
            return CompletionDecision.AllowEnd
        }
        if (canonicalDurationMs <= 0L) return CompletionDecision.AllowEnd
        val remaining = canonicalDurationMs - safePos
        return if (remaining > PREMATURE_CUTOFF_THRESHOLD_MS && retriesUsed < MAX_CUTOFF_RETRIES) {
            CompletionDecision.RecoverPrematureCutoff(
                resumePositionMs = safePos,
                retryAttempt = retriesUsed + 1
            )
        } else {
            CompletionDecision.AllowEnd
        }
    }
}
