package com.musify.domain.analytics

import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.ListeningEventType
import kotlinx.serialization.Serializable

enum class AnalyticsDateRange(val label: String) {
    LAST_7_DAYS("7 days"),
    LAST_30_DAYS("30 days"),
    LAST_90_DAYS("90 days"),
    ALL_TIME("All time"),
    CALENDAR_YEAR("This year")
}

@Serializable
data class RankedStatItem(
    val key: String,
    val title: String,
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val totalListenMs: Long,
    val playCount: Int
)

@Serializable
data class PeriodBucket(
    val label: String,
    val totalListenMs: Long,
    val playCount: Int
)

@Serializable
data class ListeningSummary(
    val rangeLabel: String,
    val hasEnoughData: Boolean,
    val totalListenMs: Long,
    val totalPlays: Int,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val uniqueAlbums: Int,
    val topTracks: List<RankedStatItem> = emptyList(),
    val topArtists: List<RankedStatItem> = emptyList(),
    val topAlbums: List<RankedStatItem> = emptyList(),
    val topGenres: List<RankedStatItem> = emptyList(),
    val dailyActivity: List<PeriodBucket> = emptyList(),
    val weeklyActivity: List<PeriodBucket> = emptyList(),
    val monthlyActivity: List<PeriodBucket> = emptyList(),
    val longestStreakDays: Int = 0,
    val activeDays: Int = 0,
    val peakTimeOfDayLabel: String? = null,
    val peakHour: Int? = null,
    val personalityTitle: String? = null,
    val personalityDetail: String? = null,
    val replayCount: Int = 0,
    val distinctNewDiscoveries: Int = 0
)

/**
 * Pure Kotlin/JVM listening analytics & Wrapped calculation engine over real Room
 * [ListeningEvent] records. Zero Android imports so date boundaries, timezones,
 * deduplication, and streak calculations are deterministically unit-testable.
 */
object ListeningAnalyticsEngine {

    private const val MS_PER_DAY = 24L * 60L * 60L * 1000L
    private const val MS_PER_HOUR = 60L * 60L * 1000L
    private const val MS_PER_MIN = 60L * 1000L
    private const val MIN_EVENTS_FOR_PERSONALITY = 3

