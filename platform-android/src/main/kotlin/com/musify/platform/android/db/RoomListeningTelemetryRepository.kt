package com.musify.platform.android.db

import com.musify.data.remote.MusifyJson
import com.musify.domain.model.ChartSnapshot
import com.musify.domain.model.ListeningEvent
import com.musify.domain.model.UserTasteProfile
import com.musify.domain.repository.ListeningTelemetryRepository

class RoomListeningTelemetryRepository(
    db: MusifyDatabase
) : ListeningTelemetryRepository {

    private val dao = db.listeningTelemetryDao()

    override suspend fun recordEvent(event: ListeningEvent) {
        dao.insertEvent(
            ListeningEventEntity(
                eventId = event.eventId,
                trackId = event.trackId,
                canonicalKey = event.canonicalKey,
                eventType = event.eventType.name,
                listenDurationMs = event.listenDurationMs,
                completionFraction = event.completionFraction,
                artistName = event.artistName,
                language = event.language,
                genre = event.genre,
                timestampMs = event.timestampMs,
                payloadJson = MusifyJson.encodeToString(event)
            )
        )
        // Retain 400 days of listening events so calendar-year Wrapped & trends stay complete
        dao.pruneEventsOlderThan(event.timestampMs - RETENTION_MS)
    }

    override suspend fun getRecentEvents(limit: Int): List<ListeningEvent> {
        return dao.getRecentEvents(limit.coerceIn(1, 500)).mapNotNull { entity ->
            runCatching { MusifyJson.decodeFromString<ListeningEvent>(entity.payloadJson) }.getOrNull()
        }
    }

    override suspend fun getEventsInRange(fromMs: Long, toMs: Long): List<ListeningEvent> {
        return dao.getEventsInRange(fromMs, toMs).mapNotNull { entity ->
            runCatching { MusifyJson.decodeFromString<ListeningEvent>(entity.payloadJson) }.getOrNull()
        }
    }

    override suspend fun getAllEvents(): List<ListeningEvent> {
        return dao.getAllEvents().mapNotNull { entity ->
            runCatching { MusifyJson.decodeFromString<ListeningEvent>(entity.payloadJson) }.getOrNull()
        }
    }

    override suspend fun clearListeningHistory() {
        dao.clearAllEvents()
    }

    override suspend fun getTasteProfile(): UserTasteProfile? {
        val entity = dao.getTasteProfile(PROFILE_KEY) ?: return null
        return runCatching { MusifyJson.decodeFromString<UserTasteProfile>(entity.payloadJson) }.getOrNull()
    }

    override suspend fun saveTasteProfile(profile: UserTasteProfile) {
        dao.upsertTasteProfile(
            TasteProfileEntity(
                profileKey = PROFILE_KEY,
                payloadJson = MusifyJson.encodeToString(profile),
                updatedAtMs = profile.updatedAtMs
            )
        )
    }

    override suspend fun getRecentlyRecommendedKeys(sinceMs: Long): Set<String> {
        return dao.getRecentlyRecommendedKeys(sinceMs).toSet()
    }

    override suspend fun markRecommended(canonicalKeys: Collection<String>, recommendedAtMs: Long) {
        if (canonicalKeys.isEmpty()) return
        dao.insertRecommended(
            canonicalKeys.distinct().map { key ->
                RecommendationHistoryEntity(canonicalKey = key, recommendedAtMs = recommendedAtMs)
            }
        )
        dao.pruneRecommendedOlderThan(recommendedAtMs - SEVEN_DAYS_MS)
    }

    override suspend fun getChartSnapshot(chartKey: String): ChartSnapshot? {
        val entity = dao.getChartSnapshot(chartKey) ?: return null
        return runCatching { MusifyJson.decodeFromString<ChartSnapshot>(entity.payloadJson) }.getOrNull()
    }

    override suspend fun saveChartSnapshot(snapshot: ChartSnapshot) {
        dao.upsertChartSnapshot(
            ChartSnapshotEntity(
                chartKey = snapshot.chartKey,
                payloadJson = MusifyJson.encodeToString(snapshot),
                sourceLabel = snapshot.sourceLabel,
                fetchedAtMs = snapshot.fetchedAtMs
            )
        )
    }

    private companion object {
        const val PROFILE_KEY = "primary_user_taste"
        const val RETENTION_MS = 400L * 24L * 60L * 60L * 1000L
        const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
    }
}
