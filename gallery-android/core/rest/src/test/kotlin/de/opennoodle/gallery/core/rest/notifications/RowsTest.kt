package de.opennoodle.gallery.core.rest.notifications

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** Rows as the server writes them (`specs/2026-12-14-mobile-notifications-design.md`, "API contract"). */
class RowsTest {
  private val space = "0b3c3f7e-1111-4c2b-9a51-6b6f2b1a0e01"
  private val row = "7c1d0c51-2222-4b1e-8d0c-2f1b6e6f3a02"

  private fun parse(gallery: String?, extra: String = "") = galleryRow(
    Json.parseToJsonElement(
      """{"id":"$row","createdAt":"2026-12-14T10:00:00.000Z","level":"info","type":"Custom","title":"Anna added 23 photos to Family"$extra""" +
        (gallery?.let { ""","data":{"gallery":$it}""" } ?: "") + "}",
    ).jsonObject,
  )

  @Test
  fun `each kind with its fields`() {
    val assets = parse("""{"v":1,"kind":"spaceNewAssets","spaceId":"$space","spaceName":"Family","actorIds":["x"],"actorNames":["Anna","Tom","Eve","Bob"],"actorCount":4,"count":23}""")!!
    assertEquals(RemoteId.parse(row), assets.id)
    assertEquals(Instant.parse("2026-12-14T10:00:00Z").toEpochMilli(), assets.createdAt)
    assertEquals("Anna added 23 photos to Family", assets.title)
    assertEquals(NoticeTarget.SpaceAssets(RemoteId.parse(space)!!, "Family", listOf("Anna", "Tom", "Eve"), 4, 23), assets.target)

    val invite = parse("""{"v":1,"kind":"spaceInvite","spaceId":"$space","spaceName":"Family","inviterId":"x","inviterName":"Anna"}""")!!
    assertEquals(NoticeTarget.Invite(RemoteId.parse(space)!!, "Family", "Anna"), invite.target)

    val memory = parse("""{"v":1,"kind":"memory","memoryId":"$space","memoryType":"on_this_day","showAt":"2026-12-14T00:00:00.000Z","hideAt":"2026-12-15T00:00:00.000Z","yearsAgo":3,"assetCount":12,"expiresAt":"2026-12-15T00:00:00.000Z"}""")!!
    assertEquals(NoticeTarget.Memory(RemoteId.parse(space)!!, "on_this_day", 3, 12), memory.target)
    assertEquals(Instant.parse("2026-12-15T00:00:00Z").toEpochMilli(), memory.expiresAt)

    val cleanup = parse("""{"v":1,"kind":"cleanup","newCount":12,"queues":{"blurry":12}}""")!!
    assertEquals(NoticeTarget.Cleanup(12), cleanup.target)
    assertNull(cleanup.expiresAt)
  }

  @Test
  fun `what is not a Gallery row of a known kind and version 1 is dropped, and a missing count is no reason`() {
    assertNull("upstream's own", parse(null))
    assertNull("a newer kind", parse("""{"v":1,"kind":"favoritePerson","personId":"$space"}"""))
    assertNull("a newer version", parse("""{"v":2,"kind":"cleanup","newCount":1}"""))
    assertNull("no target", parse("""{"v":1,"kind":"spaceInvite","spaceName":"Family"}"""))
    assertEquals(NoticeTarget.SpaceAssets(RemoteId.parse(space)!!, "", emptyList(), 1, 1), parse("""{"v":1,"kind":"spaceNewAssets","spaceId":"$space"}""")!!.target)
  }

  @Test
  fun `names are cut to one line`() {
    val invite = parse("""{"v":1,"kind":"spaceInvite","spaceId":"$space","spaceName":"Fam\nily","inviterName":"An‮na"}""")!!
    assertEquals(1, (invite.target as NoticeTarget.Invite).spaceName.lines().size)
  }
}
