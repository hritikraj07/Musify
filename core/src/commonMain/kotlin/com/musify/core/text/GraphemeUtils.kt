package com.musify.core.text

/**
 * Splits [text] into user-perceived Unicode grapheme clusters so combining vowel signs,
 * Devanagari/Gurmukhi/Indic conjuncts, and diacritics stay intact during character-level UI effects.
 */
expect fun splitGraphemeClusters(text: String): List<String>