    fun compute(
        allEvents: List<ListeningEvent>,
        range: AnalyticsDateRange,
        nowMs: Long,
        timezoneOffsetMinutes: Int = 0,
        calendarYear: Int? = null
    ): ListeningSummary {
        val offsetMs = timezoneOffsetMinutes.toLong() * MS_PER_MIN
        val targetYear = calendarYear ?: epochDayToYearMonthDay(localEpochDay(nowMs, offsetMs)).first

        val rangeBounds = boundsFor(range, nowMs, offsetMs, targetYear)
        val rangeLabel = when (range) {
            AnalyticsDateRange.CALENDAR_YEAR -> targetYear.toString()
            else -> range.label
        }

        // Deduplicate by eventId first so retried writes never double-count.
        val uniqueEvents = allEvents
            .distinctBy { it.eventId }
            .filter { it.timestampMs in rangeBounds.first..rangeBounds.second }

        // Only actual listening events contribute to plays & duration (never LIKED/ADDED_TO_PLAYLIST).
        val listeningEvents = uniqueEvents.filter {
            it.eventType == ListeningEventType.MEANINGFUL_LISTEN ||
                it.eventType == ListeningEventType.COMPLETED ||
                it.eventType == ListeningEventType.REPLAYED
        }

        // Collapse overlapping MEANINGFUL_LISTEN / COMPLETED emissions for the same canonical track
        // within a single playback window (60s bucket) keeping the largest recorded duration.
        val dedupedListenWindows = listeningEvents
            .groupBy { "${it.canonicalKey}|${(it.timestampMs + offsetMs) / 60_000L}" }
            .values
            .map { bucket -> bucket.maxByOrNull { it.listenDurationMs } ?: bucket.first() }
            .sortedBy { it.timestampMs }

        if (dedupedListenWindows.isEmpty()) {
            return ListeningSummary(
                rangeLabel = rangeLabel,
                hasEnoughData = false,
                totalListenMs = 0L,
                totalPlays = 0,
                uniqueTracks = 0,
                uniqueArtists = 0,
                uniqueAlbums = 0
            )
        }

        val totalListenMs = dedupedListenWindows.sumOf { e ->
            when {
                e.listenDurationMs > 0L -> e.listenDurationMs
                e.durationMs > 0L -> (e.durationMs * e.completionFraction.coerceIn(0f, 1f)).toLong()
                else -> 0L
            }
        }
        val replayCount = uniqueEvents.count { it.eventType == ListeningEventType.REPLAYED }

        val topTracks = dedupedListenWindows
            .groupBy { it.canonicalKey }
            .map { (key, list) ->
                val sample = list.last()
                RankedStatItem(
                    key = key,
                    title = sample.title,
                    subtitle = sample.artistName,
                    artworkUrl = sample.trackSnapshot?.artwork?.bestForThumbnail(),
                    totalListenMs = list.sumOf(::effectiveDurationMs),
                    playCount = list.size
                )
            }
            .sortedWith(compareByDescending<RankedStatItem> { it.totalListenMs }.thenByDescending { it.playCount })

        val topArtists = dedupedListenWindows
            .groupBy { it.artistName.trim().lowercase().ifBlank { "unknown artist" } }
            .map { (key, list) ->
                val sample = list.last()
                RankedStatItem(
                    key = key,
                    title = sample.artistName.ifBlank { "Unknown Artist" },
                    subtitle = "${list.map { it.canonicalKey }.distinct().size} tracks",
                    artworkUrl = sample.trackSnapshot?.artwork?.bestForThumbnail(),
                    totalListenMs = list.sumOf(::effectiveDurationMs),
                    playCount = list.size
                )
            }
            .sortedWith(compareByDescending<RankedStatItem> { it.totalListenMs }.thenByDescending { it.playCount })

        val topAlbums = dedupedListenWindows
            .filter { !it.albumName.isNullOrBlank() }
            .groupBy { "${it.albumName!!.trim().lowercase()}|${it.artistName.trim().lowercase()}" }
            .map { (key, list) ->
                val sample = list.last()
                RankedStatItem(
                    key = key,
                    title = sample.albumName.orEmpty(),
                    subtitle = sample.artistName,
                    artworkUrl = sample.trackSnapshot?.artwork?.bestForThumbnail(),
                    totalListenMs = list.sumOf(::effectiveDurationMs),
                    playCount = list.size
                )
            }
            .sortedWith(compareByDescending<RankedStatItem> { it.totalListenMs }.thenByDescending { it.playCount })

        val topGenres = dedupedListenWindows
            .filter { !it.genre.isNullOrBlank() }
            .groupBy { it.genre!!.trim().lowercase() }
            .map { (key, list) ->
                RankedStatItem(
                    key = key,
                    title = list.first().genre!!.trim(),
                    totalListenMs = list.sumOf(::effectiveDurationMs),
                    playCount = list.size
                )
            }
            .sortedWith(compareByDescending<RankedStatItem> { it.totalListenMs }.thenByDescending { it.playCount })

        val activeEpochDays = dedupedListenWindows.map { localEpochDay(it.timestampMs, offsetMs) }.distinct().sorted()
        val longestStreak = computeLongestStreak(activeEpochDays)

        val hourCounts = IntArray(24)
        dedupedListenWindows.forEach { ev ->
            val localMs = ev.timestampMs + offsetMs
            val msInDay = ((localMs % MS_PER_DAY) + MS_PER_DAY) % MS_PER_DAY
            val hour = (msInDay / MS_PER_HOUR).toInt().coerceIn(0, 23)
            hourCounts[hour]++
        }
        val peakHour = hourCounts.indices.maxByOrNull { hourCounts[it] } ?: 0
        val peakPeriod = when (peakHour) {
            in 5..11 -> "Morning Listener"
            in 12..16 -> "Afternoon Listener"
            in 17..21 -> "Evening Listener"
            else -> "Late-Night Listener"
        }

        val dailyBuckets = buildDailyBuckets(dedupedListenWindows, offsetMs).takeLast(14)
        val weeklyBuckets = buildWeeklyBuckets(dedupedListenWindows, offsetMs).takeLast(8)
        val monthlyBuckets = buildMonthlyBuckets(dedupedListenWindows, offsetMs).takeLast(12)

        val firstSeenBeforeRange = allEvents
            .filter { it.timestampMs < rangeBounds.first }
            .map { it.canonicalKey }
            .toSet()
        val newDiscoveries = topTracks.count { it.key !in firstSeenBeforeRange }

        val topArtistShare = if (totalListenMs > 0L && topArtists.isNotEmpty()) {
            topArtists.first().totalListenMs.toFloat() / totalListenMs.toFloat()
        } else 0f
        val skipCount = uniqueEvents.count { it.eventType == ListeningEventType.SKIPPED }

        val (personalityTitle, personalityDetail) = if (dedupedListenWindows.size >= MIN_EVENTS_FOR_PERSONALITY) {
            deriveHonestPersonality(
                topArtistName = topArtists.firstOrNull()?.title,
                topArtistShare = topArtistShare,
                uniqueArtists = topArtists.size,
                totalPlays = dedupedListenWindows.size,
                replayCount = replayCount,
                peakHour = peakHour,
                skipCount = skipCount
            )
        } else {
            null to null
        }

        return ListeningSummary(
            rangeLabel = rangeLabel,
            hasEnoughData = dedupedListenWindows.size >= MIN_EVENTS_FOR_PERSONALITY,
            totalListenMs = totalListenMs,
            totalPlays = dedupedListenWindows.size,
            uniqueTracks = topTracks.size,
            uniqueArtists = topArtists.size,
            uniqueAlbums = topAlbums.size,
            topTracks = topTracks.take(10),
            topArtists = topArtists.take(10),
            topAlbums = topAlbums.take(10),
            topGenres = topGenres.take(8),
            dailyActivity = dailyBuckets,
            weeklyActivity = weeklyBuckets,
            monthlyActivity = monthlyBuckets,
            longestStreakDays = longestStreak,
            activeDays = activeEpochDays.size,
            peakTimeOfDayLabel = peakPeriod,
            peakHour = peakHour,
            personalityTitle = personalityTitle,
            personalityDetail = personalityDetail,
            replayCount = replayCount,
            distinctNewDiscoveries = newDiscoveries
        )
    }

