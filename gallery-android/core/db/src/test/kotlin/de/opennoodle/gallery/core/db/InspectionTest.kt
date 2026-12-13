package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.Inspected
import de.opennoodle.gallery.core.api.StoredFacts
import de.opennoodle.gallery.core.api.StoredIn
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** `asset_troubleshoot.page.dart`. */
class InspectionTest {
  private suspend fun World.inspect(row: Long): Inspected? {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      return DatabaseTimelines(scope, db, MutableStateFlow<SessionState>(SessionState.Active(session)), MutableStateFlow(zone)).inspect(RowKey(0, row))
    } finally {
      scope.cancel()
    }
  }

  private suspend fun World.rowOf(name: String) = db.read { long("SELECT row_key FROM remote_asset WHERE id = ?1", id(name)) }

  private operator fun StoredFacts.get(name: String): String? = facts.single { it.first == name }.second

  private fun List<StoredFacts>.places() = map { it.place }

  @Test
  fun `a photo on the server only`() = world {
    asset("a", stack = "s", library = "l", favorite = true, thumbHash = byteArrayOf(1, 2))
    city("a", "Berlin")
    val seen = inspect(rowOf("a"))!!
    assertEquals("a.jpg", seen.name)
    assertEquals(listOf(StoredIn.Server), seen.own.places())
    assertEquals(emptyList<StoredFacts>(), seen.matching)
    val facts = seen.own.single()
    assertEquals(
      listOf("${id("a")}", null, "${id(viewer)}", "timeline", "${id("s")}", "${id("l")}", "true", "false", "AQI=", "Berlin", null),
      listOf("Remote ID", "Local ID", "Owner ID", "Visibility", "Stack ID", "Library ID", "Is Favorite", "Is Edited", "Thumb Hash", "Location", "GPS Coordinates").map { facts[it] },
    )
    assertEquals(Base64.getEncoder().encodeToString(World.sha1("bytes of a")), facts["Checksum"])
    assertEquals(World.NOON, facts["Created At"])
    asset("b")
    assertNull("no EXIF", inspect(rowOf("b"))!!.own.single()["EXIF"])
  }

  @Test
  fun `a file that has no checksum has no matches to look for`() = world {
    album("camera")
    val seen = inspect(file("f", "camera", checksum = null))!!
    assertFalse(seen.hasChecksum)
    val facts = seen.own.single()
    assertEquals(StoredIn.Device, seen.own.single().place)
    assertEquals(listOf("pending", "camera", null, "external_primary/100 (v1)"), listOf("Hash State", "Album", "Checksum", "Local ID").map { facts[it] })
  }

  @Test
  fun `a merged photo is both, and knows its other copies`() = world {
    album("camera")
    album("messages")
    val file = file("f", "camera", checksum = "same")
    asset("a", checksum = "same")
    file("copy", "messages", checksum = "same")
    asset("theirs", owner = "partner", checksum = "same")
    assertEquals("the photo continues the file's row", file, rowOf("a"))
    val seen = inspect(file)!!
    assertTrue(seen.hasChecksum)
    assertEquals(listOf(StoredIn.Server, StoredIn.Device), seen.own.places())
    assertEquals(listOf("${id("a")}", "${id("a")}"), seen.own.map { it["Remote ID"] })
    assertEquals(1, seen.own.map { it["Local ID"] }.distinct().size)
    assertEquals(listOf("messages", null), seen.matching.map { one -> one.facts.firstOrNull { it.first == "Album" }?.second })
    assertEquals(listOf(null, "${id("theirs")}"), seen.matching.map { it["Remote ID"] })
  }

  @Test
  fun `a locked photo is not shown, nor its copy on the phone, nor as a match`() = world {
    asset("locked", checksum = "secret", visibility = "locked")
    album("camera")
    assertNull(inspect(rowOf("locked")))
    val copy = file("copy", "camera", checksum = "secret")
    assertNull(inspect(copy))
    asset("theirs", owner = "partner", checksum = "secret")
    val seen = inspect(rowOf("theirs"))!!
    assertFalse("${seen.matching.map { it.facts }}", seen.matching.any { it.place == StoredIn.Server })
  }

  @Test
  fun `a photo that is gone`() = world {
    assertNull(inspect(4711))
    asset("a")
    val row = rowOf("a")
    assertNotNull(inspect(row))
    deleteAsset("a")
    assertNull(inspect(row))
  }
}
