package de.opennoodle.gallery.feature.incoming

import kotlin.math.min

/** What a type's files are called, and what a name's ending says it is. Android's `MimeTypeMap` in the app. */
class Extensions(val of: (String) -> String?, val typeOf: (String) -> String?)

/** Whatever another app hands over is not trusted: what may be read of it, and what it is taken for. */
object IncomingRules {
  /** At once; more are left out and said to be. */
  const val MOST_FILES = 500

  /** Larger than any file a phone makes; a copy stops there. */
  const val MOST_BYTES = 16L shl 30

  /** What a copy leaves free on the phone. */
  const val KEEP_FREE = 512L shl 20

  /** How long what was handed over is kept when nothing came of it: a process that died, a page left open. */
  const val KEPT_MILLIS = 24 * 60 * 60 * 1000L

  private const val MOST_NAME = 200

  /** Unknown to a provider that has nothing better to say. */
  private val unknown = setOf("application/octet-stream", "*/*")

  /** Letters that change how a name reads without being seen: the order of writing, and joiners. */
  private val hidden = Regex("[\\p{Cc}\\p{Cf}\\u2028\\u2029]")

  /**
   * A file of another app's, which it gave this one: `content:` only, never one of this app's own providers ([own]).
   * Android reaches a provider through a user's number too (`0@name`), so the name is compared without it, cut where Android
   * cuts it: after the last `@` (`ContentProvider.getAuthorityWithoutUserId`).
   */
  fun mayRead(scheme: String?, authority: String?, own: Set<String>): Boolean {
    val name = authority?.substringAfterLast('@')
    return scheme.equals("content", ignoreCase = true) && !name.isNullOrEmpty() && own.none { it.equals(name, ignoreCase = true) }
  }

  /** A photo or a video: what the provider says, and what the sender says only where the provider does not know. */
  fun typeOf(provided: String?, declared: String?): String? {
    val said = clean(provided)
    val type = if (said == null || said in unknown) clean(declared) else said
    return type?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
  }

  private fun clean(type: String?): String? = type?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

  /** As it is shown and uploaded: no folders, no control or direction marks, at most 200 characters, ending as its type does. */
  fun nameOf(given: String?, type: String, index: Int, extensions: Extensions): String {
    val bare = given.orEmpty().substringAfterLast('/').substringAfterLast('\\').replace(hidden, "").trim()
    val name = bare.takeIf { it.isNotEmpty() && it.any { c -> c != '.' } } ?: "shared-$index"
    val ending = name.substringAfterLast('.', "").lowercase()
    val family = type.substringBefore('/')
    val says = ending.takeIf { it.isNotEmpty() }?.let(extensions.typeOf)?.substringBefore('/')
    val wanted = extensions.of(type)?.takeIf { says != family }?.let { ".$it" }.orEmpty()
    val kept = name.substringBeforeLast('.').takeIf { wanted.isEmpty() && ending.isNotEmpty() }
    return if (kept != null) shorten(kept, ".${name.substringAfterLast('.')}") else shorten(name, wanted)
  }

  private fun shorten(stem: String, ending: String) = stem.take(MOST_NAME - ending.length) + ending

  /** The most a copy may be with [free] bytes free where it goes. */
  fun limit(free: Long): Long = min(MOST_BYTES, free - KEEP_FREE).coerceAtLeast(0)
}
