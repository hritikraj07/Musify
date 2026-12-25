package com.musify.core.text

import kotlinx.serialization.Serializable

@Serializable
enum class TrackVersionTag(val label: String) {
    ACOUSTIC("Acoustic"),
    LIVE("Live"),
    REMIX("Remix"),
    INSTRUMENTAL("Instrumental"),
    REMASTERED("Remastered"),
    EXTENDED("Extended"),
    RADIO_EDIT("Radio Edit"),
    DEMO("Demo"),
    SPED_UP("Sped Up"),
    SLOWED("Slowed")
}

data class ParsedTrackTitle(
    val cleanDisplayTitle: String,
    val normalizedBaseTitle: String,
    val versionTag: TrackVersionTag?,
    val allVersionTags: Set<TrackVersionTag>
)

private val VERSION_MATCHERS: List<Pair<Regex, TrackVersionTag>> = listOf(
    Regex("\\b(acoustic|unplugged)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.ACOUSTIC,
    Regex("\\b(live|in concert|live session|live at)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.LIVE,
    Regex("\\b(remix|rework|flip|bootleg|edit|vip)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.REMIX,
    Regex("\\b(instrumental|karaoke|backing track)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.INSTRUMENTAL,
    Regex("\\b(remaster|remastered)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.REMASTERED,
    Regex("\\b(extended|extended mix|club mix)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.EXTENDED,
    Regex("\\b(radio edit|single edit)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.RADIO_EDIT,
    Regex("\\b(demo)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.DEMO,
    Regex("\\b(sped up|nightcore)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.SPED_UP,
    Regex("\\b(slowed|reverb)\\b", RegexOption.IGNORE_CASE) to TrackVersionTag.SLOWED
)

private val NOISE_PARENTHETICAL_REGEX = Regex(
    "\\s*[(\\[]\\s*(official\\s*(audio|video|music\\s*video|lyric\\s*video|visualizer)|lyrics?|explicit|clean|hq|hd|audio)\\s*[)\\]]",
    RegexOption.IGNORE_CASE
)

private val VERSION_SEGMENT_REGEX = Regex(
    "[(\\[].*?[)\\]]|\\s+-\\s+.*$"
)

private val FEAT_REGEX = Regex(
    "\\s*[(\\[]?(feat\\.|ft\\.|featuring)\\s+[^)\\]]+[)\\]]?",
    RegexOption.IGNORE_CASE
)

// Preserve Unicode combining marks (\p{M}) so Indic matras/viramas/nuktas survive normalization
private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{M}\\p{N}\\s]")
private val MULTI_SPACE_REGEX = Regex("\\s+")

fun parseTrackTitle(rawTitle: String, explicitRemixFlag: Boolean = false): ParsedTrackTitle {
    val trimmed = rawTitle.trim()
    val detectedTags = linkedSetOf<TrackVersionTag>()
    for ((regex, tag) in VERSION_MATCHERS) {
        if (regex.containsMatchIn(trimmed)) {
            detectedTags.add(tag)
        }
    }
    if (explicitRemixFlag && TrackVersionTag.REMIX !in detectedTags) {
        detectedTags.add(TrackVersionTag.REMIX)
    }

    // Strip pure video/audio upload noise for clean display
    val cleanDisplay = trimmed
        .replace(NOISE_PARENTHETICAL_REGEX, "")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
        .ifBlank { trimmed }

    // For deduplication base title, remove version tags and featured artist suffixes so
    // "Song (Remix)" vs "Song - Remix" normalize to same base title while preserving version tags.
    var base = cleanDisplay.replace(FEAT_REGEX, "")
    val segments = VERSION_SEGMENT_REGEX.findAll(base).toList()
    for (match in segments.asReversed()) {
        val seg = match.value
        val hasVersionKeyword = VERSION_MATCHERS.any { (regex, _) -> regex.containsMatchIn(seg) }
        if (hasVersionKeyword) {
            base = base.removeRange(match.range)
        }
    }
    // Also strip trailing standalone version words if not inside parens
    val normalizedBase = normalizeBasicText(base)
        .ifBlank { normalizeBasicText(cleanDisplay) }

    val primaryTag = detectedTags.firstOrNull()
    return ParsedTrackTitle(
        cleanDisplayTitle = cleanDisplay,
        normalizedBaseTitle = normalizedBase,
        versionTag = primaryTag,
        allVersionTags = detectedTags
    )
}

fun normalizeArtistName(rawArtist: String): String {
    val withoutFeat = rawArtist
        .replace(FEAT_REGEX, "")
        .substringBefore(" x ")
        .substringBefore(" X ")
        .substringBefore(",")
        .substringBefore("&")
    return normalizeBasicText(withoutFeat)
        .ifBlank { normalizeBasicText(rawArtist) }
}

fun normalizeAlbumName(rawAlbum: String?): String {
    if (rawAlbum.isNullOrBlank()) return ""
    val stripped = rawAlbum
        .replace(Regex("\\s*[(\\[]?(deluxe|expanded|remastered|edition|single|ep)[)\\]]?", RegexOption.IGNORE_CASE), "")
    return normalizeBasicText(stripped)
}

fun normalizeBasicText(input: String): String {
    return input
        .lowercase()
        .replace("’", "'")
        .replace("'", "")
        .replace(NON_ALNUM_REGEX, " ")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
}
