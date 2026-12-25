package com.musify.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ListeningEventType {
    PLAY_STARTED,
    MEANINGFUL_LISTEN,
    COMPLETED,
    SKIPPED,
    REPLAYED,
    LIKED,
    UNLIKED,
    ADDED_TO_PLAYLIST
}

@Serializable
data class ListeningEvent(
    val eventId: String,
    val trackId: String,
    val canonicalKey: String,
    val title: String,
    val artistName: String,
    val albumName: String? = null,
    val language: String? = null,
    val genre: String? = null,
    val durationMs: Long = 0L,
    val listenDurationMs: Long = 0L,
    val completionFraction: Float = 0f,
    val eventType: ListeningEventType,
    val timestampMs: Long,
    val trackSnapshot: Track? = null
)

@Serializable
data class UserTasteProfile(
    val topArtists: Map<String, Float> = emptyMap(),
    val topLanguages: Map<String, Float> = emptyMap(),
    val topGenres: Map<String, Float> = emptyMap(),
    val topAlbums: Map<String, Float> = emptyMap(),
    val preferredTrackKeys: Map<String, Float> = emptyMap(),
    val skippedTrackKeys: Map<String, Int> = emptyMap(),
    val recentArtists: List<String> = emptyList(),
    val meaningfulEventCount: Int = 0,
    val distinctDaysCount: Int = 0,
    val updatedAtMs: Long = 0L
) {
    val isPersonalizedReady: Boolean
        get() = meaningfulEventCount >= 3 || preferredTrackKeys.size >= 2
}

@Serializable
data class ChartSnapshot(
    val chartKey: String,
    val title: String,
    val sourceLabel: String,
    val isOfficialRanked: Boolean,
    val tracks: List<Track> = emptyList(),
    val fetchedAtMs: Long = 0L
)

/**
 * Classifies track languages accurately without collapsing all Indian music into Hindi.
 */
object LanguageClassifier {

    private val PUNJABI_HINTS = Regex(
        "\\b(punjabi|jatt|yaar|kudi|munda|munde|diljit|ap dhillon|karan aujla|sidhu|moose|shubh|gur sidhu|cheema y|b praak|ammy virk|harrdy sandhu|parmish|sardaar|gal|sohneya|patiala|pind|gabru)\\b",
        RegexOption.IGNORE_CASE
    )
    private val BHOJPURI_HINTS = Regex(
        "\\b(bhojpuri|khesari|pawan singh|dinesh lal|nirahua|akanksha dubey|shilpi raj|samar singh|ritesh pandey|lollipop lagelu|raja ji|piya ji|bhauji)\\b",
        RegexOption.IGNORE_CASE
    )
    private val TAMIL_HINTS = Regex(
        "\\b(tamil|kolaveri|anirudh|sai abhyankkar|paal dabba|yuvan|ilayaraja|harris jayaraj|dhanush|vijay|kollywood|ar rahman tamil)\\b",
        RegexOption.IGNORE_CASE
    )
    private val TELUGU_HINTS = Regex(
        "\\b(telugu|tollywood|devi sri prasad|thaman|mm keeravani|naatu|sid sriram telugu|pushpa telugu)\\b",
        RegexOption.IGNORE_CASE
    )
    private val MALAYALAM_HINTS = Regex(
        "\\b(malayalam|mollywood|sushin shyam|vineeth sreenivasan|malare|premam)\\b",
        RegexOption.IGNORE_CASE
    )
    private val KANNADA_HINTS = Regex(
        "\\b(kannada|sandalwood|sanjith hegde|charan raj)\\b",
        RegexOption.IGNORE_CASE
    )
    private val MARATHI_HINTS = Regex(
        "\\b(marathi|ajay-atul|ajay atul|zingaat|sairat|avadhoot gupte)\\b",
        RegexOption.IGNORE_CASE
    )
    private val BENGALI_HINTS = Regex(
        "\\b(bengali|bangla|anupam roy|rabindra|fossils|rupam islam)\\b",
        RegexOption.IGNORE_CASE
    )
    private val HINDI_HINTS = Regex(
        "\\b(hindi|bollywood|arijit singh|sonu nigam|shreya ghoshal|atif aslam|pritam|vishal|shekhar|mithoon|sachin-jigar|sachin jigar|raju singh|alka yagnik|udit narayan|lata mangeshkar|kishore kumar|kumar sanu|neha kakkar|badshah|honey singh|jubin nautiyal|b praak hindi|darshan raval|arman malik|kk|raaz|aashiqui|brahmastra|t-series|zee music|ishq|pyaar|dil|tum|mera|meri|tere|teri|soniyo|raataan|kesariya|channa|hum|saath|zindagi|mohabbat|sanam|khuda|yaad|baarishein|deewana|humnava)\\b",
        RegexOption.IGNORE_CASE
    )

