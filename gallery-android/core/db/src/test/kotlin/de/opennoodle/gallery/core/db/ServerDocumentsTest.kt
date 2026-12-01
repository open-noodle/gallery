package de.opennoodle.gallery.core.db

import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerDocumentsTest {
  @Test
  fun `documents belong to an account, the newest wins, and they go with it`() = world {
    val cache = DatabaseServerCache(db) { 1 }
    val other = session.account.copy(local = "other")
    assertNull(cache.read(session.account, "config"))
    cache.write(session.account, "config", "1")
    cache.write(session.account, "config", "2")
    cache.write(session.account, "features", "3")
    cache.write(other, "config", "4")
    assertEquals("2", cache.read(session.account, "config"))
    cache.clear(session.account)
    assertNull(cache.read(session.account, "config"))
    assertNull(cache.read(session.account, "features"))
    assertEquals("4", cache.read(other, "config"))
  }

  @Test
  fun `a wipe of the remote tables leaves documents to their account`() = world {
    val cache = DatabaseServerCache(db) { 1 }
    cache.write(session.account, "config", "1")
    db.write { wipeRemote() }
    assertEquals("1", cache.read(session.account, "config"))
  }

  @Test
  fun `preferences are the user's own`() = world {
    assertNull(db.read { preferences(session.account.userId) })
    db.write {
      upsert(RemoteTable.UserMetadata, id("peer"), "preferences", """{"of":"peer"}""")
      upsert(RemoteTable.UserMetadata, session.account.userId, "onboarding", """{"of":"onboarding"}""")
      upsert(RemoteTable.UserMetadata, session.account.userId, "preferences", """{"of":"me"}""")
    }
    assertEquals("""{"of":"me"}""", db.read { preferences(session.account.userId) })
    assertEquals("""{"of":"me"}""", db.observe(PREFERENCES) { preferences(session.account.userId) }.first())
  }

  @Test
  fun `the time of the last complete sync is this session's, and unknown during a reset`() = world {
    assertNull(db.read { completedAt(session) })
    db.write { completeSync(session, 42) }
    assertEquals(42L, db.read { completedAt(session) })
    assertNull(db.read { completedAt(session.copy(generation = 2)) })
    db.write { beginReset() }
    assertNull(db.read { completedAt(session) })
  }
}
