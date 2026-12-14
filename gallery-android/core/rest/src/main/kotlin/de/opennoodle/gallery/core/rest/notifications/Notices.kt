package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.isServerAway
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

/** Where notifications go on the phone. */
interface NoticePoster {
  fun post(notice: Notice)

  fun withdraw(tag: String)

  /** Every one of ours: at sign-out. */
  fun withdrawAll()

  /** Look again then, for what waits; null: nothing waits. */
  fun wakeAt(at: Long?)
}

enum class RunOutcome { NoSession, Unsupported, Denied, Delivered, Failed }

sealed interface Opening {
  data class Go(val destination: Destination) : Opening

  /** The server says it is not there, or not to be seen. */
  data object Unavailable : Opening
}

/**
 * The phone's side of Gallery's notifications (`specs/2026-12-14-mobile-notifications-design.md`, "Delivering (phones)"): a run checks
 * in, marks read what waits to be, reads the rows and posts, updates and withdraws by [Delivery]. A notification's actions mark every row
 * behind it read. Nothing is asked of a server that does not have them ([capable]).
 */
class Notices(
  private val session: () -> Session?,
  private val server: (Session) -> NotificationServer,
  private val store: (AccountKey) -> NoticeStore,
  private val poster: NoticePoster,
  private val capable: () -> Boolean,
  private val permission: () -> DevicePermission,
  private val hours: () -> DeliveryHours,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
  private val clock: () -> Long = System::currentTimeMillis,
  private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
  private val turn = Mutex()

  suspend fun run(): RunOutcome = turn.withLock {
    val session = session() ?: return@withLock RunOutcome.NoSession
    if (!capable()) return@withLock RunOutcome.Unsupported
    val server = server(session)
    val store = store(session.account)
    try {
      val permission = permission()
      val registered = server.checkIn(permission)
      if (store.read().registeredAt != registered) store.change { it.copy(registeredAt = registered) }
      if (permission == DevicePermission.Denied) return@withLock RunOutcome.Denied
      ReadOutbox(store).flush(server, clock())
      val preferences = server.preferences()
      val unread = server.unread()
      // What is about to be marked read is read already.
      val leaving = store.read().outboxIds()
      val left = Unread(unread.ids - leaving, unread.rows.filter { it.id !in leaving })
      val state = store.read()
      val plan = Delivery.plan(left, preferences, state.registeredAt ?: registered, clock(), zone(), hours(), state.postedIds())
      plan.withdraw.forEach(poster::withdraw)
      plan.post.forEach(poster::post)
      store.change { it.copy(posted = plan.posted.mapValues { (_, ids) -> ids.mapTo(LinkedHashSet()) { id -> "$id" } }) }
      poster.wakeAt(plan.nextAt)
      RunOutcome.Delivered
    } catch (e: AppException) {
      if (!e.error.isServerAway) log("a run", e)
      RunOutcome.Failed
    }
  }

  /** Opened: its rows are read, and whether what it leads to is still there. Offline it is opened all the same. */
  suspend fun opened(tag: String, destination: Destination): Opening {
    done(tag)
    val session = session() ?: return Opening.Go(destination)
    return try {
      if (server(session).exists(destination)) Opening.Go(destination) else Opening.Unavailable
    } catch (e: AppException) {
      Opening.Go(destination)
    }
  }

  suspend fun dismissed(tag: String) = done(tag)

  /** "Turn off": the space, for a space's new photos; the kind for the others. */
  suspend fun turnOff(tag: String) {
    val session = session() ?: return
    try {
      when (val space = spaceOf(tag)) {
        null -> kindOf(tag)?.let { server(session).setPreference(it, NoticePreferences.OFF) }
        else -> server(session).setSpace(space, SpaceChange.Off)
      }
    } catch (e: AppException) {
      log("turning off", e)
    }
    done(tag)
  }

  /** "Mute for a week", for a space's new photos. */
  suspend fun mute(tag: String) {
    val session = session() ?: return
    val space = spaceOf(tag) ?: return done(tag)
    try {
      server(session).setSpace(space, SpaceChange.MuteUntil(clock() + WEEK))
    } catch (e: AppException) {
      log("muting", e)
    }
    done(tag)
  }

  /** Its rows go to the outbox, it goes from the phone, and the outbox is sent while there is a moment. */
  private suspend fun done(tag: String) = turn.withLock {
    val session = session() ?: return@withLock
    val store = store(session.account)
    val ids = store.read().postedIds()[tag].orEmpty()
    poster.withdraw(tag)
    val outbox = ReadOutbox(store)
    outbox.add(ids)
    store.change { it.copy(posted = it.posted - tag) }
    try {
      outbox.flush(server(session), clock())
    } catch (e: AppException) {
      log("marking read", e)
    }
  }

  /** What was shown and kept of [account] goes with its session. */
  suspend fun signedOut(account: AccountKey) = turn.withLock {
    // By name first: Android lists a notification only once it has taken it in, a moment after it was posted.
    store(account).read().posted.keys.forEach(poster::withdraw)
    poster.withdrawAll()
    poster.wakeAt(null)
    store(account).clear()
  }

  private fun spaceOf(tag: String): RemoteId? = tag.takeIf { it.startsWith("space:") }?.substringAfter(':')?.let(RemoteId::parse)

  private fun kindOf(tag: String): NoticeKind? = when (tag.substringBefore(':')) {
    "space" -> NoticeKind.SpaceNewAssets
    "invite" -> NoticeKind.SpaceInvite
    "memory" -> NoticeKind.Memory
    "cleanup" -> NoticeKind.Cleanup
    else -> null
  }

  private companion object {
    const val WEEK = 7 * 86_400_000L
  }
}
