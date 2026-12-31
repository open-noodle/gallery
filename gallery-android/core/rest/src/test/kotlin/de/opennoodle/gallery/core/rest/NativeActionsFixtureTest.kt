package de.opennoodle.gallery.core.rest

import de.opennoodle.gallery.core.api.ActionContext
import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.AssetAction
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetFacts
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.api.CollectionAccess
import de.opennoodle.gallery.core.api.CollectionContext
import de.opennoodle.gallery.core.api.Eligibility
import de.opennoodle.gallery.core.api.PersonOperation
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.Space
import de.opennoodle.gallery.core.api.SpaceOperation
import de.opennoodle.gallery.core.api.Surface
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.api.ViewedPerson
import de.opennoodle.gallery.core.api.ViewedSpace
import de.opennoodle.gallery.core.api.ViewerAction
import de.opennoodle.gallery.core.api.ViewerButton
import de.opennoodle.gallery.core.api.ViewerContext
import de.opennoodle.gallery.core.api.ViewerOrigin
import de.opennoodle.gallery.core.api.facts
import de.opennoodle.gallery.core.api.offeredActions
import de.opennoodle.gallery.core.api.personAccess
import de.opennoodle.gallery.core.api.spaceAccess
import de.opennoodle.gallery.core.api.viewerBar
import de.opennoodle.gallery.core.api.viewerMenu
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.Policy
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditorServer
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.util.UUID

/** One test per case of `fixtures/native_actions`: who gets the editor, covers and pictures, and what selections the Flutter app has no recording of offer. */
@RunWith(Parameterized::class)
class NativeActionsFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = NativeActionsRunner.check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Fixtures.load(File(System.getProperty("gallery.fixtures.dir"), "native_actions")).flatMap { it.cases.orEmpty() }
  }
}

/** The formats are `fixtures/README.md`'s, "Native actions". */
private object NativeActionsRunner : SuiteRunner {
  override val suite = "native_actions"
  override val functions = setOf("selection", "spaceCover", "personPicture", "editor")

  private val everything = Capabilities(Capability.entries.toSet(), loaded = true)
  private val me = id("me")

  private fun id(name: String) = RemoteId.parse(UUID.nameUUIDFromBytes(name.toByteArray()).toString())!!

  private fun JsonObject.text(name: String) = get(name)?.jsonPrimitive?.contentOrNull

