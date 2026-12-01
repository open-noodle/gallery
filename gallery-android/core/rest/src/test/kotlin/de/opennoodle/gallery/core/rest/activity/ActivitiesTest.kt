package de.opennoodle.gallery.core.rest.activity

import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.LONG
import de.opennoodle.gallery.core.rest.Recorded
import de.opennoodle.gallery.core.rest.Server
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

/** `activity_store_test.dart`, and activity against what three real servers answered and what none does. */
class ActivitiesTest {
  private fun uuid(name: String) = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!
  private fun Server.activities() = LiveActivities(scope, sessions, lists, transport = transport)

  private fun recorded(vararg fixtures: String, block: suspend Recorded.(LiveActivities) -> Unit) {
    for (server in listOf("gallery", "old", "immich")) runBlocking {
      val recorded = Recorded(server)
      val contract = recorded.contract(*fixtures)
      Server(recorded.id("me")).use { world ->
        withTimeout(LONG) { recorded.block(world.with(contract).activities()) }
        assertEquals("$server ${fixtures.toList()}", emptyList<String>(), contract.unmatched)
        assertEquals(server, fixtures.toSet(), contract.served.map { it.drop(4) }.toSet())
      }
    }
  }

  // Against the recorded servers

  @Test
  fun `an album's activity is all of it, oldest first, a photo's its own`() {
    recorded("activities", "activities-asset") { activities ->
      assertNull(activities.of(id("album")).refresh())
      val all = activities.of(id("album")).state.value.value!!
      assertEquals(
        listOf("Lovely" to null, "This one" to id("a"), "" to id("a"), "" to null, "Hello" to null), all.map { it.text to it.asset },
      )
      assertEquals(listOf(ActivityType.Comment, ActivityType.Comment, ActivityType.Like, ActivityType.Like, ActivityType.Comment), all.map { it.type })
      assertEquals(listOf("Me", "Me", "Me", "Me", "Ben"), all.map { it.user!!.name })
      assertEquals(true, all.all { it.album == id("album") && it.createdAt > 0 })
      assertNull(activities.of(id("album"), id("a")).refresh())
      assertEquals(listOf("This one", ""), activities.of(id("album"), id("a")).state.value.value!!.map { it.text })
      assertEquals(id("like"), all.likeOf(id("me"), id("a"))!!.id)
      assertEquals("the album's own", null, all.likeOf(id("me"), null)!!.asset)
      assertNull(all.likeOf(id("ben"), null))
      assertNull(all.likeOf(null, null))
    }
    recorded("activities-none") { activities ->
      assertNull(activities.of(id("album")).refresh())
      assertEquals(emptyList<Activity>(), activities.of(id("album")).state.value.value)
    }
  }

  @Test
  fun `what is said and liked is sent as the server takes it`() {
    recorded("comment") { assertNull(it.comment(id("album"), null, " Lovely\n").await()) }
    recorded("comment-asset") { assertNull(it.comment(id("album"), id("a"), "This one").await()) }
    recorded("like") { assertNull(it.like(id("album"), null).await()) }
    recorded("like-asset") { assertNull(it.like(id("album"), id("a")).await()) }
    recorded("like-asset-again") { assertNull("it is liked once", it.like(id("album"), id("a")).await()) }
  }

  private fun Recorded.of(name: String) = Activity(id(name), id("album"), type = ActivityType.Comment)

  @Test
  fun `one's own is removed, and in one's own album everybody's`() {
    recorded("unlike") { assertNull(it.remove(of("like")).await()) }
    recorded("comment-delete") { assertNull(it.remove(of("comment")).await()) }
    recorded("comment-delete-as-owner") { assertNull(it.remove(of("theirs")).await()) }
    val refused = AppError.Validation("Not found or no activity.delete access")
    recorded("comment-delete-not-mine") { assertEquals(refused, it.remove(of("onHis")).await()) }
    recorded("comment-delete-again") { assertEquals(refused, it.remove(of("comment")).await()) }
  }

  @Test
  fun `where it is turned off, or not the viewer's to see, the server says so`() {
    val refused = AppError.Validation("Not found or no activity.create access")
    recorded("comment-disabled") { assertEquals(refused, it.comment(id("album"), null, "No").await()) }
    recorded("like-disabled") { assertEquals(refused, it.like(id("album"), id("a")).await()) }
    recorded("activities-of-a-stranger") { assertEquals(AppError.Validation("Not found or no album.read access"), it.of(id("stranger")).refresh()) }
  }