    private fun effectiveDurationMs(event: ListeningEvent): Long = when {
        event.listenDurationMs > 0L -> event.listenDurationMs
        event.durationMs > 0L -> (event.durationMs * event.completionFraction.coerceIn(0f, 1f)).toLong()
        else -> 0L
    }

    private fun boundsFor(
        range: AnalyticsDateRange,
        nowMs: Long,
        offsetMs: Long,
        targetYear: Int
    ): Pair<Long, Long> = when (range) {
        AnalyticsDateRange.LAST_7_DAYS -> (nowMs - 7L * MS_PER_DAY) to nowMs
        AnalyticsDateRange.LAST_30_DAYS -> (nowMs - 30L * MS_PER_DAY) to nowMs
        AnalyticsDateRange.LAST_90_DAYS -> (nowMs - 90L * MS_PER_DAY) to nowMs
        AnalyticsDateRange.ALL_TIME -> Long.MIN_VALUE to nowMs
        AnalyticsDateRange.CALENDAR_YEAR -> {
            val startDay = yearMonthDayToEpochDay(targetYear, 1, 1)
            val endDay = yearMonthDayToEpochDay(targetYear, 12, 31)
            (startDay * MS_PER_DAY - offsetMs) to ((endDay + 1L) * MS_PER_DAY - 1L - offsetMs)
        }
    }

    private fun localEpochDay(timestampMs: Long, offsetMs: Long): Long {
        val localMs = timestampMs + offsetMs
        return if (localMs >= 0L) localMs / MS_PER_DAY else (localMs - MS_PER_DAY + 1L) / MS_PER_DAY
    }

    private fun computeLongestStreak(sortedDays: List<Long>): Int {
        if (sortedDays.isEmpty()) return 0
        var best = 1
        var current = 1
        for (i in 1 until sortedDays.size) {
            if (sortedDays[i] == sortedDays[i - 1] + 1L) {
                current++
                if (current > best) best = current
            } else if (sortedDays[i] > sortedDays[i - 1] + 1L) {
                current = 1
            }
        }
        return best
    }

    private fun buildDailyBuckets(events: List<ListeningEvent>, offsetMs: Long): List<PeriodBucket> =
        events.groupBy { localEpochDay(it.timestampMs, offsetMs) }
            .toList()
            .sortedBy { it.first }
            .map { (day, list) ->
                val (_, month, dom) = epochDayToYearMonthDay(day)
                PeriodBucket(
                    label = "${MONTH_SHORT[month - 1]} $dom",
                    totalListenMs = list.sumOf(::effectiveDurationMs),
                    playCount = list.size
                )
            }

