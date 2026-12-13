package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId

class FolderNode(val folder: SpaceFolder, val children: List<FolderNode>)

/** What is at one level of a space. */
class FolderContents(val folders: List<SpaceFolder>, val albums: List<SpaceAlbum>)

/** [albums] are all below a folder; [previews] the newest of them that have a cover, at most four. */
class FolderSummary(val albums: Int, val previews: List<SpaceAlbum>)

/** [path] are the names of the folders above it, from the space down. */
class FolderSearchHit(val album: SpaceAlbum, val path: List<String>)

/**
 * The nested folders of a space's albums (`space_album_folders.dart`). Folders and albums sync in any order, so a parent that is
 * not here, a folder in itself or in a circle are how things can be at any moment: whatever it is shows, at the top if nowhere
 * else, and nothing here goes round.
 */
class SpaceFolders(folders: List<SpaceFolder>, private val albums: List<SpaceAlbum>) {
  private val byId = folders.associateBy { it.id }
  private val folders = byId.values.toList()
  private val roots = this.folders.filterTo(HashSet()) { isRoot(it) }
  private val children: Map<RemoteId, List<SpaceFolder>> = this.folders.filter { it !in roots }.groupBy { it.parent!! }
  private val albumsIn: Map<RemoteId?, List<SpaceAlbum>> = albums.groupBy { album -> album.folder?.takeIf { it in byId } }

  val tree: List<FolderNode> by lazy { folders.filter { it in roots }.map(::node) }

  private fun node(folder: SpaceFolder): FolderNode = FolderNode(folder, children[folder.id].orEmpty().map(::node))

  operator fun get(id: RemoteId): SpaceFolder? = byId[id]

  private fun isRoot(folder: SpaceFolder): Boolean {
    val parent = folder.parent ?: return true
    if (parent !in byId) return true
    val seen = HashSet<RemoteId>()
    var current = byId[parent]
    while (current != null && seen.add(current.id)) {
      if (current.id == folder.id) return true
      current = current.parent?.let(byId::get)
    }
    return false
  }

  /** From the space down to [folder], itself included. Empty for the space. */
  fun path(folder: RemoteId?): List<SpaceFolder> {
    val chain = ArrayList<SpaceFolder>()
    var current = folder?.let(byId::get)
    while (current != null) {
      chain += current
      current = if (current in roots) null else current.parent?.let(byId::get)
    }
    return chain.asReversed()
  }

  /** Null is the space; a folder that is gone has nothing in it. */
  fun contents(folder: RemoteId?): FolderContents = when {
    folder == null -> FolderContents(folders.filter { it in roots }, albumsIn[null].orEmpty())
    folder !in byId -> FolderContents(emptyList(), emptyList())
    else -> FolderContents(children[folder].orEmpty(), albumsIn[folder].orEmpty())
  }

  fun summary(folder: RemoteId): FolderSummary {
    var count = 0
    val covered = ArrayList<SpaceAlbum>()
    val waiting = ArrayDeque(listOf(folder))
    while (waiting.isNotEmpty()) {
      val id = waiting.removeLast()
      val here = albumsIn[id].orEmpty()
      count += here.size
      here.filterTo(covered) { it.cover != null }
      children[id].orEmpty().forEach { waiting += it.id }
    }
    return FolderSummary(count, covered.sortedWith(BY_RECENCY).take(PREVIEWS))
  }

  /** Every folder's. */
  val summaries: Map<RemoteId, FolderSummary> by lazy { byId.keys.associateWith(::summary) }

  /** Strictly below. */
  fun isBelow(folder: RemoteId, ancestor: RemoteId): Boolean = folder != ancestor && path(folder).any { it.id == ancestor }

  /** The folders that [folder] can be moved into: not itself, nor what is below it. Null is an album, which goes anywhere. */
  fun destinations(folder: RemoteId?): List<SpaceFolder> =
    if (folder == null) folders else folders.filter { it.id != folder && !isBelow(it.id, folder) }

  /** Albums anywhere in the space whose name or description holds [query]. A blank one finds nothing: nobody is searching. */
  fun search(query: String): List<FolderSearchHit> {
    val words = query.trim().lowercase()
    if (words.isEmpty()) return emptyList()
    return albums.filter { words in it.name.lowercase() || words in it.description.orEmpty().lowercase() }
      .map { album -> FolderSearchHit(album, path(album.folder).map { it.name }) }
  }

  private companion object {
    const val PREVIEWS = 4

    /** The newest photo, or the album's own change where it has none. */
    val BY_RECENCY = compareByDescending<SpaceAlbum> { it.lastDay ?: it.updatedAt }.thenBy { it.id.toString() }
  }
}
