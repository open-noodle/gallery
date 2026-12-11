package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.Serializable

// The folders view: where the originals of the photos the viewer sees lie on the server. Only the server knows them, so the last
// answer is kept (ServerList) and shown, as such, while it cannot be asked.

/** By name, for the folders, and by time, for the photos in one. */
@Serializable
enum class FolderOrder { Ascending, Descending }

/**
 * One folder. [path] is its parts joined by `/`, without slashes at either end; the root's is empty. [hasPhotos]: the server lists it,
 * so photos lie in it and not only in folders below.
 */
class Folder internal constructor(val name: String, val path: String, val hasPhotos: Boolean, private val parent: Folder?) {
  var children: List<Folder> = emptyList()
    private set

  val isRoot: Boolean get() = path.isEmpty()

  /** What the server is asked for: as the Flutter app asks, which every server answers alike. */
  val serverPath: String get() = if (isRoot) "/" else path

  /** The folders from the top down to this one, itself last; none for the root. */
  val crumbs: List<Folder> get() = generateSequence(this) { it.parent }.filter { !it.isRoot }.toList().asReversed()

  /** Null where there is none. Slashes at either end mean nothing. */
  fun find(path: String): Folder? {
    var at: Folder = this
    for (part in partsOf(path)) at = at.children.firstOrNull { it.name == part } ?: return null
    return at
  }

  internal fun place(made: List<Folder>) {
    children = made
  }

  override fun toString() = "Folder($path)"
}

/** The tree of the server's `view/folder/unique-paths`. A path with or without slashes at its ends is the same folder. */
fun folderTree(paths: Collection<String>, order: FolderOrder): Folder {
  // Parts of each folder below its parent's path; whether it is listed itself.
  val below = HashMap<String, MutableSet<String>>()
  val listed = HashSet<String>()
  for (path in paths) {
    val parts = partsOf(path)
    if (parts.isEmpty()) continue
    listed += parts.joinToString("/")
    for (depth in parts.indices) below.getOrPut(parts.subList(0, depth).joinToString("/")) { HashSet() } += parts[depth]
  }
  val byName = if (order == FolderOrder.Ascending) NAMES else NAMES.reversed()
  fun grow(folder: Folder) {
    val names = below[folder.path] ?: return
    folder.place(
      names.sortedWith(byName).map { name ->
        val path = if (folder.isRoot) name else "${folder.path}/$name"
        Folder(name, path, path in listed, folder).also(::grow)
      },
    )
  }
  return Folder("", "", false, null).also(::grow)
}

private fun partsOf(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }

/**
 * Letters whatever their case, numbers by their value, and the case last, so that one order holds. Flutter compares code units, which
 * puts `B` before `a` and `10` before `2`.
 */
private val NAMES: Comparator<String> = Comparator<String> { a, b -> natural(a.lowercase(), b.lowercase()) }.thenComparing { a, b -> b.compareTo(a) }

private fun natural(a: String, b: String): Int {
  var i = 0
  var j = 0
  while (i < a.length && j < b.length) {
    if (a[i].isDigit() && b[j].isDigit()) {
      val from = i to j
      while (i < a.length && a[i].isDigit()) i++
      while (j < b.length && b[j].isDigit()) j++
      val x = a.substring(from.first, i).trimStart('0')
      val y = b.substring(from.second, j).trimStart('0')
      if (x.length != y.length) return x.length - y.length
      val digits = x.compareTo(y)
      if (digits != 0) return digits
    } else {
      if (a[i] != b[j]) return a[i] - b[j]
      i++
      j++
    }
  }
  return (a.length - i) - (b.length - j)
}

/** What only the server knows of folders. */
interface FolderLists {
  /** Every folder the viewer has photos in. */
  val paths: ServerList<List<String>>

  /** The photos lying in [folder] itself, by the [Folder.serverPath]. */
  fun photos(folder: String): ServerList<List<RemoteId>>

  /** What sync brought may have moved photos: those somebody looks at are read again (folder_provider_test.dart). */
  fun again()

  companion object {
    /** Every list of folders: what sync brings may have moved photos into or out of any of them. */
    const val TOPIC = "folders"
  }
}
