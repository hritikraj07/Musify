package com.musify.domain

import com.musify.core.text.TrackVersionTag
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.model.ProviderSource
import com.musify.domain.model.Track
import com.musify.domain.search.SearchRanker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchRankerTest {

    private val ranker = SearchRanker()
    private val deduplicator = TrackDeduplicator()

    private fun song(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        provider: ProviderSource = ProviderSource.ITUNES,
        versionTag: TrackVersionTag? = null,
        durationMs: Long = 240_000L
    ) = Track(
        id = id,
        providerId = id,
        provider = provider,
        title = title,
        displayTitle = title,
        versionTag = versionTag,
        artistId = "art_$artist",
        artistName = artist,
        albumName = album,
        durationMs = durationMs,
        streamUrl = "https://example.com/$id.m4a",
        isStreamable = true
    )

    @Test
    fun soniyoQuery_ranksIndianOriginalAboveUnrelatedEnglishAndCovers() {
        val unrelated = song("a1", "Sonic Energy", "Kasra & Enei", provider = ProviderSource.AUDIUS)
        val cover = song("a2", "Soniyo (Acoustic Cover)", "Indie Artist", provider = ProviderSource.AUDIUS, versionTag = TrackVersionTag.ACOUSTIC)
        val remix = song("i1", "Soniyo (Club Remix)", "DJ Example", versionTag = TrackVersionTag.REMIX)
        val original = song(
            id = "i2",
            title = "Soniyo (From \"Raaz - The Mystery Continues\")",
            artist = "Raju Singh, KK & Sonu Nigam",
            album = "Raaz - The Mystery Continues (Original Motion Picture Soundtrack)"
        )

        val ranked = ranker.rankTracks("Soniyo", listOf(unrelated, remix, cover, original))
        assertEquals("i2", ranked.first().id)
        assertEquals("a1", ranked.last().id)
    }

    @Test
    fun indianAndInternationalQueries_rankExactMatchesFirst() {
        val candidates = listOf(
            song("t1", "Tum Hi Ho", "Mithoon & Arijit Singh", "Aashiqui 2"),
            song("t2", "Kun Faya Kun", "A.R. Rahman, Javed Ali & Mohit Chauhan", "Rockstar"),
            song("t3", "Channa Mereya", "Pritam & Arijit Singh", "Ae Dil Hai Mushkil"),
            song("t4", "Kesariya", "Pritam & Arijit Singh", "Brahmāstra"),
            song("t5", "Raataan Lambiyan", "Tanishk Bagchi, Jubin Nautiyal & Asees Kaur", "Shershaah"),
            song("t6", "Excuses", "AP Dhillon & Gurinder Gill", "Hidden Gems"),
            song("t7", "Brown Munde", "AP Dhillon, Gurinder Gill & Shinda Kahlon", "Brown Munde"),
            song("t8", "Naatu Naatu", "Rahul Sipligunj & Kaala Bhairava", "RRR"),
            song("t9", "Why This Kolaveri Di", "Dhanush & Anirudh Ravichander", "3"),
            song("t10", "Malare", "Vijay Yesudas & Rajesh Murugesan", "Premam"),
            song("t11", "Apna Bana Le", "Sachin-Jigar & Arijit Singh", "Bhediya"),
            song("t12", "I Wanna Be Yours", "Arctic Monkeys", "AM"),
            song("t13", "Blinding Lights", "The Weeknd", "After Hours")
        )

        val queries = listOf(
            "Soniyo" to null,
            "Tum Hi Ho" to "t1",
            "Kun Faya Kun" to "t2",
            "Channa Mereya" to "t3",
            "Kesariya" to "t4",
            "Raataan Lambiyan" to "t5",
            "Excuses" to "t6",
            "Brown Munde" to "t7",
            "Naatu Naatu" to "t8",
            "Why This Kolaveri Di" to "t9",
            "Malare" to "t10",
            "Apna Bana Le" to "t11",
            "I Wanna Be Yours" to "t12",
            "Blinding Lights" to "t13"
        )

        for ((query, expectedId) in queries) {
            if (expectedId != null) {
                val ranked = ranker.rankTracks(query, candidates.shuffled())
                assertEquals(expectedId, ranked.first().id, "Expected top match for '$query'")
            }
        }
    }

    @Test
    fun devanagariQuery_matchesRomanisedTrackTitle() {
        val tumHiHo = song("t1", "Tum Hi Ho", "Mithoon & Arijit Singh", "Aashiqui 2")
        val other = song("t2", "Blinding Lights", "The Weeknd", "After Hours")

        val ranked = ranker.rankTracks("तुम ही हो", listOf(other, tumHiHo))
        assertEquals("t1", ranked.first().id)
    }

    @Test
    fun deduplicator_preservesAcousticAndRemixAsDistinctVersions() {
        val orig = song("1", "Channa Mereya", "Arijit Singh", "Ae Dil Hai Mushkil", versionTag = null)
        val acoustic = song("2", "Channa Mereya (Unplugged)", "Arijit Singh", "Ae Dil Hai Mushkil", versionTag = TrackVersionTag.ACOUSTIC)
        val dupe = song("3", "Channa Mereya", "Arijit Singh", "Ae Dil Hai Mushkil", provider = ProviderSource.AUDIUS, versionTag = null)

        val deduped = deduplicator.deduplicate(listOf(orig, acoustic, dupe))
        assertEquals(2, deduped.size)
        assertTrue(deduped.any { it.versionTag == null })
        assertTrue(deduped.any { it.versionTag == TrackVersionTag.ACOUSTIC })
    }
}
