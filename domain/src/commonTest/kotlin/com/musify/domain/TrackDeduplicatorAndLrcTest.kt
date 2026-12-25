package com.musify.domain

import com.musify.core.text.TrackVersionTag
import com.musify.core.text.splitGraphemeClusters
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.lyrics.LrcParser
import com.musify.domain.model.ArtworkUrls
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrackDeduplicatorAndLrcTest {

    private val deduplicator = TrackDeduplicator()

    private fun track(
        id: String,
        provider: ProviderSource = ProviderSource.AUDIUS,
        title: String,
        artist: String,
        album: String? = null,
        durationMs: Long = 200_000L,
        versionTag: TrackVersionTag? = null,
        largeArt: String? = null
    ) = Track(
        id = "${provider.name.lowercase()}:$id",
        providerId = id,
        provider = provider,
        title = title,
        displayTitle = title,
        versionTag = versionTag,
        artistId = "art_$artist",
        artistName = artist,
        albumName = album,
        durationMs = durationMs,
        artwork = ArtworkUrls(large = largeArt),
        streamUrl = "https://example.com/$id.mp3"
    )

    @Test
    fun deduplicate_mergesIdenticalSongAcrossProviders() {
        val audius = track(
            id = "a1",
            provider = ProviderSource.AUDIUS,
            title = "Horizon (Official Audio)",
            artist = "Solaris",
            album = "Dawn",
            durationMs = 210_000L,
            largeArt = null
        )
        val jamendo = track(
            id = "j1",
            provider = ProviderSource.JAMENDO,
            title = "Horizon",
            artist = "Solaris",
            album = "Dawn",
            durationMs = 211_000L,
            largeArt = "https://img.example.com/1000.jpg"
        )

        val result = deduplicator.deduplicate(listOf(audius, jamendo))
        assertEquals(1, result.size)
        assertEquals("https://img.example.com/1000.jpg", result.first().artwork.large)
    }

    @Test
    fun deduplicate_preservesDistinctVersions_andDifferentArtistsWithSameTitle() {
        val original = track("1", title = "Echoes", artist = "Nova", durationMs = 220_000L)
        val acoustic = track("2", title = "Echoes (Acoustic)", artist = "Nova", durationMs = 205_000L, versionTag = TrackVersionTag.ACOUSTIC)
        val live = track("3", title = "Echoes (Live)", artist = "Nova", durationMs = 250_000L, versionTag = TrackVersionTag.LIVE)
        val remix = track("4", title = "Echoes (Club Remix)", artist = "Nova", durationMs = 260_000L, versionTag = TrackVersionTag.REMIX)
        val instrumental = track("5", title = "Echoes (Instrumental)", artist = "Nova", durationMs = 220_000L, versionTag = TrackVersionTag.INSTRUMENTAL)
        val remastered = track("6", title = "Echoes (Remastered)", artist = "Nova", durationMs = 221_000L, versionTag = TrackVersionTag.REMASTERED)
        val differentArtistSameTitle = track("7", title = "Echoes", artist = "Different Band", durationMs = 220_000L)

        val result = deduplicator.deduplicate(
            listOf(original, acoustic, live, remix, instrumental, remastered, differentArtistSameTitle)
        )
        assertEquals(7, result.size)
    }

    @Test
    fun lrcParser_parsesMultiTimestampsAndFindsActiveLine() {
        val lrc = """
            [00:10.00] First line
            [00:20.50][00:45.00] Chorus line
            [00:30.25] Middle verse
        """.trimIndent()

        val lines = LrcParser.parse(lrc)
        assertEquals(4, lines.size)
        assertEquals("First line", lines[0].text)
        assertEquals(10_000L, lines[0].timestampMs)
        assertEquals("Chorus line", lines[1].text)
        assertEquals(20_500L, lines[1].timestampMs)
        assertEquals("Middle verse", lines[2].text)
        assertEquals(45_000L, lines[3].timestampMs)

        assertEquals(-1, LrcParser.findActiveLineIndex(lines, 5_000L))
        assertEquals(0, LrcParser.findActiveLineIndex(lines, 15_000L))
        assertEquals(1, LrcParser.findActiveLineIndex(lines, 21_000L))
        assertEquals(3, LrcParser.findActiveLineIndex(lines, 60_000L))
        assertTrue(lines.zipWithNext().all { (a, b) -> a.timestampMs <= b.timestampMs })
        assertTrue(lines.all { it.words.isEmpty() })
    }

    @Test
    fun lrcParser_parsesEnhancedWordLevelTimestampsAndTracksActiveWord() {
        val elrc = """
            [00:12.00]<00:12.00>I <00:12.40>wanna <00:13.00>be <00:13.50>yours
            [00:16.00]<00:16.00>Forever
        """.trimIndent()

        val lines = LrcParser.parse(elrc)
        assertEquals(2, lines.size)
        val words = lines[0].words
        assertEquals(4, words.size)
        assertEquals(listOf("I", "wanna", "be", "yours"), words.map { it.text })
        assertEquals(12_400L, words[0].endMs)
        assertEquals(16_000L, words[3].endMs)

        assertEquals(-1, LrcParser.findActiveWordIndex(words, 11_900L))
        assertEquals(0, LrcParser.findActiveWordIndex(words, 12_100L))
        assertEquals(1, LrcParser.findActiveWordIndex(words, 12_650L))
        assertEquals(3, LrcParser.findActiveWordIndex(words, 14_200L))
    }

    @Test
    fun deduplicate_prefersFullTrackOverPreviewForIdenticalRecording() {
        val preview = track(
            id = "prev",
            provider = ProviderSource.ITUNES,
            title = "Horizon",
            artist = "Solaris",
            album = "Dawn",
            durationMs = 30_000L
        ).copy(isPreviewOnly = true, fullDurationMs = 210_000L)

        val full = track(
            id = "full",
            provider = ProviderSource.AUDIUS,
            title = "Horizon",
            artist = "Solaris",
            album = "Dawn",
            durationMs = 210_000L
        ).copy(isPreviewOnly = false, fullDurationMs = 210_000L)

        val merged = deduplicator.deduplicate(listOf(preview, full))
        assertEquals(1, merged.size)
        assertEquals(ProviderSource.AUDIUS, merged.first().provider)
        assertEquals(210_000L, merged.first().durationMs)
    }

    @Test
    fun parseLyricsFileYaml_extractsWordTimestampsAndSkipsEmptyInterludes() {
        val yaml = """
            track_name: Sample Song
            has_word_sync: true
            lines:
              - text: "I'm breathin' slow"
                start_ms: 12000
                end_ms: 15500
                words:
                  - text: 'I''m'
                    start_ms: 12000
                  - text: "breathin'"
                    start_ms: 12450
                  - text: slow
                    start_ms: 13800
              - text: ""
                start_ms: 15500
                end_ms: 17000
                words: []
              - text: "Keep going"
                start_ms: 17000
                end_ms: 19200
                words:
                  - text: Keep
                    start_ms: 17000
                  - text: going
                    start_ms: 17600
        """.trimIndent()

        val lines = LrcParser.parseLyricsFileYaml(yaml)
        assertEquals(2, lines.size)
        assertEquals("I'm breathin' slow", lines[0].text)
        assertEquals(12_000L, lines[0].timestampMs)
        assertEquals(15_500L, lines[0].endTimestampMs)
        assertEquals(listOf("I'm", "breathin'", "slow"), lines[0].words.map { it.text })
        assertEquals(12_450L, lines[0].words[0].endMs)
        assertEquals(15_500L, lines[0].words[2].endMs)
    }

    @Test
    fun splitGraphemeClusters_preservesIndicMatrasAndCombiningMarks() {
        val latin = splitGraphemeClusters("beautiful")
        assertEquals(listOf("b", "e", "a", "u", "t", "i", "f", "u", "l"), latin)

        // Devanagari word with nukta/virama/vowel matra clusters must stay combined per grapheme
        val devanagari = splitGraphemeClusters("तुम्हीं")
        assertEquals(listOf("तु", "म्हीं"), devanagari)
    }
}
