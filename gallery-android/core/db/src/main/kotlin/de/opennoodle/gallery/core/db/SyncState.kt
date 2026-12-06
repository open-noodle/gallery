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
  execute("DELETE FROM remote_asset_gone")
  execute("DELETE FROM sync_ack")
  execute("DELETE FROM sync_held")
  execute("DELETE FROM patch")
  execute("UPDATE sync_state SET account = NULL, generation = NULL, resetting = 0, completed_at = NULL, completed_mark = NULL, space_people = 0")
}

/** `SyncResetV1`: everything stored becomes stale and stays visible (rule 6). A second reset on the way starts over. */
fun Transaction.beginReset() {
  execute("UPDATE sync_state SET mark = mark + 1, resetting = 1")
  execute("DELETE FROM sync_ack")
}

/**
 * What of a whole stream could not be read: [types] with whether each decides which of the viewer's own photos the server has.
 * A row of [keep] that a resync did not bring may be in there, so it is not known to be gone.
 */
class HeldBack(val types: Map<String, Boolean>, val keep: Set<RemoteTable>) {
  companion object {
    val Nothing = HeldBack(emptyMap(), emptySet())
  }
}

/**
 * `SyncCompleteV1` of [session]. After a reset, what the resync did not bring is gone; returns how many rows went. Links of
 * device albums to albums the server no longer has go too. What [held] may have brought is left stale, for a later stream to
 * settle, and the reset goes on until then.
 */
/** [spacePeople]: the stream asked for the people of spaces, and none of their lines was held back. */
fun Transaction.completeSync(session: Session, now: Long, held: HeldBack = HeldBack.Nothing, spacePeople: Boolean = false): Int {
  check(long("SELECT count(*) $THIS_SESSION", *session.bound()) == 1L) { "the remote tables belong to another session" }
  val resetting = long("SELECT resetting FROM sync_state") == 1L
  val before = long("SELECT total_changes()")
  if (resetting) {
    for (table in RemoteTable.entries - held.keep) execute("DELETE FROM ${table.table} WHERE mark < $MARK")
  }
  val swept = long("SELECT total_changes()") - before
  val unsettled = resetting && held.keep.any { long("SELECT EXISTS (SELECT 1 FROM ${it.table} WHERE mark < $MARK)") != 0L }
  settlePatches(now)
  execute("UPDATE sync_state SET resetting = ?1, completed_at = ?2, completed_mark = mark, space_people = ?3", unsettled, now, spacePeople)
  execute("DELETE FROM sync_held")
  for ((type, decides) in held.types) execute("INSERT INTO sync_held VALUES (?1, ?2)", type, decides)
  val account = accountId(session.account)
  if (RemoteTable.RemoteAlbum !in held.keep) {
    execute(
      "DELETE FROM device_album_link WHERE account = ?1 AND seen = 1 AND remote_album_id NOT IN (SELECT id FROM remote_album)",
      account,
    )
  }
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

/**
 * Whether it is known which of the viewer's photos the server has: a whole stream has arrived in [session] since the last
 * reset, and what could not be read of it decides nothing about them. Rows still stale never count as the server's.
 */
fun Sql.isComplete(session: Session): Boolean = long(
  "SELECT count(*) $THIS_SESSION AND $WHOLE AND NOT EXISTS (SELECT 1 FROM sync_held WHERE decides_backup = 1)", *session.bound(),
) == 1L

/** When a whole stream had last arrived in [session]. Null from a reset until the next one. */
fun Sql.completedAt(session: Session): Long? = single("$COMPLETED_AT AND $WHOLE", *session.bound()) { it.longOrNull(0) }

fun Sql.staleRows(table: RemoteTable): Long =
  long("SELECT count(*) FROM ${table.table} WHERE mark < $MARK")

/** What [heldTypes] reads. */
const val HELD = "SELECT type, decides_backup FROM sync_held ORDER BY type"

/** What could not be read of the last whole stream, see [HeldBack]. */
fun Sql.heldTypes(): Map<String, Boolean> = query(HELD) { it.text(0) to it.boolean(1) }.toMap()

/**
 * Whether the server may have forgotten deletions it never told: it keeps them for 31 days, and asks for a reset only where an
 * end of a sync older than 30 was acknowledged. While something is held none is, so nobody but this would notice. False
 * until the resync that follows is whole, so that one which breaks off does not begin anew.
 */
fun Sql.mayHaveMissedDeletions(now: Long): Boolean = long(
  "SELECT count(*) FROM sync_state s WHERE $WHOLE AND s.completed_at < ?1 AND NOT EXISTS (SELECT 1 FROM sync_ack WHERE type = 'SyncCompleteV1')",
  now - DELETIONS_KEPT,
) != 0L

private const val DELETIONS_KEPT = 30 * 86_400_000L

private const val WHOLE = "s.completed_mark = s.mark"

private const val THIS_SESSION =
  "FROM sync_state s JOIN account a ON a.id = s.account WHERE a.user_id = ?1 AND a.local = ?2 AND s.generation = ?3"

/** What [completedAt] reads. */
const val COMPLETED_AT = "SELECT s.completed_at $THIS_SESSION"

private fun Session.bound(): Array<Any?> = arrayOf(account.userId, account.local, generation)
