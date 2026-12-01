package de.opennoodle.gallery.core.media

import de.opennoodle.gallery.core.api.PlaybackStyle

// How a file plays. From the Flutter app's MessagesImplBase.kt.

/** What `_special_format` says, where the store has it. */
private const val GIF = 1
private const val MOTION_PHOTO = 2
private const val ANIMATED_WEBP = 3

private val motionPhoto = Regex("Camera:MotionPhoto\\s*(=\\s*[\"']1|>\\s*1)")

/** [specialFormat] is null on a store that does not have it; only then [xmp] and [header], the first bytes of the file, count. */
internal fun playbackStyle(isVideo: Boolean, specialFormat: Int?, mime: String?, xmp: () -> ByteArray?, header: () -> ByteArray?): PlaybackStyle = when {
  isVideo -> PlaybackStyle.Video
  specialFormat != null -> when (specialFormat) {
    MOTION_PHOTO -> PlaybackStyle.LivePhoto
    GIF, ANIMATED_WEBP -> PlaybackStyle.ImageAnimated
    else -> PlaybackStyle.Image
  }
  mime == "image/gif" -> PlaybackStyle.ImageAnimated
  mime == "image/webp" -> if (header()?.let { isAnimated(it) } == true) PlaybackStyle.ImageAnimated else PlaybackStyle.Image
  xmp()?.let { motionPhoto.containsMatchIn(it.decodeToString()) } == true -> PlaybackStyle.LivePhoto
  else -> PlaybackStyle.Image
}

/** How many bytes [isAnimated] looks at. */
internal const val HEADER_BYTES = 21

/** A WebP with the animation flag of its extended header, or a GIF that calls itself one. */
internal fun isAnimated(header: ByteArray): Boolean {
  fun has(at: Int, text: String) = header.size >= at + text.length && text.indices.all { header[at + it] == text[it].code.toByte() }
  if (has(0, "GIF8")) return true
  return has(0, "RIFF") && has(8, "WEBPVP8X") && header.size > 20 && header[20].toInt() and 0x02 != 0
}
