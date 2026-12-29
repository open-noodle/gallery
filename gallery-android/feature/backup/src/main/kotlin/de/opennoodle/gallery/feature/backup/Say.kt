package de.opennoodle.gallery.feature.backup

import de.opennoodle.gallery.core.api.IndexPhase
import de.opennoodle.gallery.core.backup.BackupStatus
import de.opennoodle.gallery.core.backup.BackupTotals
import de.opennoodle.gallery.core.backup.GlobalReason

/** How things are. Only [Good] may look like success. */
enum class Tone { Good, Busy, Quiet, Warn, Bad }

/** What the screen says: exactly one of them is true at a time, the first that applies. */
enum class Case(val tone: Tone) {
  Loading(Tone.Quiet),
  SignedOut(Tone.Bad),
  SessionEnded(Tone.Bad),
  NotSetUp(Tone.Quiet),
  Off(Tone.Warn),
  NoPhotoAccess(Tone.Bad),
  NeedsLocation(Tone.Warn),
  NothingChosen(Tone.Warn),
  DeviceFull(Tone.Bad),
  LocalNetwork(Tone.Warn),
  NewNetwork(Tone.Warn),

  /** The server cannot be reached, and what is to be backed up is not known. */
  Away(Tone.Quiet),

  /** The server cannot be reached. */
  AwayWaiting(Tone.Warn),

  /** For a day or more. */
  AwaySince(Tone.Bad),

  /** The server cannot be reached, and everything had been backed up. */
  AwayDone(Tone.Quiet),
  WrongServer(Tone.Bad),
  CannotRead(Tone.Bad),
  Checking(Tone.Busy),
  Looking(Tone.Busy),
  IndexFailed(Tone.Warn),
  ServerTrouble(Tone.Bad),
  QuotaFull(Tone.Bad),
  Paused(Tone.Quiet),
  Unmetered(Tone.Quiet),

  /** Only the videos, or only the photos. */
  PartUnmetered(Tone.Quiet),
  Charger(Tone.Quiet),
  Battery(Tone.Quiet),

  /** Something of the above has been in the way for days. */
  Stale(Tone.Bad),
  Uploading(Tone.Busy),
  Preparing(Tone.Busy),
  Queued(Tone.Quiet),
  Unread(Tone.Warn),
  Confirming(Tone.Busy),
  Failed(Tone.Bad),
  NeedsAttention(Tone.Warn),
  Trashed(Tone.Warn),
  Empty(Tone.Quiet),

  /** All the photos Android shows us. */
  OnlyPicked(Tone.Warn),

  /** Nothing is left to do, and yet not all of them are there as they are here. */
  Some(Tone.Good),

  /** The server keeps another copy of every one. */
  Kept(Tone.Good),
  Done(Tone.Good),
  ;

  /** Says of everything that it is backed up, or was. */
  val isSuccess: Boolean get() = this in setOf(AwayDone, OnlyPicked, Some, Kept, Done)
}

/** What the user can do about it, as the one button under the sentence. */
enum class Remedy { TurnOn, ChooseAlbums, Options, SeeFailed, SeeAttention, SeeTrash, TryNow, BackUpNow, Resume }

/**
 * [count] is how many the sentence is about, [safe] how many are backed up. [since] is a moment the sentence names. [cause] is
 * why, where [case] is [Case.Stale]. [progress] is how much of all is on the server, null where that is not known.
 */
data class Said(
  val case: Case,
  val count: Int = 0,
  val safe: Int = 0,
  val since: Long? = null,
  val cause: Case? = null,
  val progress: Float? = null,
  val remedy: Remedy? = null,
  val kept: Int = 0,
  val leftOut: Int = 0,
  /** Kept on this phone after the server deleted them. */
  val keptOff: Int = 0,
  /** Whether [count] and [safe] are known. */
  val known: Boolean = false,
  /** A card with chosen photos is not in this phone, and they are not counted. */
  val cardOut: Boolean = false,
) {
  val tone: Tone get() = case.tone
}

internal const val DAY = 86_400_000L

/** After so long without everything backed up, the reason alone does not say enough. */
const val STALE_AFTER = 3 * DAY