    fun classify(
        title: String,
        artistName: String,
        albumName: String? = null,
        genre: String? = null,
        explicitLanguage: String? = null,
        tags: List<String> = emptyList()
    ): String? {
        explicitLanguage?.trim()?.takeIf { it.isNotBlank() }?.let { return normalizeLanguageName(it) }

        val genreNorm = genre?.lowercase().orEmpty()
        when {
            genreNorm.contains("bhojpuri") -> return "Bhojpuri"
            genreNorm.contains("punjabi") -> return "Punjabi"
            genreNorm.contains("tamil") -> return "Tamil"
            genreNorm.contains("telugu") -> return "Telugu"
            genreNorm.contains("malayalam") -> return "Malayalam"
            genreNorm.contains("kannada") -> return "Kannada"
            genreNorm.contains("marathi") -> return "Marathi"
            genreNorm.contains("bengali") || genreNorm.contains("bangla") -> return "Bengali"
            genreNorm.contains("haryanvi") -> return "Haryanvi"
            genreNorm.contains("urdu") -> return "Urdu"
            genreNorm.contains("hindi") || genreNorm.contains("bollywood") -> return "Hindi"
        }

        val combined = buildString {
            append(title).append(' ')
            append(artistName).append(' ')
            if (!albumName.isNullOrBlank()) append(albumName).append(' ')
            if (tags.isNotEmpty()) append(tags.joinToString(" "))
        }

        // Check native Unicode scripts first (most reliable signal)
        when {
            combined.any { it in '\u0A00'..'\u0A7F' } -> return "Punjabi"
            combined.any { it in '\u0B80'..'\u0BFF' } -> return "Tamil"
            combined.any { it in '\u0C00'..'\u0C7F' } -> return "Telugu"
            combined.any { it in '\u0D00'..'\u0D7F' } -> return "Malayalam"
            combined.any { it in '\u0C80'..'\u0CFF' } -> return "Kannada"
            combined.any { it in '\u0980'..'\u09FF' } -> return "Bengali"
            combined.any { it in '\u0600'..'\u06FF' } -> return "Urdu"
        }

        // Check explicit regional language markers BEFORE generic Hindi
        when {
            BHOJPURI_HINTS.containsMatchIn(combined) -> return "Bhojpuri"
            TAMIL_HINTS.containsMatchIn(combined) -> return "Tamil"
            TELUGU_HINTS.containsMatchIn(combined) -> return "Telugu"
            MALAYALAM_HINTS.containsMatchIn(combined) -> return "Malayalam"
            KANNADA_HINTS.containsMatchIn(combined) -> return "Kannada"
            MARATHI_HINTS.containsMatchIn(combined) -> return "Marathi"
            BENGALI_HINTS.containsMatchIn(combined) -> return "Bengali"
            PUNJABI_HINTS.containsMatchIn(combined) -> return "Punjabi"
            HINDI_HINTS.containsMatchIn(combined) -> return "Hindi"
            combined.any { it in '\u0900'..'\u097F' } -> return "Hindi"
        }

        if (genreNorm.contains("pop") || genreNorm.contains("rock") || genreNorm.contains("hip-hop") ||
            genreNorm.contains("electronic") || genreNorm.contains("alternative") || genreNorm.contains("r&b")
        ) {
            return "English"
        }
        return null
    }

    fun normalizeLanguageName(raw: String): String {
        val lower = raw.trim().lowercase()
        return when {
            lower.startsWith("hi") || lower.contains("hindi") || lower.contains("bollywood") -> "Hindi"
            lower.startsWith("pa") || lower.contains("punjabi") -> "Punjabi"
            lower.contains("bhojpuri") -> "Bhojpuri"
            lower.startsWith("ta") || lower.contains("tamil") -> "Tamil"
            lower.startsWith("te") || lower.contains("telugu") -> "Telugu"
            lower.startsWith("ml") || lower.contains("malayalam") -> "Malayalam"
            lower.startsWith("kn") || lower.contains("kannada") -> "Kannada"
            lower.startsWith("mr") || lower.contains("marathi") -> "Marathi"
            lower.startsWith("bn") || lower.contains("bengali") || lower.contains("bangla") -> "Bengali"
            lower.startsWith("ur") || lower.contains("urdu") -> "Urdu"
            lower.contains("haryanvi") -> "Haryanvi"
            lower.startsWith("en") || lower.contains("english") -> "English"
            else -> raw.trim().replaceFirstChar { it.uppercase() }
        }
    }
}
