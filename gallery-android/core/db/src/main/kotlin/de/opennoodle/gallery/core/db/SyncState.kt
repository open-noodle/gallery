package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Session

/** What the sync engine has to remember between streams. Each call is meant to run inside the write it belongs to. */

/** The row of [account], made if it is new. */
fun Transaction.accountId(account: AccountKey): Long =
  single("SELECT id FROM account WHERE user_id = ?1 AND local = ?2", account.userId, account.local) { it.long(0) }
    ?: single(
      "INSERT INTO account (user_id, local) VALUES (?1, ?2) RETURNING id", account.userId, account.local,
    ) { it.long(0) }!!

/**
 * Before the first stream of a session. Remote tables hold one account: another one's rows go first (4.4, rule 7). The same
 * account's rows stay, but the server starts over for a new session and never says what it deleted since, so this is a reset.
 */
fun Transaction.startSession(session: Session) {
  val account = accountId(session.account)
  val (stored, generation) = single("SELECT account, generation FROM sync_state") { it.longOrNull(0) to it.longOrNull(1) }!!
  if (stored == account && generation == session.generation) return
  if (stored == account) beginReset() else wipeRemote()
  execute("UPDATE sync_state SET account = ?1, generation = ?2", account, session.generation)
}

/** Empties every remote table and the acks: sign-out, a 401, another account. Device rows, hashes and choices stay. */
fun Transaction.wipeRemote() {
  for (table in RemoteTable.entries) execute("DELETE FROM ${table.table}")
  execute("DELETE FROM sync_ack")
  execute("UPDATE sync_state SET account = NULL, generation = NULL, resetting = 0, completed_at = NULL")
}

/** `SyncResetV1`: everything stored becomes stale and stays visible (rule 6). A second reset on the way starts over. */
fun Transaction.beginReset() {
  execute("UPDATE sync_state SET mark = mark + 1, resetting = 1")
  execute("DELETE FROM sync_ack")
}

/**
 * `SyncCompleteV1` of [session]. After a reset, what the resync did not bring is gone; returns how many rows went. Links of
 * device albums to albums the server no longer has go too.
 */
fun Transaction.completeSync(session: Session, now: Long): Int {
  check(long("SELECT count(*) $THIS_SESSION", *session.bound()) == 1L) { "the remote tables belong to another session" }
  val before = long("SELECT total_changes()")
  if (long("SELECT resetting FROM sync_state") == 1L) {
    for (table in RemoteTable.entries) execute("DELETE FROM ${table.table} WHERE mark < $MARK")
  }
  val swept = long("SELECT total_changes()") - before
  execute("UPDATE sync_state SET resetting = 0, completed_at = ?1", now)
  val account = accountId(session.account)
  execute(
    "DELETE FROM device_album_link WHERE account = ?1 AND seen = 1 AND remote_album_id NOT IN (SELECT id FROM remote_album)",
    account,
  )
  execute(
    "UPDATE device_album_link SET seen = 1 WHERE account = ?1 AND seen = 0 AND remote_album_id IN (SELECT id FROM remote_album)",
    account,
  )
  return swept.toInt()
}

/** In the write that stored the batch; `sent` once the server has it. */
fun Transaction.noteAck(type: String, ack: String) = execute(
  "INSERT INTO sync_ack VALUES (?1, ?2, 0) ON CONFLICT (type) DO UPDATE SET ack = excluded.ack, sent = 0", type, ack,
)

fun Transaction.ackSent(type: String, ack: String) = execute("UPDATE sync_ack SET sent = 1 WHERE type = ?1 AND ack = ?2", type, ack)

/**
 * Whether anything of this session's stream is here. If not, whatever checkpoints the server has for it are of rows this
 * database never had or no longer has.
 */
fun Sql.hasReceived(): Boolean = long("SELECT EXISTS (SELECT 1 FROM sync_ack)") != 0L

fun Sql.unsentAcks(): Map<String, String> =
  query("SELECT type, ack FROM sync_ack WHERE sent = 0 ORDER BY type") { it.text(0) to it.text(1) }.toMap()

/** Whether a whole stream has arrived in [session] and no reset is under way. Until then nothing is known to be missing. */
fun Sql.isComplete(session: Session): Boolean =
  long("SELECT count(*) $THIS_SESSION AND s.resetting = 0 AND s.completed_at IS NOT NULL", *session.bound()) == 1L

/** When everything had last arrived in [session]. Null while a reset is under way, like [isComplete]. */
fun Sql.completedAt(session: Session): Long? =
  single("$COMPLETED_AT AND s.resetting = 0", *session.bound()) { it.longOrNull(0) }

fun Sql.staleRows(table: RemoteTable): Long =
  long("SELECT count(*) FROM ${table.table} WHERE mark < $MARK")

private const val THIS_SESSION =
  "FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2 AND s.generation = ?3"

/** What [completedAt] reads. */
const val COMPLETED_AT = "SELECT s.completed_at $THIS_SESSION"

private fun Session.bound(): Array<Any?> = arrayOf(account.userId, account.local, generation)
