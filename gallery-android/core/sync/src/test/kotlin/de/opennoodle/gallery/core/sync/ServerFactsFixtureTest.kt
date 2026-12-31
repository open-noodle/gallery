package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.core.rest.editor.EditorServer
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/** One test per server of `fixtures/server_facts`: its kind, what it can do, the editor's tools and what the sync asks it for. */
@RunWith(Parameterized::class)
class ServerFactsFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = ServerFactsRunner.check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Fixtures.load(File(System.getProperty("gallery.fixtures"), "server_facts")).flatMap { it.cases.orEmpty() }
  }
}

/** The formats are `fixtures/README.md`'s, "Server facts". */
private object ServerFactsRunner : SuiteRunner {
  override val suite = "server_facts"
  override val functions = setOf("kind", "capabilities", "editor", "requestTypes")

  /** As `GET /server/version` says it. */
  private fun version(server: JsonObject): JsonObject? = server.getValue("version").jsonPrimitive.contentOrNull?.let(ServerVersion::parse)?.let { version ->
    buildJsonObject {
      put("major", version.major)
      put("minor", version.minor)
      put("patch", version.patch)
      put("prerelease", version.prerelease)
      server["featureLevel"]?.let { put("featureLevel", it) }
    }
  }

  override fun run(fn: String, input: JsonObject): JsonElement {
    val server = input.getValue("server").jsonObject
    val version = version(server)
    val features = server.getValue("features").takeIf { it !is JsonNull }?.jsonObject
    val facts = ServerFacts(
      version?.let { ApiCaller.json.decodeFromJsonElement(ServerVersion.serializer(), it) },
      features?.let { ApiCaller.json.decodeFromJsonElement(ServerFeatures.serializer(), it) },
    )
    return when (fn) {
      "kind" -> buildJsonObject { put("kind", facts.kind.name.lowercase()) }
      "capabilities" -> buildJsonObject {
        val can = facts.capabilities()
        put("loaded", can.loaded)
        // In the fixture's order, and what it does not name after that.
        val named = ORDER + Capability.entries.map { it.wire }.filter { it !in ORDER }
        put("has", texts(named.filter { name -> Capability.entries.any { it.wire == name && it in can } }))
      }
      "editor" -> EditorServer.of(facts).let {
        buildJsonObject {
          put("transform", it.transforms)
          put("adjust", it.adjust)
          put("trim", it.trim)
          put("othersPhotos", it.othersPhotos)
        }
      }
      else -> buildJsonObject { put("types", version?.let { SyncServer.facts(it, features) }?.let { asked -> texts(requestTypes(asked).map { it.name }) } ?: JsonNull) }
    }
  }

  private val Capability.wire get() = name.replaceFirstChar(Char::lowercaseChar)

  private fun texts(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

  private val ORDER = listOf(
    "memories", "trash", "map", "smartSearch", "declaredSyncTypes", "viewerFavorites", "albumEditors", "lockedFolder", "sharedSpaces", "spaceAlbums",
    "spaceAlbumFolders", "spaceAlbumHiding", "spaceLinks", "dataSaverVideo", "spatialScene", "assetEdits", "albumPinning",
  )
}
