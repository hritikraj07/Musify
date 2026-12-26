package com.musify.domain

import com.musify.domain.analytics.AnalyticsDateRange
import com.musify.domain.analytics.ListeningAnalyticsEngine
import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.ListeningEventType
import com.musify.domain.model.PlaybackDurationPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class ListeningAnalyticsEngineTest {

    private fun event(
        id: String,
        canonicalKey: String,
        title: String,
        artist: String,
        timestampMs: Long,
        type: ListeningEventType = ListeningEventType.MEANINGFUL_LISTEN,
        listenMs: Long = 180_000L,
        durationMs: Long = 200_000L,
        album: String? = "Album A",
        genre: String? = "Indie",
        language: String? = "Hindi"
    ) = ListeningEvent(
        eventId = id,
        trackId = "t_$id",
        canonicalKey = canonicalKey,
        title = title,
        artistName = artist,
        albumName = album,
        genre = genre,
        language = language,
        eventType = type,
        timestampMs = timestampMs,
        listenDurationMs = listenMs,
        durationMs = durationMs,
        completionFraction = if (durationMs > 0L) listenMs.toFloat() / durationMs.toFloat() else 0f
    )

    @Test
    fun emptyHistoryReturnsHonestEmptySummary() {
        val summary = ListeningAnalyticsEngine.compute(
            allEvents = emptyList(),
            range = AnalyticsDateRange.LAST_30_DAYS,
            nowMs = 1_760_000_000_000L
        )
        assertFalse(summary.hasEnoughData)
        assertEquals(0, summary.totalPlays)
        assertEquals(0L, summary.totalListenMs)
        assertNull(summary.personalityTitle)
        assertNull(summary.peakTimeOfDayLabel)
    }

    @Test
    fun deduplicatesEventIdAndSixtySecondOverlapAndIgnoresNonListenEvents() {
        val baseTs = ListeningAnalyticsEngine.yearMonthDayToEpochDay(2026, 6, 15) * 86_400_000L + 10 * 3_600_000L
        val events = listOf(
            // Duplicate eventId
            event("e1", "song_a", "Song A", "Artist 1", baseTs, ListeningEventType.MEANINGFUL_LISTEN, listenMs = 90_000L),
            event("e1", "song_a", "Song A", "Artist 1", baseTs, ListeningEventType.MEANINGFUL_LISTEN, listenMs = 90_000L),
            // Same canonical track inside same 60s bucket with larger duration -> collapses into 1 play keeping 200_000ms
            event("e2", "song_a", "Song A", "Artist 1", baseTs + 20_000L, ListeningEventType.COMPLETED, listenMs = 200_000L),
            // LIKED and PLAY_STARTED must not inflate play count or duration
            event("e3", "song_a", "Song A", "Artist 1", baseTs + 25_000L, ListeningEventType.LIKED, listenMs = 0L),
            event("e4", "song_b", "Song B", "Artist 2", baseTs + 30_000L, ListeningEventType.PLAY_STARTED, listenMs = 0L)
        )
        val summary = ListeningAnalyticsEngine.compute(
            allEvents = events,
            range = AnalyticsDateRange.LAST_30_DAYS,
            nowMs = baseTs + 86_400_000L
        )
        // Below 3 plays -> honest hasEnoughData=false and null personality, while raw count & duration remain exact
        assertFalse(summary.hasEnoughData)
        assertEquals(1, summary.totalPlays)
        assertEquals(200_000L, summary.totalListenMs)
        assertEquals(1, summary.uniqueTracks)
        assertNull(summary.personalityTitle)
    }

    @Test
    fun calculatesStreaksRankingsAndTimezoneYearBoundariesAccurately() {
        // 2025-12-31 23:00 UTC is 2026-01-01 04:30 IST (+330 min)
        val dec31LateUtc = ListeningAnalyticsEngine.yearMonthDayToEpochDay(2025, 12, 31) * 86_400_000L + 23 * 3_600_000L
        val jan2Utc = ListeningAnalyticsEngine.yearMonthDayToEpochDay(2026, 1, 2) * 86_400_000L + 12 * 3_600_000L
        val jan3Utc = ListeningAnalyticsEngine.yearMonthDayToEpochDay(2026, 1, 3) * 86_400_000L + 12 * 3_600_000L

        val events = listOf(
            event("1", "k1", "Alpha", "Artist X", dec31LateUtc, listenMs = 180_000L, genre = "Bollywood"),
            event("2", "k1", "Alpha", "Artist X", jan2Utc, listenMs = 200_000L, type = ListeningEventType.REPLAYED, genre = "Bollywood"),
            event("3", "k2", "Beta", "Artist Y", jan3Utc, listenMs = 210_000L, genre = "Indie")
        )

        val ist2026 = ListeningAnalyticsEngine.compute(
            allEvents = events,
            range = AnalyticsDateRange.CALENDAR_YEAR,
            nowMs = jan3Utc + 3_600_000L,
            timezoneOffsetMinutes = 330,
            calendarYear = 2026
        )
        // All 3 events fall inside 2026 in IST (Jan 1 04:30, Jan 2 17:30, Jan 3 17:30 -> 3-day streak)
        assertEquals(3, ist2026.totalPlays)
        assertEquals(3, ist2026.activeDays)
        assertEquals(3, ist2026.longestStreakDays)
        assertEquals("Alpha", ist2026.topTracks.first().title)
        assertEquals("Artist X", ist2026.topArtists.first().title)
        assertEquals("The Devoted Fan", ist2026.personalityTitle) // Artist X > 45% share
        assertEquals(1, ist2026.replayCount)

        val utc2026 = ListeningAnalyticsEngine.compute(
            allEvents = events,
            range = AnalyticsDateRange.CALENDAR_YEAR,
            nowMs = jan3Utc + 3_600_000L,
            timezoneOffsetMinutes = 0,
            calendarYear = 2026
        )
        // In UTC, Dec 31 23:00 stays in 2025 -> only 2 plays in 2026
        assertEquals(2, utc2026.totalPlays)
    }

    @Test
    fun playbackDurationPolicyHandlesPreviewsAndPrematureCutoffs() {
        // Real preview never triggers retry loop
        val previewDecision = PlaybackDurationPolicy.evaluateCompletion(
            currentPositionMs = 29_500L,
            canonicalDurationMs = 240_000L,
            playerDurationMs = 30_000L,
            isPreviewOnly = true,
            retriesUsed = 0
        )
        assertIs<PlaybackDurationPolicy.CompletionDecision.AllowEnd>(previewDecision)

        // Premature cutoff on full-length track recovers up to MAX_CUTOFF_RETRIES
        val firstCutoff = PlaybackDurationPolicy.evaluateCompletion(
            currentPositionMs = 42_000L,
            canonicalDurationMs = 240_000L,
            playerDurationMs = 240_000L,
            isPreviewOnly = false,
            retriesUsed = 0
        )
        assertIs<PlaybackDurationPolicy.CompletionDecision.RecoverPrematureCutoff>(firstCutoff)
        assertEquals(42_000L, firstCutoff.resumePositionMs)
        assertEquals(1, firstCutoff.retryAttempt)

        // Exhausted retries allow clean progression
        val exhausted = PlaybackDurationPolicy.evaluateCompletion(
            currentPositionMs = 42_000L,
            canonicalDurationMs = 240_000L,
            playerDurationMs = 240_000L,
            isPreviewOnly = false,
            retriesUsed = PlaybackDurationPolicy.MAX_CUTOFF_RETRIES
        )
        assertIs<PlaybackDurationPolicy.CompletionDecision.AllowEnd>(exhausted)

        // Display duration trusts decoded player duration over stale canonical value
        assertEquals(185_000L, PlaybackDurationPolicy.computeDisplayDurationMs(240_000L, 185_000L))
        assertEquals(240_000L, PlaybackDurationPolicy.computeDisplayDurationMs(240_000L, 0L))
    }
}
