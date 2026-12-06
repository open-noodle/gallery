package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.api.DeletedOnServer
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Session

// Photos deleted on the server that are still on this phone wait for the user's answer (owner, 2026-12-06, as on iOS): the user
// deleted them on purpose, so backup does not upload them again while they are offered. Delete takes them off the phone; Keep leaves
// them out as kept off the server (the "Kept off the server" group once deleted for good, where Upload again undoes it). Until then they count in no group of the backup screen, only on its card.

/**
 * What [BackupFacts.deletedOnServer] lists, less what the user left out and what is on its way to the server again: the journal knows
 * that the server took the bytes again, or may have, before any sync does. What the user asked to upload is on its way too.
 */
internal suspend fun offeredDeletedOnServer(session: Session, facts: BackupFacts, journal: Journal): List<DeletedOnServer> {
  val found = facts.deletedOnServer(session)
  if (found.isNullOrEmpty()) return emptyList()
  val account = session.account
  val accepted = journal.accepted(account).mapTo(HashSet()) { it.sha1 }
  val busy = HashSet<DeviceKey>()
  journal.attempts(account).filter { it.ignored }.mapNotNullTo(busy) { (it.source as? Source.Device)?.key }
  journal.manual(account).filter { !it.failed }.mapNotNullTo(busy) { (it.source as? Source.Device)?.key }
  return found.filter { it.device !in busy && Sha1(it.sha1) !in accepted }
}

/** Of those offered, the ones backup would otherwise upload: deleted for good, so not in the server's trash. */
internal suspend fun heldForAnswer(session: Session, facts: BackupFacts, journal: Journal): Set<DeviceKey> =
  offeredDeletedOnServer(session, facts, journal).filterNot { it.isInTrash }.mapTo(HashSet()) { it.device }