/** The sentence. Pure: everything it says follows from [s] and nothing else. */
fun say(s: Situation): Said {
  val status = s.status ?: return Said(Case.Loading)
  val albums = s.albums
  val totals = status.totals
  val reason = status.reason
  val progress = totals?.progress(status.uploading.sumOf { it.sent.toDouble() / it.size.coerceAtLeast(1) })
  val waiting = totals?.pending ?: 0
  fun said(case: Case, count: Int = waiting, since: Long? = null, remedy: Remedy? = null) =
    Said(case, count, totals?.backedUp ?: 0, since, progress = progress, remedy = remedy, known = totals != null)
  // In the way of everything, whatever there is.
  when (reason) {
    GlobalReason.SignedOut -> return Said(Case.SignedOut)
    GlobalReason.SignedOutByServer -> return Said(Case.SessionEnded)
    else -> Unit
  }
  if (albums == null) return Said(Case.Loading)
  if (!status.enabled && s.chosen.isEmpty()) return Said(Case.NotSetUp, remedy = Remedy.ChooseAlbums)
  when (reason) {
    GlobalReason.Off -> return said(Case.Off, remedy = Remedy.TurnOn)
    GlobalReason.NoPhotoAccess -> return Said(Case.NoPhotoAccess)
    GlobalReason.NeedsLocation -> return said(Case.NeedsLocation)
    else -> Unit
  }
  if (s.chosen.isEmpty()) return Said(Case.NothingChosen, remedy = Remedy.ChooseAlbums)
  when (reason) {
    GlobalReason.DeviceFull -> return said(Case.DeviceFull, remedy = Remedy.TryNow)
    GlobalReason.LocalNetworkNotAllowed -> return said(Case.LocalNetwork)
    GlobalReason.NetworkNotApproved -> return said(Case.NewNetwork)
    GlobalReason.Offline, GlobalReason.ServerUnreachable -> return away(s, totals, ::said)
    GlobalReason.NotThisServer -> return said(Case.WrongServer)
    GlobalReason.CannotReadServer -> return said(Case.CannotRead)
    GlobalReason.Checking -> return Said(Case.Checking)
    else -> Unit
  }
  if (totals == null) return Said(Case.Checking)
  if (s.index?.phase is IndexPhase.Failed) return said(Case.IndexFailed)
  if (!phoneIsKnown(s.index)) return said(Case.Looking)
  // What follows is in the way of what waits: with nothing that waits it is in nobody's way.
  val ready = (totals.waiting - totals.failingCount - totals.hashing).coerceAtLeast(0)
  val open = totals.waiting - totals.failingCount
  val blocked = if (open <= 0) null else when (reason) {
    GlobalReason.ServerTrouble -> said(Case.ServerTrouble, open, remedy = Remedy.TryNow)
    GlobalReason.QuotaFull -> said(Case.QuotaFull, open)
    GlobalReason.NoUnmeteredNetwork -> said(Case.Unmetered, open, remedy = Remedy.Options)
    GlobalReason.BatteryLow -> said(Case.Battery, open, remedy = Remedy.BackUpNow)
    GlobalReason.NotCharging -> said(Case.Charger, open, remedy = Remedy.BackUpNow)
    GlobalReason.Paused -> said(Case.Paused, open, s.background.pausedUntil, Remedy.Resume)
    else -> null
  }
  if (blocked != null) return stale(s, blocked)
  // A video may wait while a photo goes.
  if (status.uploading.isNotEmpty()) return said(Case.Uploading, waiting)
  val partWaits = GlobalReason.NoUnmeteredNetwork in setOf(status.videos, status.photos)
  if (ready > 0) return when {
    partWaits && status.leftForNow && !status.running -> stale(s, said(Case.PartUnmetered, ready, remedy = Remedy.Options))
    status.running -> said(Case.Uploading, waiting)
    else -> stale(s, said(Case.Queued, open))
  }
  if (totals.hashing > 0) {
    return if (hashingIsStuck(s.hashing)) said(Case.Unread, totals.hashing, remedy = Remedy.TryNow) else said(Case.Preparing, totals.hashing)
  }
  if (totals.confirming > 0) return said(Case.Confirming, totals.confirming)
  return settled(s, totals, progress, status.checkedAt)
}

private fun away(s: Situation, totals: BackupTotals?, said: (Case, Int, Long?, Remedy?) -> Said): Said {
  val contact = s.status?.checkedAt
  if (totals == null || contact == null || !phoneIsKnown(s.index)) return said(Case.Away, 0, contact, Remedy.TryNow)
  val left = totals.waiting + totals.confirming + totals.unreadable
  if (left > 0) return if (s.now - contact >= DAY) said(Case.AwaySince, left, contact, null) else said(Case.AwayWaiting, left, contact, Remedy.TryNow)
  val last = settled(s, totals, null, contact)
  return if (last.case == Case.Done) said(Case.AwayDone, last.count, contact, Remedy.TryNow) else said(Case.Away, 0, contact, Remedy.TryNow)
}

private fun stale(s: Situation, said: Said): Said {
  val good = s.background.staleSince ?: return said
  return if (s.now - good >= STALE_AFTER) said.copy(case = Case.Stale, cause = said.case, since = good) else said
}