    private fun buildWeeklyBuckets(events: List<ListeningEvent>, offsetMs: Long): List<PeriodBucket> =
        events.groupBy { localEpochDay(it.timestampMs, offsetMs) / 7L }
            .toList()
            .sortedBy { it.first }
            .map { (week, list) ->
                val (_, month, dom) = epochDayToYearMonthDay(week * 7L)
                PeriodBucket(
                    label = "Wk ${MONTH_SHORT[month - 1]} $dom",
                    totalListenMs = list.sumOf(::effectiveDurationMs),
                    playCount = list.size
                )
            }

    private fun buildMonthlyBuckets(events: List<ListeningEvent>, offsetMs: Long): List<PeriodBucket> =
        events.groupBy {
            val (y, m, _) = epochDayToYearMonthDay(localEpochDay(it.timestampMs, offsetMs))
            y * 100 + m
        }
            .toList()
            .sortedBy { it.first }
            .map { (ym, list) ->
                val month = ym % 100
                val year = ym / 100
                PeriodBucket(
                    label = "${MONTH_SHORT[(month - 1).coerceIn(0, 11)]} '$year".replace("'$year", "'${year % 100}"),
                    totalListenMs = list.sumOf(::effectiveDurationMs),
                    playCount = list.size
                )
            }

    private fun deriveHonestPersonality(
        topArtistName: String?,
        topArtistShare: Float,
        uniqueArtists: Int,
        totalPlays: Int,
        replayCount: Int,
        peakHour: Int,
        skipCount: Int
    ): Pair<String, String> = when {
        topArtistShare >= 0.45f && !topArtistName.isNullOrBlank() ->
            "The Devoted Fan" to "$topArtistName accounted for ${(topArtistShare * 100).toInt()}% of your listening time."
        replayCount >= 3 || (totalPlays >= 5 && replayCount.toFloat() / totalPlays >= 0.25f) ->
            "The Loop Keeper" to "You replayed your favorites $replayCount time${if (replayCount == 1) "" else "s"} during this window."
        peakHour >= 22 || peakHour <= 4 ->
            "The Night Owl" to "Most of your plays happened after dark (peak around ${formatHour(peakHour)})."
        uniqueArtists.toFloat() / totalPlays.coerceAtLeast(1) >= 0.7f && uniqueArtists >= 4 ->
            "The Explorer" to "You listened across $uniqueArtists distinct artists in $totalPlays plays."
        skipCount > totalPlays ->
            "The Curator" to "You sample selectively to find tracks worth finishing."
        else ->
            "The Steady Listener" to "Balanced listening across $uniqueArtists artists and $totalPlays plays."
    }

    private fun formatHour(hour: Int): String = when {
        hour == 0 -> "12 AM"
        hour < 12 -> "$hour AM"
        hour == 12 -> "12 PM"
        else -> "${hour - 12} PM"
    }

    // Howard Hinnant's civil-from-days / days-from-civil algorithms (pure integer, zero java.time dependency).
    internal fun epochDayToYearMonthDay(epochDay: Long): Triple<Int, Int, Int> {
        val z = epochDay + 719_468L
        val era = (if (z >= 0L) z else z - 146_096L) / 146_097L
        val doe = z - era * 146_097L
        val yoe = (doe - doe / 1_460L + doe / 36_524L - doe / 146_096L) / 365L
        var y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val d = doy - (153L * mp + 2L) / 5L + 1L
        val m = mp + if (mp < 10L) 3L else -9L
        if (m <= 2L) y += 1L
        return Triple(y.toInt(), m.toInt(), d.toInt())
    }

    internal fun yearMonthDayToEpochDay(year: Int, month: Int, day: Int): Long {
        var y = year.toLong()
        val m = month.toLong()
        if (m <= 2L) y -= 1L
        val era = (if (y >= 0L) y else y - 399L) / 400L
        val yoe = y - era * 400L
        val mp = m + if (m > 2L) -3L else 9L
        val doy = (153L * mp + 2L) / 5L + day.toLong() - 1L
        val doe = yoe * 365L + yoe / 4L - yoe / 100L + doy
        return era * 146_097L + doe - 719_468L
    }

    private val MONTH_SHORT = listOf(
        "Jan", "Feb", "Mar", "Apr", "May", "Jun",
        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
    )
}
