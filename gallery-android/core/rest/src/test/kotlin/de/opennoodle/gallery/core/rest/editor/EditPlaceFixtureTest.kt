package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.search.fixtureCases
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/edit_place`: whether a photo is edited on the server or on the phone, in both apps. */
@RunWith(Parameterized::class)
class EditPlaceFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = case.steps.forEachIndexed { index, step ->
    val where = "'${case.id}' step $index ${step.fn}"
    assertTrue(where, step.fn in EditPlaceRunner.functions && case.tags.all { it in EditPlaceRunner.supportedTags })
    assertEquals(where, step.expected, EditPlaceRunner.run(step.fn, step.input))
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("edit_place")
  }
}

object EditPlaceRunner : SuiteRunner {
  override val suite = "edit_place"
  override val supportedTags = setOf("fork")
  override val functions = setOf("editPlace")

  override fun run(fn: String, input: JsonObject): JsonElement {
    fun flag(name: String) = input.getValue(name).jsonPrimitive.boolean
    val kind = input.getValue("kind").jsonPrimitive.content
    val photo = AssetDetails(
      AssetRef(RowKey(0, 1), RemoteId(9, 9).takeIf { flag("onServer") }, DeviceKey("external_primary", "1", 1).takeIf { flag("onDevice") }),
      RemoteId(1, 1).takeIf { flag("onServer") }, if (kind == "video") AssetKind.Video else AssetKind.Image, if (kind == "unsupported") "a.insp" else "a.jpg",
      0, null, 100, 100, null, false, flag("edited"), null, kind == "motion", kind == "animated",
      if (flag("locked")) AssetVisibility.Locked else AssetVisibility.Timeline, 1L.takeIf { flag("trashed") }, null, null, null, null, null, 0,
    )
    return when (EditPlace.of(photo, online = !flag("offline"), readOnly = flag("readOnly"))) {
      EditPlace.Server -> JsonPrimitive("server")
      EditPlace.Device -> JsonPrimitive("device")
      null -> JsonNull
    }
  }
}
