package com.musify.feature.settings

import com.musify.core.time.currentTimeMillis
import com.musify.domain.analytics.AnalyticsDateRange
import com.musify.domain.analytics.ListeningAnalyticsEngine
import com.musify.domain.analytics.ListeningSummary
import com.musify.domain.model.ListeningEvent
import com.musify.domain.repository.ListeningTelemetryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StatsAndWrappedUiState(
    val isLoading: Boolean = true,
    val selectedRange: AnalyticsDateRange = AnalyticsDateRange.LAST_30_DAYS,
    val summary: ListeningSummary = ListeningSummary(
        rangeLabel = AnalyticsDateRange.LAST_30_DAYS.label,
        hasEnoughData = false,
        totalListenMs = 0L,
        totalPlays = 0,
        uniqueTracks = 0,
        uniqueArtists = 0,
        uniqueAlbums = 0
    ),
    val totalRecordedEvents: Int = 0,
    val statusMessage: String? = null
)

class StatsAndWrappedViewModel(
    private val telemetryRepository: ListeningTelemetryRepository,
    private val timezoneOffsetMinutesProvider: () -> Int = { 0 },
    private val clockMs: () -> Long = { currentTimeMillis() }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var cachedEvents: List<ListeningEvent> = emptyList()

    private val _uiState = MutableStateFlow(StatsAndWrappedUiState())
    val uiState: StateFlow<StatsAndWrappedUiState> = _uiState.asStateFlow()

    fun refresh() {
        scope.launch {
            _uiState.update { it.copy(isLoading = true, statusMessage = null) }
            val events = runCatching { telemetryRepository.getAllEvents() }.getOrDefault(emptyList())
            cachedEvents = events
            val range = _uiState.value.selectedRange
            val summary = ListeningAnalyticsEngine.compute(
                allEvents = events,
                range = range,
                nowMs = clockMs(),
                timezoneOffsetMinutes = timezoneOffsetMinutesProvider()
            )
            _uiState.update {
                it.copy(
                    isLoading = false,
                    summary = summary,
                    totalRecordedEvents = events.size
                )
            }
        }
    }

    fun selectRange(range: AnalyticsDateRange) {
        val summary = ListeningAnalyticsEngine.compute(
            allEvents = cachedEvents,
            range = range,
            nowMs = clockMs(),
            timezoneOffsetMinutes = timezoneOffsetMinutesProvider()
        )
        _uiState.update {
            it.copy(
                selectedRange = range,
                summary = summary
            )
        }
    }

    fun deleteAllListeningHistory() {
        scope.launch {
            telemetryRepository.clearListeningHistory()
            cachedEvents = emptyList()
            val range = _uiState.value.selectedRange
            val emptySummary = ListeningAnalyticsEngine.compute(
                allEvents = emptyList(),
                range = range,
                nowMs = clockMs(),
                timezoneOffsetMinutes = timezoneOffsetMinutesProvider()
            )
            _uiState.update {
                it.copy(
                    summary = emptySummary,
                    totalRecordedEvents = 0,
                    statusMessage = "Listening history deleted from this device."
                )
            }
        }
    }
}
