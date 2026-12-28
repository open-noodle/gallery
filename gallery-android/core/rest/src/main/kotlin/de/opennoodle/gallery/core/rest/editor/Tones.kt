package de.opennoodle.gallery.core.rest.editor

import kotlin.math.sqrt

/** The colours of a pixel, which the editor can count and hide one by one. */
enum class ToneChannel { Red, Green, Blue }

/**
 * How many of [pixels] (ARGB) have each of the 256 tones, per colour and in brightness: `tones.ts` of the web, held to it by
 * `fixtures/editor`.
 */
class Tones(pixels: IntArray) {
  private val channels = List(ToneChannel.entries.size) { IntArray(256) }
  val brightness = IntArray(256)

  init {
    val (red, green, blue) = channels
    for (pixel in pixels) {
      if (pixel ushr 24 == 0) continue
      val r = pixel ushr 16 and 0xff
      val g = pixel ushr 8 and 0xff
      val b = pixel and 0xff
      red[r]++
      green[g]++
      blue[b]++
      brightness[webRound(0.213 * r + 0.715 * g + 0.072 * b).toInt()]++
    }
  }

  operator fun get(channel: ToneChannel): IntArray = channels[channel.ordinal]

  companion object {
    /** What the others are measured by. Black and white themselves do not count: a burnt-out sky would flatten the rest. */
    fun highest(counts: List<IntArray>): Int = counts.maxOfOrNull { tones -> (1..254).maxOf { tones[it] } }?.coerceAtLeast(1) ?: 1

    /** How high each tone stands, 0 to 1. Square roots, so a large even area does not flatten everything else. */
    fun heights(counts: IntArray, highest: Int): List<Double> = counts.map { sqrt(it.toDouble() / highest).coerceAtMost(1.0) }
  }
}
