package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.FileHash
import de.opennoodle.gallery.core.api.FileVersion
import de.opennoodle.gallery.core.api.ServerCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The table "what backed up means", row by row and then every combination. */
class StandingTest {
  private fun of(server: ServerCopy = ServerCopy.None, journal: JournalFact = JournalFact.None, supported: Boolean = true, hash: FileHash = FileHash.Hashed, shared: Boolean = false) =
    standing(PhotoFacts(server, journal, supported, hash, shared))

  private fun Standing.row() = listOf(name, upload, freeUp, inTotals)

  @Test
  fun `the table`() {
    val after = FreeUp.AfterLiveCheck
    val never = FreeUp.Never
    for ((expected, standing) in listOf(
      listOf("BackedUp", false, after, true) to of(server = ServerCopy.Untrashed),
      listOf("BackedUpNotCheckable", false, never, true) to of(server = ServerCopy.Locked),
      listOf("Confirming", false, never, true) to of(journal = JournalFact.Accepted),
      listOf("InServerTrash", false, never, true) to of(server = ServerCopy.Trashed),
      listOf("KeptAsDuplicate", false, never, true) to of(journal = JournalFact.KeptDuplicate),
      listOf("NeedsAttention", false, never, true) to of(journal = JournalFact.TrashedDuplicate),
      listOf("Waiting", true, never, true) to of(),
      listOf("NotSupported", false, never, false) to of(supported = false),
      listOf("Shared", false, never, false) to of(shared = true),
    )) assertEquals(expected, standing.row())
    assertEquals("every standing is in the table", 9, Standing.entries.size)
  }

  @Test
  fun `every combination stands as exactly one row, whose facts come in a fixed order`() {
    var seen = 0
    for (server in ServerCopy.entries) for (journal in JournalFact.entries) for (supported in listOf(true, false)) for (hash in FileHash.entries) for (shared in listOf(false, true)) {
      val expected = when (server) {
        ServerCopy.Untrashed -> "BackedUp"
        ServerCopy.Locked -> "BackedUpNotCheckable"
        ServerCopy.Trashed -> "InServerTrash"
        ServerCopy.None -> when (journal) {
          JournalFact.Accepted -> "Confirming"
          JournalFact.KeptDuplicate -> "KeptAsDuplicate"
          JournalFact.TrashedDuplicate -> "NeedsAttention"
          JournalFact.None -> if (!supported) "NotSupported" else if (shared) "Shared" else "Waiting"
        }
      }
      val standing = of(server, journal, supported, hash, shared)
      assertEquals("$server $journal $supported $hash $shared", expected, standing.name)
      // The two things that must never go wrong.
      if (standing.upload) assertTrue("$server $journal", server == ServerCopy.None && journal == JournalFact.None && !shared)
      if (standing.freeUp != FreeUp.Never) assertEquals(ServerCopy.Untrashed, server)
      seen++
    }
    assertEquals(4 * 4 * 2 * 3 * 2, seen)
  }

  @Test
  fun `what the journal says of an answer`() {
    fun fact(relation: Relation, trashed: Boolean) = Accepted(Sha1(ByteArray(20)), remoteId(ByteArray(16)), relation, trashed, 0, null, null).fact
    for (trashed in listOf(false, true)) for (relation in listOf(Relation.Same, Relation.Unknown)) assertEquals(JournalFact.Accepted, fact(relation, trashed))
    assertEquals(JournalFact.KeptDuplicate, fact(Relation.Other, false))
    assertEquals(JournalFact.TrashedDuplicate, fact(Relation.Other, true))
  }

  @Test
  fun `why one waits`() {
    fun attempt(error: AttemptError?) =
      Attempt(Source.Shared(1), FileVersion(1, 1, 1), null, "", AttemptPhase.Failed, 1, 1, 10, 20, error, "why")
    fun reason(hash: FileHash = FileHash.Hashed, error: AttemptError? = null, tried: Boolean = error != null, noRoom: Boolean = false) =
      photoReason(hash, if (tried) attempt(error) else null, noRoom)
    assertEquals(PhotoReason.Next, reason())
    assertEquals(PhotoReason.Hashing, reason(FileHash.Pending))
    assertEquals(PhotoReason.Unreadable, reason(FileHash.Unreadable, AttemptError.TooLarge))
    assertEquals(PhotoReason.NoRoom, reason(noRoom = true))
    assertEquals(PhotoReason.Failed(20), reason(tried = true, noRoom = true))
    for ((error, expected) in mapOf(
      AttemptError.Changed to PhotoReason.Changed(20), AttemptError.Gone to PhotoReason.Changed(20), AttemptError.Unreadable to PhotoReason.Unreadable,
      AttemptError.TooLarge to PhotoReason.TooLarge(20), AttemptError.Rejected to PhotoReason.Rejected("why", 20), AttemptError.Failed to PhotoReason.Failed(20),
    )) assertEquals(expected, reason(error = error))
    assertEquals(6, AttemptError.entries.size)
  }
}