  @Test
  fun `the recorded requests are all in use`() {
    val here = setOf(
      "activities", "activities-asset", "activities-none", "activities-of-a-stranger", "comment", "comment-asset", "like", "like-asset", "like-asset-again", "unlike",
      "comment-delete", "comment-delete-again", "comment-delete-as-owner", "comment-delete-not-mine", "comment-disabled", "like-disabled",
    )
    for (server in listOf("gallery", "old", "immich")) assertEquals(here, Recorded(server).names.filter { !it.startsWith("link") && !it.startsWith("partner") }.toSet())
  }

  // What shows

  private fun row(name: String, type: String = "comment", asset: String? = null, user: String = "me", comment: String? = name) =
    """{"id":"${uuid(name)}","type":"$type","createdAt":"2026-01-01T00:00:00Z","assetId":${asset?.let { "\"${uuid(it)}\"" }},"comment":${comment?.let { "\"$it\"" }},"user":{"id":"${uuid(user)}","name":"$user"}}"""

  private fun answering(answer: (String) -> Pair<Int, String>, block: suspend Server.(LiveActivities) -> Unit) = runBlocking {
    Server(uuid("me")).use { world -> withTimeout(LONG) { world.block(world.answering(answer).activities()) } }
  }

  private fun LiveActivities.shown(asset: String? = null) = of(uuid("album"), asset?.let(::uuid)).state.value.value?.map { it.text }

  @Test
  fun `what is made is in the album's list and the photo's, and not in another's`() {
    var list = 200 to "[]"
    answering({ if (it.startsWith("GET")) list else 201 to row("new", asset = "a") }) { activities ->
      for (asset in listOf(null, "a", "b")) activities.of(uuid("album"), asset?.let(::uuid)).refresh()
      activities.of(uuid("other")).refresh()
      // Not read again yet.
      list = 500 to ""
      assertNull(activities.comment(uuid("album"), uuid("a"), "new").await())
      assertEquals(listOf(listOf("new"), listOf("new"), emptyList()), listOf(null, "a", "b").map { activities.shown(it) })
      assertEquals(emptyList<Activity>(), activities.of(uuid("other")).state.value.value)
      assertNull(activities.comment(uuid("album"), uuid("a"), "new").await())
      assertEquals("answered with the one there is", listOf("new"), activities.shown())
    }
  }

  @Test
  fun `what is removed is gone from all, and what is refused stays`() {
    var answer = 400 to """{"message":"no"}"""
    answering({ if (it.startsWith("GET")) 200 to "[${row("one", asset = "a")},${row("two")}]" else answer }) { activities ->
      for (asset in listOf(null, "a")) activities.of(uuid("album"), asset?.let(::uuid)).refresh()
      val one = activities.of(uuid("album")).state.value.value!!.first()
      assertEquals(AppError.Validation("no"), activities.remove(one).await())
      assertEquals(listOf("one", "two"), activities.shown())
      for (gone in listOf(204 to "", 404 to """{"message":"not there"}""")) {
        answer = gone
        assertNull(activities.remove(one).await())
        assertEquals(listOf("two"), activities.shown())
        activities.of(uuid("album")).refresh()
      }
    }
  }

  @Test
  fun `rows of older and newer servers are read for what they say`() = answering({
    200 to """[${row("one")},${row("x", type = "applause")},{"id":"nonsense","type":"like"},7,{"id":"${uuid("bare")}","type":"like"}]"""
  }) { activities ->
    assertNull(activities.of(uuid("album")).refresh())
    val all = activities.of(uuid("album")).state.value.value!!
    assertEquals(listOf(uuid("one"), uuid("bare")), all.map { it.id })
    assertEquals(ServerUser(uuid("me"), "me"), all[0].user)
    assertNull(all[1].user)
    assertNull("nobody's", all.likeOf(uuid("me"), null))
  }

  @Test
  fun `what others write cannot pass for the app's own words`() = answering({
    200 to """[${row("one", comment = "a\\u202Eb\\u0007\\n\\n\\n\\nc" + "x".repeat(9_000), user = "B\\u2066en\\n")}]"""
  }) { activities ->
    activities.of(uuid("album")).refresh()
    val one = activities.of(uuid("album")).state.value.value!!.single()
    assertEquals("ab\n\n c", one.text.take(6))
    assertEquals(2_000, one.text.length)
    assertEquals("Ben", one.user!!.name)
  }

  @Test
  fun `nothing is sent by nobody`() = answering({ 201 to row("new") }) { activities ->
    sessions.signOut()
    assertEquals(AppError.Unauthorized, activities.comment(uuid("album"), null, "x").await())
    assertEquals(AppError.Unauthorized, activities.like(uuid("album"), null).await())
    assertEquals(0, calls.size)
  }
}
