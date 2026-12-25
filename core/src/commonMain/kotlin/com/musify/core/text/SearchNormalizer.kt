package com.musify.core.text

/**
 * Normalizes multilingual queries (including Romanised Indian music, Devanagari script,
 * diacritics, and phonetic spelling variants like Soniyo/Soniye/सोनियो) without
 * destructive over-matching.
 */
object SearchNormalizer {

    private val DIACRITIC_MAP = mapOf(
        'á' to 'a', 'à' to 'a', 'â' to 'a', 'ä' to 'a', 'ã' to 'a', 'å' to 'a', 'ā' to 'a',
        'é' to 'e', 'è' to 'e', 'ê' to 'e', 'ë' to 'e', 'ē' to 'e',
        'í' to 'i', 'ì' to 'i', 'î' to 'i', 'ï' to 'i', 'ī' to 'i',
        'ó' to 'o', 'ò' to 'o', 'ô' to 'o', 'ö' to 'o', 'õ' to 'o', 'ō' to 'o',
        'ú' to 'u', 'ù' to 'u', 'û' to 'u', 'ü' to 'u', 'ū' to 'u',
        'ñ' to 'n', 'ç' to 'c', 'ś' to 's', 'ṣ' to 's', 'ṭ' to 't', 'ḍ' to 'd', 'ṇ' to 'n', 'ṛ' to 'r'
    )

