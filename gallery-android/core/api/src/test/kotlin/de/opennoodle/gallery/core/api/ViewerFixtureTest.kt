package de.opennoodle.gallery.core.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The whole truth table of the Flutter app's viewer menu: every combination of everything it reads. */
class ViewerFixtureTest {
  private val root = Json.parseToJsonElement(File(System.getProperty("gallery.fixtures"), "actions/viewer-eligibility.json").readText()).jsonObject

  private fun action(wire: String): ViewerAction = when (wire) {
    "moveToLockFolder" -> ViewerAction.MoveToLockedFolder
    "removeFromLockFolder" -> ViewerAction.RemoveFromLockedFolder
    "restoreTrash" -> ViewerAction.RestoreFromTrash
    "deleteLocal" -> ViewerAction.RemoveDeviceCopy
    "advancedInfo" -> ViewerAction.Troubleshoot
    else -> ViewerAction.entries.single { it.name.equals(wire, ignoreCase = true) }
  }

  private fun context(of: Map<String, String>): ViewerContext {
    fun flag(name: String) = of.getValue(name).toBooleanStrict()
    return ViewerContext(
      asset = when (of.getValue("asset")) {
        "remote_only" -> photo("a")
        "remote_with_device_copy" -> photo("a", onDevice = true)
        "device_with_server_copy" -> photo("a", onDevice = true, owner = null)
        "device_only" -> photo("a", onServer = false)
        else -> error("$of")
      },
      viewer = ME,
      origin = when (of.getValue("timelineOrigin")) {
        "main" -> ViewerOrigin.Main
        "deepLink" -> ViewerOrigin.DeepLink
        "trash" -> ViewerOrigin.Trash
        "lockedFolder" -> ViewerOrigin.Locked
        "archive" -> ViewerOrigin.Archive
        "localAlbum" -> ViewerOrigin.DeviceAlbum
        "remoteAlbum" -> ViewerOrigin.Other
        else -> error("$of")
      },
      album = when (of.getValue("album")) {
        "none" -> null
        "plain" -> ViewedAlbum(hasActivity = false, isShared = false)
        "shared_without_activity" -> ViewedAlbum(hasActivity = false, isShared = true)
        "activity_not_shared" -> ViewedAlbum(hasActivity = true, isShared = false)
        "shared_with_activity" -> ViewedAlbum(hasActivity = true, isShared = true)
        else -> error("$of")
      },
      isCasting = flag("isCasting"),
      troubleshooting = flag("advancedTroubleshooting"),
      deviceDeletion = true,
      isOfSelection = of.getValue("selectedCount") != "1",
      isInLockedFolder = flag("isInLockedView"),
      isArchived = flag("isArchived"),
      isStacked = flag("isStacked"),
      isOwner = flag("isOwner"),
    )
  }

  @Test
  fun `every combination`() {
    val inputs = root.getValue("inputs").jsonArray.map { it.jsonObject }
      .map { it.getValue("name").jsonPrimitive.content to it.getValue("values").jsonArray.map { value -> value.jsonPrimitive.content } }
    val buttons = root.getValue("buttons").jsonArray.map { action(it.jsonPrimitive.content) }
    // What only Gallery offers is not Flutter's.
    assertEquals("the menu's order", ViewerAction.entries - ViewerAction.SetSpaceCover - ViewerAction.SetPersonPicture - ViewerAction.PutOnTop - ViewerAction.AddTo, buttons)
    val masks = root.getValue("masks").jsonArray.map { it.jsonPrimitive.int }
    assertEquals(17_920, masks.size)
    assertEquals(masks.size, inputs.fold(1) { count, (_, values) -> count * values.size })
    for ((i, mask) in masks.withIndex()) {
      var rest = i
      val combination = inputs.asReversed().associate { (name, values) -> (name to values[rest % values.size]).also { rest /= values.size } }
      val context = context(combination)
      val shown = buttons.withIndex().sumOf { (bit, action) -> if (isShown(action, context)) 1 shl bit else 0 }
      if (shown != mask) {
        fun names(of: Int) = buttons.filterIndexed { bit, _ -> of and (1 shl bit) != 0 }
        assertEquals("$combination", names(mask), names(shown))
      }
    }
  }
}