  private fun JsonObject.flag(name: String, otherwise: Boolean) = get(name)?.jsonPrimitive?.boolean ?: otherwise

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "selection" -> selection(input)
    "spaceCover" -> roles("owner", "editor", "viewer", "unknown") { role ->
      val may = spaceAccess(SpaceOperation.SetCover, SpaceRole.of(role), collections(input)) != CollectionAccess.Hidden
      inMenu(ViewerAction.SetSpaceCover, viewer(input, space = ViewedSpace(may)))
    }
    "personPicture" -> roles("own", "spaceOwner", "spaceEditor", "spaceViewer", "spaceNotReadYet") { whose ->
      val space = when (whose) {
        "own", "spaceNotReadYet" -> null
        else -> space(SpaceRole.of(whose.removePrefix("space").lowercase()))
      }
      val person = PersonRef(id("person"), if (whose == "own") null else id("space"))
      val may = personAccess(PersonOperation.EditPicture, person, space, collections(input)) != CollectionAccess.Hidden
      inMenu(ViewerAction.SetPersonPicture, viewer(input, person = ViewedPerson(may)))
    }
    "editor" -> JsonObject(
      mapOf("owner" to null, "spaceOwner" to true, "spaceEditor" to true, "spaceViewer" to false, "partner" to false, "notAnswered" to null)
        .mapValues { (who, answer) -> editor(input, isOwner = who == "owner", answer) },
    )
    else -> error("no function $fn")
  }

  private fun roles(vararg names: String, of: (String) -> String) = JsonObject(names.associateWith { JsonPrimitive(of(it)) })

  private fun collections(input: JsonObject) = CollectionContext(
    me, if (input.text("server") == "stock") Capabilities(setOf(Capability.Trash), loaded = true) else everything, Policy(input.flag("readOnly", false)), input.flag("online", true),
  )

  private fun space(role: SpaceRole?) =
    Space(id("space"), "Space", null, null, id("somebody"), null, null, true, true, null, 0, 0, emptyList(), 0, 0, emptyList(), role, true)

  private fun viewer(input: JsonObject, space: ViewedSpace? = null, person: ViewedPerson? = null) = ViewerContext(
    photo(isOwner = false, onServer = input.text("photo") == "server").facts(), me, if (input.text("opened") == "link") ViewerOrigin.DeepLink else ViewerOrigin.Other,
    space = space, person = person, isOnline = input.flag("online", true), readOnly = input.flag("readOnly", false),
  )

  private fun inMenu(action: ViewerAction, context: ViewerContext): String {
    val entry = viewerMenu(context).firstOrNull { it.first == action } ?: return "hidden"
    return if (entry.second == null) "allowed" else "offline"
  }

  private fun photo(
    isOwner: Boolean, onServer: Boolean = true, kind: AssetKind = AssetKind.Image, name: String = "IMG_1.jpg", durationMs: Long? = null, isMotion: Boolean = false,
    isAnimated: Boolean = false, isTrashed: Boolean = false, isLocked: Boolean = false,
  ) = AssetDetails(
    AssetRef(RowKey(0, 1), id("photo").takeIf { onServer }, DeviceKey("external_primary", "1", 1).takeIf { !onServer }), (if (isOwner) me else id("another")).takeIf { onServer },
    kind, name, 0, null, 100, 100, durationMs, false, false, id("clip").takeIf { isMotion }, isMotion, isAnimated, if (isLocked) AssetVisibility.Locked else AssetVisibility.Timeline,
    1L.takeIf { isTrashed }, null, null, null, null, null, 0,
  )

  private fun editor(input: JsonObject, isOwner: Boolean, answer: Boolean?): JsonArray {
    val state = input.text("state")
    val kind = input.text("photo")!!
    val photo = photo(
      isOwner, onServer = state != "deviceOnly", kind = if (kind == "video" || kind == "shortVideo") AssetKind.Video else AssetKind.Image,
      name = if (kind == "panorama") "IMG_1.insp" else "IMG_1.jpg", durationMs = mapOf("video" to 12_000L, "shortVideo" to 1_500L)[kind],
      isMotion = kind == "motion", isAnimated = kind == "animated", isTrashed = state == "trashed", isLocked = state == "locked",
    )
    val has = input.getValue("server").jsonObject
    val server = EditorServer(has.flag("transform", false), has.flag("adjust", false), has.flag("trim", false), has.flag("othersPhotos", false))
    val tools = EditTools.of(photo, me, server) { answer }
    // The bar is where it is offered.
    val context = ViewerContext(photo.facts(), me, isInLockedFolder = state == "locked", readOnly = state == "readOnly")
    if (ViewerButton.Edit !in viewerBar(context, mayEdit = tools != null)) return JsonArray(emptyList())
    return JsonArray(listOfNotNull("transform".takeIf { tools!!.transforms }, "adjust".takeIf { tools!!.adjust }, "trim".takeIf { tools!!.trim }).map(::JsonPrimitive))
  }

  // Selections

  private val archetypes: Map<String, AssetFacts> by lazy {
    val file = File(System.getProperty("gallery.fixtures.dir"), "actions/appendix-b.json")
    Json.parseToJsonElement(file.readText()).jsonObject.getValue("archetypes").jsonObject.mapValues { (name, it) ->
      val of = it.jsonObject
      val row = name.hashCode().toLong()
      AssetFacts(
        AssetRef(RowKey(0, row), id(name).takeIf { of.text("storage") != "local" }, DeviceKey("external_primary", "1", row).takeIf { of.text("storage") != "remote" }),
        of.text("owner")?.let(::id), visibility = of.text("visibility")?.let { wire -> AssetVisibility.entries.single { it.name.equals(wire, ignoreCase = true) } },
        isTrashed = of.flag("trashed", false), isFavorite = of.flag("favorite", false), stack = id("a stack").takeIf { of.flag("stacked", false) },
      )
    }
  }

  private fun surface(name: String): Surface = when (name) {
    "photos" -> Surface.Photos()
    "videos", "recently_added", "recently_taken" -> Surface.Photos(Surface.Origin.Other)
    "favorites" -> Surface.Favorites
    "archive" -> Surface.Archive
    "album_owner" -> Surface.Album(isOwner = true)
    "device_album" -> Surface.DeviceAlbum
    "trash" -> Surface.Trash
    "locked" -> Surface.Locked
    "space_owner" -> Surface.Space(SpaceRole.Owner)
    "space_unknown_role" -> Surface.Space(null)
    "space_album_unknown_role" -> Surface.SpaceAlbum(null)
    else -> error("no surface $name")
  }

  private fun selection(input: JsonObject): JsonObject {
    val surface = surface(input.text("surface")!!)
    val lacks = setOfNotNull(Capability.Trash.takeIf { !input.flag("trash", true) })
    val context = ActionContext(
      me, Capabilities(Capability.entries.toSet() - lacks, loaded = true), Policy(input.flag("readOnly", false)), UserPreferences(tags = input.flag("tags", true)),
      removableSpaces = input.getValue("spaces").jsonPrimitive.int, deviceDeletion = true,
    )
    val offered = offeredActions(input.getValue("selection").jsonArray.map { archetypes.getValue(it.jsonPrimitive.content) }, surface, context).toMap()
    fun verb(action: AssetAction) = (offered[action] as? Eligibility.Enabled)?.verb
    return JsonObject(
      mapOf(
        "offers" to JsonArray((offered.keys - OWN).map { JsonPrimitive(it.name.replaceFirstChar(Char::lowercaseChar)) }),
        "delete" to when (val verb = verb(AssetAction.Delete)) {
          null -> JsonNull
          ActionVerb.Trash -> JsonPrimitive("trash")
          ActionVerb.DeleteForever -> JsonPrimitive("forever")
          ActionVerb.DeleteFromDevice -> JsonPrimitive("device")
          else -> error("$verb")
        },
        "picker" to JsonPrimitive(
          when (verb(AssetAction.AddTo)) {
            null -> "none"
            ActionVerb.AddToAlbum -> "albums_only"
            // The page gives its own space to the picker as the one to leave out.
            else -> if (surface is Surface.Space) "albums_and_other_spaces" else "albums_and_spaces"
          },
        ),
      ),
    )
  }

  /** The picker, and what only this app has in the list. */
  private val OWN = setOf(AssetAction.AddTo, AssetAction.Rotate, AssetAction.Slideshow)
}
