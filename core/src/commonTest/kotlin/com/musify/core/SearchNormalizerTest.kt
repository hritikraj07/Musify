package com.musify.core

import com.musify.core.text.SearchNormalizer
import com.musify.core.text.TrackVersionTag
import com.musify.core.text.parseTrackTitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SearchNormalizerTest {

    @Test
    fun devanagariTransliteration_handlesIndianSongQueries() {
        val soniyoLatin = SearchNormalizer.normalizeForSearch("सोनियो")
        assertTrue(soniyoLatin.contains("soniyo") || soniyoLatin.contains("soniy"), "Got $soniyoLatin")

        val tumHiHoLatin = SearchNormalizer.normalizeForSearch("तुम ही हो")
        assertTrue(tumHiHoLatin.contains("tum") && tumHiHoLatin.contains("ho"), "Got $tumHiHoLatin")

        val expanded = SearchNormalizer.expandSearchQueries("सोनियो")
        assertEquals(2, expanded.size)
        assertTrue(expanded.contains("सोनियो"))
    }

    @Test
    fun phoneticSkeleton_matchesIndianSpellingVariationsWithoutOverMatching() {
        val skel1 = SearchNormalizer.phoneticSkeleton("Soniyo")
        val skel2 = SearchNormalizer.phoneticSkeleton("Soniye")
        val skel3 = SearchNormalizer.phoneticSkeleton("सोनियो")
        assertEquals(skel1, skel2)
        assertEquals(skel1, skel3)

        val unrelated = SearchNormalizer.phoneticSkeleton("Sonic Energy")
        assertTrue(skel1 != unrelated)
    }

    @Test
    fun stripSoundtrackSuffixes_removesMovieTagButPreservesBaseTitle() {
        val clean = SearchNormalizer.stripSoundtrackSuffixes("Soniyo (From \"Raaz - The Mystery Continues\")")
        assertEquals("Soniyo", clean)

        val parsed = parseTrackTitle("Channa Mereya (Acoustic)")
        assertEquals("channa mereya", parsed.normalizedBaseTitle)
        assertEquals(TrackVersionTag.ACOUSTIC, parsed.versionTag)
    }

    @Test
    fun extractArtistCandidates_splitsSoundtrackCollaborators() {
        val candidates = SearchNormalizer.extractArtistCandidates("Mithoon & Arijit Singh")
        assertTrue(candidates.contains("Mithoon & Arijit Singh"))
        assertTrue(candidates.contains("Arijit Singh"))
        assertTrue(candidates.contains("Mithoon"))
    }
}
