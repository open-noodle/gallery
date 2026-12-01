package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.UserPreferences
import kotlinx.serialization.json.JsonObject

/** As the server stores them; what is not there has the server's default (`user_metadata.model.dart`). */
internal fun readPreferences(text: String): UserPreferences {
  val json = SyncServer.parse(text) ?: JsonObject(emptyMap())
  val default = UserPreferences()
  fun part(name: String) = Payload(json[name] as? JsonObject ?: JsonObject(emptyMap()))
  return UserPreferences(
    folders = part("folders").bool("enabled", default.folders),
    memories = part("memories").bool("enabled", default.memories),
    people = part("people").bool("enabled", default.people),
    minimumFaces = part("people").intOrNull("minimumFaces")?.toInt() ?: default.minimumFaces,
    ratings = part("ratings").bool("enabled", default.ratings),
    sharedLinks = part("sharedLinks").bool("enabled", default.sharedLinks),
    tags = part("tags").bool("enabled", default.tags),
    avatarColor = part("avatar").text("color", default.avatarColor),
  )
}
