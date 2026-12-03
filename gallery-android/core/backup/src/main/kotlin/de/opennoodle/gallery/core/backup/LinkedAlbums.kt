package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeviceAlbum
import de.opennoodle.gallery.core.api.DeviceAlbumId
import de.opennoodle.gallery.core.api.DeviceCatalogPort
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCopy
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** What came of putting photos into the server albums of their device albums. */
sealed interface Organized {
  /** [added] photos went into albums. */
  data class Done(val added: Int) : Organized

  /** The setting is off, or nobody is signed in. */
  data object Off : Organized

  data class Failed(val error: AppError) : Organized
}

/**
 * Device albums into server albums (slice 32, Flutter's `SyncLinkedAlbumService`). Each chosen device album goes into an album of
 * the user's own of the same name, which is made when there is none; the link is in the journal, so a reset of sync keeps it.
 * Uploads are added as their follow-up ([target]); [fill] adds what the server has from elsewhere. Nothing is ever taken out of an
 * album, and what the user took out is not put back.
 *
 * Two devices, or two runs, that make an album of one name at once settle on the oldest one, and each deletes its own if it is
 * still empty: all of them then use the same one.
 */
internal class LinkedAlbums(
  private val sessions: SessionPort,
  private val facts: BackupFacts,
  private val device: DeviceCatalogPort,
  private val sync: SyncStatusPort,
  private val journal: Journal,
  private val clock: () -> Long,
  private val steps: Steps,
  private val log: (String, Throwable?) -> Unit,
) {
  private val turn = Mutex()
  private val filledAt = ConcurrentHashMap<AccountKey, Long>()

  /** The server album an upload of [album] goes into, if any. */
  suspend fun target(account: AccountKey, album: DeviceAlbumId?): RemoteId? {
    if (album == null || !journal.settingsNow(account).syncAlbums) return null
    val remote = journal.links(account).firstOrNull { it.album == album }?.remote ?: return null
    return remote.takeIf { chosen(account).any { it.id == album } }
  }

  private suspend fun chosen(account: AccountKey): List<DeviceAlbum> =
    device.albums(account).first().filter { it.selection == AlbumSelection.Selected && !it.name.isNullOrBlank() }

  /**
   * Links what is chosen and has no album yet, and adds what is not in it yet. [relink]: the user chose, so device albums whose
   * server album was deleted get one again. [often]: also when it was done less than an hour ago.
   */
  suspend fun organize(session: Session, server: BackupServer, relink: Boolean, often: Boolean = true): Organized = turn.withLock {
    val account = session.account
    if (!journal.settingsNow(account).syncAlbums) return Organized.Off
    try {
      val changed = link(session, server, relink)
      if (!often && !changed && filledAt[account]?.let { clock() - it in 0 until FILL_EVERY } == true) return Organized.Done(0)
      // Before a complete sync every photo looks as if the server had none.
      if (sync.status.value.completedAt == null) return Organized.Done(0)
      Organized.Done(fill(session, server)).also { filledAt[account] = clock() }
    } catch (e: AppException) {
      currentCoroutineContext().ensureActive()
      log("albums", e)
      Organized.Failed(e.error)
    }
  }

  /** True when a link was made or lost. */
  private suspend fun link(session: Session, server: BackupServer, relink: Boolean): Boolean {
    val account = session.account
    if (relink) journal.relink(account)
    val chosen = chosen(account)
    val links = journal.links(account).associateBy { it.album }
    val unlinked = chosen.filter { it.id !in links }
    // Without anything to link, what was deleted is found when it is filled.
    if (unlinked.isEmpty()) return false
    steps.at("albums: before")
    val owned = server.albums(account.userId)
    steps.at("albums: after")
    var changed = gone(session, owned, links.values)
    for (album in unlinked) {
      val name = checkNotNull(album.name)
      val remote = oldest(owned, name) ?: made(server, account, name)
      if (commit(session) { journal.link(account, AlbumLink(album.id, remote, name)) }) changed = true
    }
    return changed
  }

  /** Every device that makes an album of a name at once ends with the same one: the oldest. */
  private fun oldest(albums: List<ServerAlbum>, name: String): RemoteId? =
    albums.filter { it.name == name }.minWithOrNull(compareBy<ServerAlbum> { it.createdAt }.thenBy { "${it.id}" })?.id

  private suspend fun made(server: BackupServer, account: AccountKey, name: String): RemoteId {
    steps.at("create album: before")
    val made = server.createAlbum(name)
    steps.at("create album: after")
    val first = oldest(server.albums(account.userId), name) ?: made.id
    if (first != made.id) {
      // Another device was quicker. Ours is empty unless somebody put something in it in this very moment.
      try {
        if (server.albums(account.userId).firstOrNull { it.id == made.id }?.assetCount == 0) server.deleteAlbum(made.id)
      } catch (e: AppException) {
        currentCoroutineContext().ensureActive()
        log("an album twice", e)
      }
    }
    return first
  }

  /** Links to albums that are not on the server any more are dropped. */
  private suspend fun gone(session: Session, owned: List<ServerAlbum>, links: Collection<AlbumLink>): Boolean {
    val ids = owned.mapTo(HashSet()) { it.id }
    val gone = links.mapNotNull { it.remote }.filter { it !in ids }
    if (gone.isEmpty()) return false
    return commit(session) { journal.unlink(session.account, gone) }
  }

  /**
   * Adds to each linked album what the server has of its device album and was never put there from here: also what was uploaded
   * by another app or device, and what was accepted and not synced yet. Returns how many went in.
   */
  private suspend fun fill(session: Session, server: BackupServer): Int {
    val account = session.account
    val chosen = chosen(account).mapTo(HashSet()) { it.id }
    val targets = journal.links(account).filter { it.remote != null && it.album in chosen }.associate { it.album to checkNotNull(it.remote) }
    if (targets.isEmpty()) return 0
    steps.at("albums: before")
    val owned = server.albums(account.userId)
    steps.at("albums: after")
    gone(session, owned, journal.links(account))
    val live = owned.mapTo(HashSet()) { it.id }
    val accepted = journal.accepted(account).filter { it.relation != Relation.Other && !it.trashed }.associate { it.sha1 to it.id }
    val wanted = HashMap<RemoteId, LinkedHashSet<RemoteId>>()
    var cursor: BackupCursor? = null
    while (true) {
      val page = facts.selected(session, cursor, PAGE)
      val ours = page.filter { it.item.album in targets && it.item.sha1 != null && targets.getValue(it.item.album) in live }
      val copies = facts.copies(session, ours.map { checkNotNull(it.item.sha1) })
      ours.forEachIndexed { i, file ->
        val sha1 = Sha1(checkNotNull(file.item.sha1))
        val id = copies[i].takeIf { it.copy == ServerCopy.Untrashed }?.id ?: accepted[sha1]?.takeIf { copies[i].copy == ServerCopy.None }
        if (id != null) wanted.getOrPut(targets.getValue(file.item.album)) { LinkedHashSet() } += id
      }
      if (page.size < PAGE) break
      cursor = page.last().item.let { BackupCursor(it.createdAt, it.row.low) }
    }
    var added = 0
    for ((album, ids) in wanted) {
      val done = journal.addedTo(account, album)
      for (part in ids.filter { it !in done }.chunked(PAGE)) {
        steps.at("add to album: before")
        val answers = try {
          server.addToAlbum(album, part)
        } catch (e: AppException) {
          // "Not found or no album access": it was deleted in the meantime.
          if (e.error is AppError.Validation || e.error == AppError.Gone || e.error == AppError.Forbidden) {
            commit(session) { journal.unlink(account, listOf(album)) }
            break
          }
          throw e
        }
        steps.at("add to album: after")
        // What the server refused (gone, locked) is asked about again next time.
        val taken = part.filterIndexed { i, _ -> answers[i] != Added.Refused }
        added += answers.count { it == Added.Added }
        if (taken.isNotEmpty()) commit(session) { journal.added(account, album, taken) }
      }
    }
    return added
  }

  /** Written only while the session that asked is the one there is. */
  private suspend fun commit(session: Session, write: suspend () -> Unit): Boolean = sessions.run(session, { }) { write() } == Outcome.Committed

  private companion object {
    const val PAGE = 500

    /** After a run, what came from elsewhere is looked for at most this often. */
    const val FILL_EVERY = 3_600_000L
  }
}