/** Nothing is on its way any more. What is left is for the user, or there is nothing. */
private fun settled(s: Situation, totals: BackupTotals, progress: Float?, checkedAt: Long?): Said {
  val failed = totals.failingCount + totals.unreadable
  val cardOut = s.chosen.any { !it.mounted }
  fun said(case: Case, count: Int, remedy: Remedy? = null) =
    Said(case, count, totals.backedUp, checkedAt, null, progress, remedy, totals.keptAsDuplicate, totals.leftOut, totals.keptOff, known = true, cardOut = cardOut)
  return when {
    failed > 0 -> said(Case.Failed, failed, Remedy.SeeFailed)
    totals.needsAttention > 0 -> said(Case.NeedsAttention, totals.needsAttention, Remedy.SeeAttention)
    totals.inServerTrash > 0 -> said(Case.Trashed, totals.inServerTrash, Remedy.SeeTrash)
    totals.backedUp == 0 && totals.keptAsDuplicate == 0 -> said(Case.Empty, totals.leftOut + totals.keptOff)
    totals.backedUp == 0 -> said(Case.Kept, totals.keptAsDuplicate)
    s.status?.onlyPicked == true -> said(Case.OnlyPicked, totals.backedUp)
    totals.keptAsDuplicate > 0 || totals.leftOut > 0 || totals.keptOff > 0 || totals.heldForAnswer > 0 || cardOut -> said(Case.Some, totals.backedUp)
    else -> said(Case.Done, totals.backedUp)
  }
}

/** Of all that is chosen. What is on its way counts as far as it is. */
internal fun BackupTotals.progress(sent: Double): Float? =
  if (total == 0) null else ((backedUp + keptAsDuplicate + heldForAnswer + sent.coerceAtMost(waiting.toDouble())) / total).toFloat().coerceIn(0f, 1f)

/** How far back the backup is: when the newest photo was taken that is left and goes by itself (iOS `Say.swift`). */
sealed interface Reach {
  /** It is among those that go now. */
  data class Working(val at: Long) : Reach

  /** It goes first when what is in the way is not any more. */
  data class Next(val at: Long) : Reach
}

/** Null where nothing is left, or nothing would go by itself. */
fun reach(said: Said, status: BackupStatus?): Reach? {
  // Of a photo without a date nothing is said.
  val at = status?.newestLeft?.takeIf { it != 0L } ?: return null
  return when (said.case) {
    // The last photo may still be on the page when only videos are left, and those do not go yet.
    Case.Uploading, Case.Preparing -> if (status.newestLeftWaits) Reach.Next(at) else Reach.Working(at)
    Case.NeedsLocation, Case.DeviceFull, Case.LocalNetwork, Case.NewNetwork, Case.AwayWaiting, Case.AwaySince, Case.ServerTrouble, Case.QuotaFull,
    Case.Paused, Case.Unmetered, Case.PartUnmetered, Case.Charger, Case.Battery, Case.Stale, Case.Queued,
    -> Reach.Next(at)
    Case.Loading, Case.SignedOut, Case.SessionEnded, Case.NotSetUp, Case.Off, Case.NoPhotoAccess, Case.NothingChosen, Case.Away, Case.AwayDone,
    Case.WrongServer, Case.CannotRead, Case.Checking, Case.Looking, Case.IndexFailed, Case.Unread, Case.Confirming, Case.Failed, Case.NeedsAttention,
    Case.Trashed, Case.Empty, Case.OnlyPicked, Case.Some, Case.Kept, Case.Done,
    -> null
  }
}

/** What the account's picture shows. Never a check while anything is pending. */
sealed interface Mark {
  data object Off : Mark

  /** Null [progress]: not known how far. */
  data class Working(val progress: Float?) : Mark
  data object Waiting : Mark
  data object Attention : Mark
  data object Failing : Mark
  data object Done : Mark
}

/** Null while nothing is known, and where the picture has nothing to add. */
fun mark(said: Said): Mark? = when (said.case) {
  // Photos in the server's trash are where the user put them (Cleanup puts them there): no "!" for them, and no check either,
  // which would say they are backed up (as on iOS).
  Case.Loading, Case.Looking, Case.Away, Case.Trashed -> null
  Case.NotSetUp, Case.Off, Case.NothingChosen -> Mark.Off
  Case.Uploading -> Mark.Working(said.progress)
  Case.Checking, Case.Preparing, Case.Confirming -> Mark.Working(null)
  Case.AwayWaiting, Case.Paused, Case.Unmetered, Case.PartUnmetered, Case.Charger, Case.Battery, Case.Queued -> Mark.Waiting
  Case.NoPhotoAccess, Case.NeedsLocation, Case.LocalNetwork, Case.NewNetwork, Case.WrongServer, Case.CannotRead, Case.IndexFailed, Case.Unread,
  Case.NeedsAttention, Case.OnlyPicked,
  -> Mark.Attention
  Case.SignedOut, Case.SessionEnded, Case.DeviceFull, Case.AwaySince, Case.ServerTrouble, Case.QuotaFull, Case.Stale, Case.Failed -> Mark.Failing
  Case.Empty, Case.AwayDone, Case.Some, Case.Kept, Case.Done -> Mark.Done
}
