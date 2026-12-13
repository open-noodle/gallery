package de.opennoodle.gallery.core.rest.folders

import de.opennoodle.gallery.core.api.FolderLists
import de.opennoodle.gallery.core.api.Page
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.rest.id
import de.opennoodle.gallery.core.rest.json
import de.opennoodle.gallery.core.rest.rows
import de.opennoodle.gallery.core.rest.text
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * `view/folder/unique-paths` and `view/folder`, which every server has: stock Immich lists the viewer's own photos, Gallery also those of
 * their spaces. Read again whenever somebody comes to look, since sync says nothing of folders. A path is kept as the server wrote it,
 * because it is asked for again; what is shown of it goes through [de.opennoodle.gallery.core.model.ServerText].
 */
class LiveFolderLists(private val lists: ServerLists, private val transport: (Session) -> HttpTransport) : FolderLists {
  override val paths: ServerList<List<String>> =
    lists.get("folders", setOf(FolderLists.TOPIC), ListSerializer(String.serializer()), eachVisit = true) { session ->
      val answer = transport(session).json("GET", PATHS) as? JsonArray ?: throw AppException(AppError.Unreachable)
      Page(answer.mapNotNull { (it as? JsonPrimitive)?.takeIf { path -> path !is JsonNull && path.isString }?.content }.distinct())
    }

  override fun photos(folder: String): ServerList<List<RemoteId>> =
    lists.get("folder:$folder", setOf(FolderLists.TOPIC), ListSerializer(RemoteId.serializer()), eachVisit = true) { session ->
      // Only timeline photos are in a folder; whatever else an answer holds is not shown, a locked one least of all.
      Page(transport(session).rows(PHOTOS, listOf("path" to folder)).filter { it.text("visibility").let { v -> v == null || v == "timeline" } }.mapNotNull { it.id("id") }.distinct())
    }

  override fun again() = lists.invalidate(FolderLists.TOPIC)

  private companion object {
    val PATHS = listOf("view", "folder", "unique-paths")
    val PHOTOS = listOf("view", "folder")
  }
}
