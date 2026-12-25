package com.musify.core

import com.musify.core.security.Sha256
import com.musify.core.text.TrackVersionTag
import com.musify.core.text.normalizeArtistName
import com.musify.core.text.parseTrackTitle
import com.musify.core.time.formatDurationMs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreTests {

    @Test
    fun parseTrackTitle_stripsUploadNoise_andPreservesVersions() {
        val original = parseTrackTitle("Midnight City (Official Audio)")
        assertEquals("Midnight City", original.cleanDisplayTitle)
        assertEquals("midnight city", original.normalizedBaseTitle)
        assertNull(original.versionTag)

        val acoustic = parseTrackTitle("Midnight City (Acoustic)")
        assertEquals(TrackVersionTag.ACOUSTIC, acoustic.versionTag)
        assertEquals("midnight city", acoustic.normalizedBaseTitle)

        val live = parseTrackTitle("Midnight City [Live at Madison]")
        assertEquals(TrackVersionTag.LIVE, live.versionTag)

        val remix = parseTrackTitle("Midnight City - Club Remix")
        assertEquals(TrackVersionTag.REMIX, remix.versionTag)

        val instrumental = parseTrackTitle("Midnight City (Instrumental)")
        assertEquals(TrackVersionTag.INSTRUMENTAL, instrumental.versionTag)

        val remastered = parseTrackTitle("Midnight City (2021 Remastered)")
        assertEquals(TrackVersionTag.REMASTERED, remastered.versionTag)
    }

    @Test
    fun normalizeArtistName_stripsFeaturedCollaborators() {
        assertEquals("daft punk", normalizeArtistName("Daft Punk feat. Pharrell Williams"))
        assertEquals("disclosure", normalizeArtistName("Disclosure ft. Sam Smith"))
    }

    @Test
    fun formatDurationMs_formatsMinutesAndHours() {
        assertEquals("0:00", formatDurationMs(0L))
        assertEquals("0:05", formatDurationMs(5_000L))
        assertEquals("3:42", formatDurationMs(222_000L))
        assertEquals("1:02:05", formatDurationMs(3_725_000L))
    }

    @Test
    fun sha256AndHmac_produceDeterministicDigestAndVerify() {
        val digest = Sha256.hashHex("abc")
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest)

        val sig1 = Sha256.hmacSha256Hex("secret_key".encodeToByteArray(), "musify_guest_v1:5")
        val sig2 = Sha256.hmacSha256Hex("secret_key".encodeToByteArray(), "musify_guest_v1:5")
        val sigTampered = Sha256.hmacSha256Hex("secret_key".encodeToByteArray(), "musify_guest_v1:0")

        assertTrue(Sha256.constantTimeEquals(sig1, sig2))
        assertFalse(Sha256.constantTimeEquals(sig1, sigTampered))
    }
}