    private val DEVANAGARI_VOWELS = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
        'ऋ' to "ri", 'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऑ' to "o"
    )

    private val DEVANAGARI_MATRAS = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "ee", 'ु' to "u", 'ू' to "oo",
        'ृ' to "ri", 'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au", 'ॉ' to "o"
    )

    private val DEVANAGARI_CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        '\u0958' to "q", '\u0959' to "kh", '\u095A' to "gh", '\u095B' to "z", '\u095C' to "r", '\u095D' to "rh", '\u095E' to "f"
    )

    private data class IndicBlock(
        val baseOffset: Int,
        val virama: Char,
        val vowels: Map<Int, String>,
        val matras: Map<Int, String>,
        val consonants: Map<Int, String>,
        val nasalOffsets: Set<Int> = setOf(0x01, 0x02),
        val visargaOffset: Int = 0x03,
        val nuktaOffset: Int? = 0x3C
    )

    private val COMMON_VOWEL_OFFSETS = mapOf(
        0x05 to "a", 0x06 to "aa", 0x07 to "i", 0x08 to "ee", 0x09 to "u", 0x0A to "oo",
        0x0B to "ri", 0x0E to "e", 0x0F to "e", 0x10 to "ai", 0x12 to "o", 0x13 to "o", 0x14 to "au"
    )

    private val COMMON_MATRA_OFFSETS = mapOf(
        0x3E to "a", 0x3F to "i", 0x40 to "ee", 0x41 to "u", 0x42 to "oo",
        0x43 to "ri", 0x46 to "e", 0x47 to "e", 0x48 to "ai", 0x4A to "o", 0x4B to "o", 0x4C to "au"
    )

    private val COMMON_CONSONANT_OFFSETS = mapOf(
        0x15 to "k", 0x16 to "kh", 0x17 to "g", 0x18 to "gh", 0x19 to "ng",
        0x1A to "ch", 0x1B to "chh", 0x1C to "j", 0x1D to "jh", 0x1E to "ny",
        0x1F to "t", 0x20 to "th", 0x21 to "d", 0x22 to "dh", 0x23 to "n",
        0x24 to "t", 0x25 to "th", 0x26 to "d", 0x27 to "dh", 0x28 to "n", 0x29 to "n",
        0x2A to "p", 0x2B to "ph", 0x2C to "b", 0x2D to "bh", 0x2E to "m",
        0x2F to "y", 0x30 to "r", 0x31 to "r", 0x32 to "l", 0x33 to "l", 0x34 to "zh", 0x35 to "v",
        0x36 to "sh", 0x37 to "sh", 0x38 to "s", 0x39 to "h"
    )

    private val INDIC_BLOCKS = listOf(
        // Bengali (0x0980..0x09FF)
        IndicBlock(
            baseOffset = 0x0980,
            virama = '\u09CD',
            vowels = COMMON_VOWEL_OFFSETS,
            matras = COMMON_MATRA_OFFSETS,
            consonants = COMMON_CONSONANT_OFFSETS + mapOf(0x5C to "r", 0x5D to "rh", 0x5F to "y", 0xCE to "t")
        ),
        // Gurmukhi / Punjabi (0x0A00..0x0A7F)
        IndicBlock(
            baseOffset = 0x0A00,
            virama = '\u0A4D',
            vowels = COMMON_VOWEL_OFFSETS,
            matras = COMMON_MATRA_OFFSETS,
            consonants = COMMON_CONSONANT_OFFSETS + mapOf(
                0x59 to "kh", 0x5A to "gh", 0x5B to "z", 0x5C to "r", 0x5E to "f"
            ),
            nasalOffsets = setOf(0x01, 0x02, 0x70) // chandrabindi, bindi, tippi
        ),
        // Gujarati (0x0A80..0x0AFF)
        IndicBlock(
            baseOffset = 0x0A80,
            virama = '\u0ACD',
            vowels = COMMON_VOWEL_OFFSETS,
            matras = COMMON_MATRA_OFFSETS,
            consonants = COMMON_CONSONANT_OFFSETS
        ),
        // Tamil (0x0B80..0x0BFF)
        IndicBlock(
            baseOffset = 0x0B80,
            virama = '\u0BCD',
            vowels = COMMON_VOWEL_OFFSETS,
            matras = COMMON_MATRA_OFFSETS,
            consonants = COMMON_CONSONANT_OFFSETS + mapOf(0x29 to "n", 0x31 to "r", 0x34 to "zh")
        ),
        // Telugu (0x0C00..0x0C7F)
        IndicBlock(
            baseOffset = 0x0C00,
            virama = '\u0C4D',
            vowels = COMMON_VOWEL_OFFSETS,
            matras = COMMON_MATRA_OFFSETS,
            consonants = COMMON_CONSONANT_OFFSETS
        )
    )

    private val SOUNDTRACK_SUFFIX_REGEX = Regex(
        "\\s*[(\\[]\\s*(from\\s+[\"“']?[^)\\]]+[\"”']?|original\\s+motion\\s+picture\\s+soundtrack|original\\s+soundtrack|\\bost\\b|from\\s+the\\s+heart|lofi\\s+flip|slowed\\s*\\+?\\s*reverb)\\s*[)\\]]",
        RegexOption.IGNORE_CASE
    )

    fun containsDevanagari(text: String): Boolean =
        text.any { it in '\u0900'..'\u097F' }

    fun containsIndicScript(text: String): Boolean =
        text.any { it in '\u0900'..'\u0D7F' }

    /**
     * Best-effort language hint inferred purely from Unicode script when metadata lacks a language tag.
     */
    fun detectScriptLanguageHint(text: String): String? = when {
        text.any { it in '\u0A00'..'\u0A7F' } -> "Punjabi"
        text.any { it in '\u0B80'..'\u0BFF' } -> "Tamil"
        text.any { it in '\u0C00'..'\u0C7F' } -> "Telugu"
        text.any { it in '\u0980'..'\u09FF' } -> "Bengali"
        text.any { it in '\u0A80'..'\u0AFF' } -> "Gujarati"
        text.any { it in '\u0C80'..'\u0CFF' } -> "Kannada"
        text.any { it in '\u0D00'..'\u0D7F' } -> "Malayalam"
        text.any { it in '\u0900'..'\u097F' } -> "Hindi"
        else -> null
    }

    fun foldDiacritics(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input.lowercase()) {
            sb.append(DIACRITIC_MAP[ch] ?: ch)
        }
        return sb.toString()
    }

    /**
     * Transliterates Devanagari text into a clean Romanised Hindi query string.
     */
    fun transliterateDevanagariToLatin(input: String): String {
        if (!containsDevanagari(input)) return input
        val sb = StringBuilder(input.length * 2)
        val chars = input.toCharArray()
        var i = 0
        while (i < chars.size) {
            val ch = chars[i]
            val next = chars.getOrNull(i + 1)
            when {
                ch == '्' -> { /* halant suppresses inherent 'a' */ }
                ch == 'ं' || ch == 'ँ' -> sb.append('n')
                ch == 'ः' -> sb.append('h')
                ch in DEVANAGARI_VOWELS -> sb.append(DEVANAGARI_VOWELS[ch])
                ch in DEVANAGARI_MATRAS -> sb.append(DEVANAGARI_MATRAS[ch])
                ch in DEVANAGARI_CONSONANTS -> {
                    val base = if (next == '़') {
                        i++
                        when (ch) {
                            'क' -> "q"
                            'ज' -> "z"
                            'फ' -> "f"
                            'ड' -> "r"
                            'ढ' -> "rh"
                            else -> DEVANAGARI_CONSONANTS[ch]
                        }
                    } else {
                        DEVANAGARI_CONSONANTS[ch]
                    }
                    sb.append(base)
                    val after = chars.getOrNull(i + 1)
                    val hasExplicitVowelOrHalant = after != null && (after in DEVANAGARI_MATRAS || after == '्')
                    val isWordEnd = after == null || after.isWhitespace()
                    if (!hasExplicitVowelOrHalant && !isWordEnd) {
                        sb.append('a')
                    }
                }
                else -> sb.append(ch)
            }
            i++
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Transliterates Devanagari, Gurmukhi (Punjabi), Bengali, Gujarati, Tamil, and Telugu
     * scripts into Romanised Latin approximations suitable for cross-script matching and search.
     */
    fun transliterateIndicToLatin(input: String): String {
        if (!containsIndicScript(input)) return input
        val devanagariDone = if (containsDevanagari(input)) transliterateDevanagariToLatin(input) else input
        if (!devanagariDone.any { it in '\u0980'..'\u0C7F' }) return devanagariDone

        val sb = StringBuilder(devanagariDone.length * 2)
        val chars = devanagariDone.toCharArray()
        var i = 0
        while (i < chars.size) {
            val ch = chars[i]
            val code = ch.code
            val block = INDIC_BLOCKS.firstOrNull { code in it.baseOffset..(it.baseOffset + 0x7F) }
            if (block == null) {
                sb.append(ch)
                i++
                continue
            }
            val off = code - block.baseOffset
            when {
                ch == block.virama -> { /* suppresses inherent vowel */ }
                // Gurmukhi addak (0x0A71) doubles the following consonant
                code == 0x0A71 -> {
                    val nextCode = chars.getOrNull(i + 1)?.code
                    val nextCons = nextCode?.let { block.consonants[it - block.baseOffset] }
                    if (nextCons != null) sb.append(nextCons.first())
                }
                off in block.nasalOffsets -> sb.append('n')
                off == block.visargaOffset -> sb.append('h')
                off in block.vowels -> sb.append(block.vowels[off])
                off in block.matras -> sb.append(block.matras[off])
                off in block.consonants -> {
                    var base = block.consonants[off] ?: ""
                    val nextCh = chars.getOrNull(i + 1)
                    if (block.nuktaOffset != null && nextCh != null && nextCh.code - block.baseOffset == block.nuktaOffset) {
                        i++
                        base = when (off) {
                            0x15 -> "q"
                            0x16 -> "kh"
                            0x17 -> "gh"
                            0x1C -> "z"
                            0x2B -> "f"
                            0x21 -> "r"
                            0x22 -> "rh"
                            else -> base
                        }
                    }
                    sb.append(base)
                    val after = chars.getOrNull(i + 1)
                    val afterOff = after?.let { it.code - block.baseOffset }
                    val hasExplicit = after != null && (after == block.virama || (afterOff != null && afterOff in block.matras))
                    val isWordEnd = after == null || after.isWhitespace()
                    if (!hasExplicit && !isWordEnd) {
                        sb.append('a')
                    }
                }
                else -> { /* ignore unmapped combining marks cleanly */ }
            }
            i++
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    fun normalizeForSearch(input: String): String {
        val transliterated = if (containsIndicScript(input)) transliterateIndicToLatin(input) else input
        val folded = foldDiacritics(transliterated)
        return normalizeBasicText(folded)
    }

    fun stripSoundtrackSuffixes(title: String): String =
        title.replace(SOUNDTRACK_SUFFIX_REGEX, "").replace(Regex("\\s+"), " ").trim().ifBlank { title.trim() }

    /**
     * Produces a conservative phonetic skeleton for Indian Romanised spelling variations
     * (e.g., Soniyo <-> Soniye <-> Suniyo, Aa <-> A, Ee <-> I, Oo <-> U, Ph <-> F, W <-> V).
     */
    fun phoneticSkeleton(input: String): String {
        val norm = normalizeForSearch(input)
        if (norm.isBlank()) return ""
        return norm
            .replace("ph", "f")
            .replace("sh", "s")
            .replace("chh", "ch")
            .replace("w", "v")
            .replace("z", "j")
            .replace("q", "k")
            .replace(Regex("aa+"), "a")
            .replace(Regex("ee+|ii+|iy"), "i")
            .replace(Regex("oo+|uu+"), "u")
            .replace(Regex("([bcdfghjklmnpqrstvwxyz])\\1+"), "$1")
            // Soften final vowel variation (soniyo / soniye -> soniy)
            .replace(Regex("([a-z]{3,})[eio]$"), "$1")
            .trim()
    }

    /**
     * Generates safe query expansions for multi-script / Romanised Indian searches.
     */
    fun expandSearchQueries(rawQuery: String): List<String> {
        val trimmed = rawQuery.trim()
        if (trimmed.isEmpty()) return emptyList()
        val variants = linkedSetOf(trimmed)
        if (containsIndicScript(trimmed)) {
            val roman = transliterateIndicToLatin(trimmed)
            if (roman.isNotBlank()) variants.add(roman)
        }
        return variants.toList()
    }

    fun containsWholeToken(haystack: String, needle: String): Boolean {
        if (needle.isBlank() || haystack.isBlank()) return false
        val pattern = Regex("(^|\\s)${Regex.escape(needle)}(\\s|$)")
        return pattern.containsMatchIn(haystack)
    }

    fun extractArtistCandidates(rawArtist: String): List<String> {
        if (rawArtist.isBlank()) return emptyList()
        val candidates = linkedSetOf<String>()
        val clean = rawArtist.trim()
        candidates.add(clean)
        val parts = clean.split(
            Regex("\\s*(?:&|,|/|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bx\\b)\\s*", RegexOption.IGNORE_CASE)
        ).map { it.trim() }.filter { it.length >= 2 }
        // Prefer individual artists; put second collaborator early too because Indian soundtracks
        // often list "Composer & Singer" (e.g. "Mithoon & Arijit Singh").
        if (parts.size >= 2) {
            candidates.add(parts[1])
            candidates.add(parts[0])
            candidates.addAll(parts.drop(2))
        } else {
            candidates.addAll(parts)
        }
        return candidates.toList()
    }
}
