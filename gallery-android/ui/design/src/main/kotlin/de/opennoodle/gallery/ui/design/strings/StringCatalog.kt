package de.opennoodle.gallery.ui.design.strings

import java.nio.ByteBuffer

/** A translated string, by its position in en.json. Only [S] makes them. */
@JvmInline
value class StringKey(internal val index: Int)

/** One locale's strings (build-logic's Translations writes the format). Decoded on use: a screen reads a few of 3,000. */
class StringCatalog(private val bytes: ByteArray) {
  private val starts: IntArray
  private val lengths: IntArray

  init {
    val buffer = ByteBuffer.wrap(bytes)
    lengths = IntArray(buffer.getInt()) { buffer.getInt() }
    starts = IntArray(lengths.size)
    var at = buffer.position()
    for (i in lengths.indices) {
      starts[i] = at
      at += maxOf(lengths[i], 0)
    }
    require(at == bytes.size) { "a catalog of $at bytes, found ${bytes.size}" }
  }

  val size: Int get() = lengths.size

  /** Null when this locale has no translation of it. */
  operator fun get(key: StringKey): String? {
    val length = lengths[key.index]
    return if (length < 0) null else String(bytes, starts[key.index], length, Charsets.UTF_8)
  }
}
