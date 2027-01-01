package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.Serializable

/** One of the viewer's tags, and those of their albums it was put on (`GET /tags/albums`). */
@Serializable
data class AlbumTag(val id: RemoteId, val value: String, val albums: Set<RemoteId> = emptySet())

/**
 * The viewer's tags, the same as on photos, and which of their albums each is on. They are the viewer's own, whoever's album it is
 * (specs/2026-12-30-album-tags-design.md).
 */
class AlbumTags(all: List<AlbumTag>) {
  /** By path. */
  private val all = all.sortedWith(compareBy<AlbumTag> { it.value.lowercase() }.thenBy { it.value })

  /** The albums each tag finds: its own and those of the tags below it. */
  private val found: Map<RemoteId, Set<RemoteId>> = buildMap<RemoteId, MutableSet<RemoteId>> {
    val byPath = all.associateBy({ it.value }, { it.id })
    for (tag in all) {
      if (tag.albums.isEmpty()) continue
      var path = tag.value
      while (true) {
        byPath[path]?.let { getOrPut(it) { HashSet() } += tag.albums }
        if ('/' !in path) break
        path = path.substringBeforeLast('/')
      }
    }
  }

  val tags: List<Tag> get() = all.map { Tag(it.id, it.value) }

  /** The tags put on this album itself. */
  fun on(album: RemoteId): List<Tag> = all.filter { album in it.albums }.map { Tag(it.id, it.value) }

  /** Those that find at least one of [albums]. */
  fun choices(albums: Set<RemoteId>): List<Tag> = all.filter { tag -> found[tag.id].orEmpty().any { it in albums } }.map { Tag(it.id, it.value) }

  fun finds(tag: RemoteId, album: RemoteId): Boolean = album in found[tag].orEmpty()
}

/** With [add] on [album] and [remove] off it. */
fun List<AlbumTag>.changing(album: RemoteId, add: Collection<Tag>, remove: Set<RemoteId>): List<AlbumTag> {
  val on = add.mapTo(HashSet()) { it.id }
  return map { tag ->
    when (tag.id) {
      in on -> tag.copy(albums = tag.albums + album)
      in remove -> tag.copy(albums = tag.albums - album)
      else -> tag
    }
  } + add.filter { new -> none { it.id == new.id } }.map { AlbumTag(it.id, it.value, setOf(album)) }
}
