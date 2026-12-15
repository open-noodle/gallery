package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.Instant

/**
 * One test per case of `fixtures/album_sort`: what upstream's `RemoteAlbumService.sortAlbums` returns, pinned albums first, replayed on
 * [sortAlbums]. A case tagged `native-differs` holds runs of equal albums (`ties`), which Dart leaves in the order it was given them and
 * this app orders by name, then id ([AlbumListsTest]); there the order inside each run is not compared, everything else is.
 */
@RunWith(Parameterized::class)
class AlbumSortFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() {
    assertTrue("${case.id}: a tag this runner does not handle", case.tags.all { it in TAGS })
    val inexact = "native-differs" in case.tags
    case.steps.forEachIndexed { index, step ->
      val where = "'${case.id}' step $index ${step.input["mode"]} reverse=${step.input["reverse"]}"
      assertEquals(where, "sortAlbums", step.fn)
      val mode = mode(step.input.getValue("mode").jsonPrimitive.content)
      val albums = step.input.getValue("items").jsonArray.map { album(it.jsonObject) }
      val actual = sortAlbums(albums, mode, step.input.getValue("reverse").jsonPrimitive.boolean).map { "${it.id}" }
      val expected = step.expected.jsonObject
      val ids = expected.getValue("ids").jsonArray.map { it.jsonPrimitive.content }
      val ties = expected.getValue("ties").jsonArray.map { run -> run.jsonArray.map { it.jsonPrimitive.content } }
      assertEquals("$where: ties only where the case says the apps differ", inexact, ties.isNotEmpty())
      assertEquals(where, unordered(ids, ids, ties), unordered(ids, actual, ties))
    }
  }

  companion object {
    private val TAGS = setOf("native-differs")

    /** The Dart enum names. */
    private fun mode(wire: String) = when (wire) {
      "title" -> AlbumSortMode.Title
      "assetCount" -> AlbumSortMode.PhotoCount
      "lastModified" -> AlbumSortMode.LastModified
      "created" -> AlbumSortMode.Created
      "mostRecent" -> AlbumSortMode.MostRecent
      "mostOldest" -> AlbumSortMode.Oldest
      else -> error("no sort mode '$wire'")
    }

    private fun JsonObject.time(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { Instant.parse(it.content).toEpochMilli() }

    private fun album(o: JsonObject) = Album(
      RemoteId.parse(o.getValue("id").jsonPrimitive.content)!!, o.getValue("name").jsonPrimitive.content, "", o.time("createdAt")!!, o.time("updatedAt")!!,
      null, false, AlbumOrder.NewestFirst, o.getValue("assetCount").jsonPrimitive.int, o.time("firstAt"), o.time("lastAt"), null, null, false,
      o.getValue("isPinned").jsonPrimitive.boolean,
    )

    /** [order] with each run of [ties] sorted where [expected] has it. */
    private fun unordered(expected: List<String>, order: List<String>, ties: List<List<String>>): List<String> {
      val out = order.toMutableList()
      for (run in ties) {
        val at = expected.indexOf(run.first())
        val part = out.subList(at, at + run.size)
        val sorted = part.sorted()
        for (i in sorted.indices) part[i] = sorted[i]
      }
      return out
    }

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> {
      val dir = File(requireNotNull(System.getProperty("gallery.fixtures")) { "gallery.fixtures is not set" })
      return Fixtures.load(dir).filter { it.suite == "album_sort" }.flatMap { it.cases.orEmpty() }.also { check(it.isNotEmpty()) { "no case of album_sort" } }
    }
  }
}
