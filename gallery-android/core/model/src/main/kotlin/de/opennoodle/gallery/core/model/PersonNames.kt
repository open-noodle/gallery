package de.opennoodle.gallery.core.model

import java.text.Normalizer
import java.util.Locale

/** Two names the web takes for one person's: without case, accents and spaces around them (`normalizeSearchString`). */
fun isSameName(a: String, b: String): Boolean = plainName(a) == plainName(b)

private fun plainName(name: String) = Normalizer.normalize(name.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD).filter { it !in '\u0300'..'\u036F' }
