package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.ZoneId

/**
 * One test per case of the widgets' shared fixtures (`fixtures/widgets`, formats in `fixtures/README.md`, "Widgets"): source
 * identities, what may be shown, the shelf as a widget reads it, and the plans it makes. iOS replays the same in `WidgetFixtureTests`.
 */
@RunWith(Parameterized::class)
class WidgetFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() {
    // No case is tagged today; a tag is never skipped silently.
    check(case.tags.isEmpty()) { "'${case.id}' is tagged ${case.tags}, which this runner does not handle" }
    WidgetFixtureRunners.of(case.suite).check(case)
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> {
      val dir = File(requireNotNull(System.getProperty("gallery.fixtures.dir")) { "gallery.fixtures.dir is not set" })
      val files = Fixtures.load(dir).filter { it.suite in WidgetFixtureRunners.suites }
      check(files.map { it.suite }.toSet() == WidgetFixtureRunners.suites) { "a widgets suite has no file under $dir" }
      return files.flatMap { it.cases.orEmpty() }
    }
  }
}

/** Maps the steps of the four widgets suites onto the Kotlin code. */
object WidgetFixtureRunners {
  val suites = setOf(
    "widgets_identities", "widgets_rules", "widgets_shelf", "widgets_plans", "widgets_frame", "widgets_memories", "widgets_pulse", "widgets_backup", "widgets_mosaic",
    "widgets_person", "widgets_birthdays", "widgets_quick", "widgets_cleanup",
  )

  fun of(suite: String): SuiteRunner = when (suite) {
    "widgets_identities" -> runner(suite, "identity", "entity", "stateKey")
    "widgets_rules" -> runner(suite, "allows")
    "widgets_shelf" -> runner(suite, "read", "link")
    "widgets_plans" -> runner(suite, "plan")
    "widgets_frame" -> runner(suite, "frame", "step")
    "widgets_memories" -> runner(suite, "memories")
    "widgets_pulse" -> runner(suite, "pulse")
    "widgets_backup" -> runner(suite, "backup")
    "widgets_mosaic" -> runner(suite, "mosaic")
    "widgets_person" -> runner(suite, "person")
    "widgets_birthdays" -> runner(suite, "birthdays")
    "widgets_quick" -> runner(suite, "quick", "shortcuts")
    "widgets_cleanup" -> runner(suite, "cleanup")
    else -> error("no runner for $suite")
  }

  private fun runner(name: String, vararg fns: String) = object : SuiteRunner {
    override val suite = name
    override val functions = fns.toSet()
    override fun run(fn: String, input: JsonObject): JsonElement = WidgetFixtureRunners.run(fn, input)
  }

  fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "identity" -> source(WidgetSource.of(input.text("text")))
    "entity" -> WidgetSource.entity(input.text("id")).let { found ->
      buildJsonObject {
        put("kind", kind(found))
        put("identity", identity(found))
      }
    }
    "stateKey" -> buildJsonObject { put("key", WidgetStateKey(input.text("kind"), input.text("identity"), input.text("family")).text) }
    "allows" -> {
      val source = WidgetSource.of(input.text("source"))
      check(source.hasPhotoSet) { "${input.text("source")} has no photo set" }
      val allowed = input.getValue("photos").jsonArray.map { it.jsonObject }.filter { photo ->
        val visibility = (photo["visibility"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { name ->
          AssetVisibility.entries.single { it.name.lowercase() == name }
        }
        ShelfRules.allows(
          ShelfCandidate(
            RemoteId(1, 1), photo.flag("isImage"), visibility, photo.flag("isTrashed"), photo.flag("isOwn"), photo.flag("isFavorite"),
          ),
          source,
        )
      }
      buildJsonObject { put("allowed", JsonArray(allowed.map { it.getValue("name") })) }
    }
    "read" -> shelf(contents(input))
    "link" -> buildJsonObject {
      val memory = (input["memory"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { RemoteId.parse(it)!! }
      put("link", ShelfWriter.linkOf(WidgetSource.of(input.text("set")), RemoteId.parse(input.text("photo"))!!, memory))
    }
    "plan" -> {
      val state = input.getValue("state").jsonObject
      val widget = WidgetState(state.getValue("seed").jsonPrimitive.long, state.getValue("start").jsonPrimitive.long, state.getValue("offset").jsonPrimitive.int)
      val now = input.getValue("now").jsonPrimitive.long
      val plan = if (input.text("kind") == "memories") {
        WidgetPlanner.memories(contents(input), now, widget)
      } else {
        val choice = (input["choice"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(WidgetSource::entity)
        WidgetPlanner.random(choice, (input["showName"] as? JsonPrimitive)?.boolean ?: false, contents(input), now, widget)
      }
      plan(plan)
    }
    "frame" -> {
      val choice = (input["choice"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(WidgetSource::entity)
      val showName = (input["showName"] as? JsonPrimitive)?.boolean ?: false
      val caption = WidgetSettings(showName = showName, caption = (input["caption"] as? JsonPrimitive)?.content?.let(::caption)).shownCaption
      plan(WidgetPlanner.frame(choice, caption, input.text("family"), contents(input), input.getValue("now").jsonPrimitive.long, state(input)), frame = true)
    }
    "memories" -> plan(WidgetPlanner.memories(contents(input), input.getValue("now").jsonPrimitive.long, state(input), input.text("family")), frame = true)
    "pulse" -> {
      val source = (input["choice"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(WidgetSource::of) ?: WidgetSource.Spaces
      pulse(PulsePlanner.plan(source, contents(input), input.text("family"), input.getValue("now").jsonPrimitive.long))
    }
    "mosaic" -> {
      val source = (input["choice"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(WidgetSource::of)
      mosaic(MosaicPlanner.plan(source, contents(input), input.text("family"), input.getValue("now").jsonPrimitive.long))
    }
    "person" -> {
      val source = (input["choice"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(WidgetSource::of)
      person(PersonPlanner.plan(source, contents(input), input.text("family"), input.getValue("now").jsonPrimitive.long, ZoneId.of(input.text("zone"))))
    }
    "birthdays" -> {
      val source = (input["choice"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(WidgetSource::of)
      birthdays(BirthdaysPlanner.plan(source, contents(input), input.text("family"), input.getValue("now").jsonPrimitive.long, ZoneId.of(input.text("zone"))))
    }
    "quick" -> QuickPlanner.plan(input.text("family")).let { plan ->
      buildJsonObject {
        plan.field?.let { field ->
          put(
            "field",
            buildJsonObject {
              put("title", text(field.title))
              put("link", field.link)
            },
          )
        }
        put(
          "tiles",
          JsonArray(
            plan.tiles.map { tile ->
              buildJsonObject {
                put("id", tile.id)
                put("title", text(tile.title))
                put("link", tile.link)
              }
            },
          ),
        )
      }
    }
    "shortcuts" -> buildJsonObject {
      put(
        "items",
        JsonArray(
          QuickPlanner.shortcuts(contents(input)).map { item ->
            buildJsonObject {
              put("type", item.type)
              put("title", text(item.title))
              maybe("subtitle", item.subtitle)
              put("link", item.link)
            }
          },
        ),
      )
    }
    "cleanup" -> cleanup(CleanupPlanner.plan(contents(input), input.text("family"), input.getValue("now").jsonPrimitive.long))
    "backup" -> {
      val progress = (input["progress"] as? JsonObject)?.let { file ->
        BackupProgress(file.getValue("accepted").jsonArray.map { it.jsonPrimitive.long }, (file["lastAcceptedAt"] as? JsonPrimitive)?.long)
      }
      backup(BackupPlanner.plan(contents(input), input.text("family"), progress))
    }
    "step" -> {
      val step = WidgetStep.entries.single { it.name.lowercase() == input.text("step") }
      val moved = state(input).stepped(step, input.getValue("seed").jsonPrimitive.long)
      buildJsonObject {
        put(
          "state",
          buildJsonObject {
            put("seed", moved.seed)
            put("start", moved.start)
            put("offset", moved.offset)
          },
        )
      }
    }
    else -> error("no function $fn")
  }

  private fun state(input: JsonObject): WidgetState {
    val state = input.getValue("state").jsonObject
    return WidgetState(state.getValue("seed").jsonPrimitive.long, state.getValue("start").jsonPrimitive.long, state.getValue("offset").jsonPrimitive.int)
  }

  private fun caption(name: String) = when (name) {
    "off" -> Caption.Off
    "placeAndDate" -> Caption.Place
    "collectionName" -> Caption.Name
    else -> error("no caption $name")
  }

  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

  private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean

  /** The shelf file of the input: `shelf` or `file` as JSON, `text` as it is, or none. */
  private fun contents(input: JsonObject): ShelfContents {
    val file = (input["shelf"] ?: input["file"])?.takeIf { it !is JsonNull }
    return ShelfFile.read(file?.toString() ?: (input["text"] as? JsonPrimitive)?.content)
  }

  fun kind(source: WidgetSource): String = when (source) {
    WidgetSource.All -> "all"
    WidgetSource.Favorites -> "favorites"
    WidgetSource.Memories -> "memories"
    is WidgetSource.Album -> "album"
    is WidgetSource.Space -> "space"
    WidgetSource.Spaces -> "spaces"
    is WidgetSource.Person -> "person"
    is WidgetSource.SpacePerson -> "spacePerson"
    is WidgetSource.Birthdays -> "birthdays"
    WidgetSource.Backup -> "backup"
    WidgetSource.Cleanup -> "cleanup"
    WidgetSource.Feed -> "feed"
    is WidgetSource.Place -> "place"
    is WidgetSource.Unknown -> "unknown"
  }

  /** An unknown source has no identity: null. */
  private fun identity(source: WidgetSource): String? = if (source is WidgetSource.Unknown) null else source.identity

  private fun source(source: WidgetSource) = buildJsonObject {
    put("kind", kind(source))
    put("identity", identity(source))
    put("photoSet", source.hasPhotoSet)
  }

  private fun JsonObjectBuilder.maybe(key: String, value: String?) = value?.let { put(key, it) }
  private fun JsonObjectBuilder.maybe(key: String, value: Number?) = value?.let { put(key, it) }
  private fun JsonObjectBuilder.maybe(key: String, value: Boolean?) = value?.let { put(key, it) }

  private fun shelf(contents: ShelfContents): JsonObject = when (contents) {
    ShelfContents.SignedOut -> buildJsonObject { put("state", "signedOut") }
    ShelfContents.Waiting -> buildJsonObject { put("state", "waiting") }
    is ShelfContents.Ready -> buildJsonObject {
      val shelf = contents.shelf
      put("state", "ready")
      put("sets", JsonObject(shelf.sets.mapValues { (_, set) -> JsonArray(set.photos.map { JsonPrimitive("${it.id}") }) }))
      put("incomplete", JsonArray(shelf.sets.filterValues { it.isIncomplete }.keys.sorted().map(::JsonPrimitive)))
      put("photos", JsonObject(shelf.sets.values.flatMap { it.photos }.associate { "${it.id}" to photo(it) }))
      put("collections", JsonArray(shelf.collections.map { JsonArray(listOf(it.identity, it.name, it.family).map(::JsonPrimitive)) }))
      put("facts", JsonObject(shelf.facts.mapValues { facts(it.value) }))
      maybe("account", shelf.account)
      shelf.backup?.let { backup ->
        put(
          "backup",
          buildJsonObject {
            put("total", backup.total)
            put("done", backup.done)
            put("waiting", backup.waiting)
            put("state", backup.stateName)
            maybe("reason", backup.reason)
            maybe("lastUploadAt", backup.lastUploadAt)
          },
        )
      }
    }
  }

  private fun photo(photo: ShelfPhoto) = buildJsonObject {
    put("file", photo.file)
    put("link", photo.link)
    maybe("caption", photo.caption)
    maybe("takenAt", photo.takenAt)
    maybe("place", photo.place)
    maybe("ownerName", photo.ownerName)
    photo.memory?.let { memory ->
      put(
        "memory",
        buildJsonObject {
          put("id", "${memory.id}")
          put("title", memory.title)
          maybe("yearsAgo", memory.yearsAgo)
          maybe("count", memory.count)
        },
      )
    }
  }

  private fun facts(facts: ShelfFacts) = buildJsonObject {
    maybe("name", facts.name)
    maybe("color", facts.color)
    maybe("count", facts.count)
    maybe("cover", facts.cover?.id?.toString())
    maybe("newCount", facts.newCount)
    facts.lastContributor?.let { who ->
      put(
        "lastContributor",
        buildJsonObject {
          put("id", "${who.id}")
          put("name", who.name)
          maybe("color", who.color)
        },
      )
    }
    maybe("lastActivityAt", facts.lastActivityAt)
    facts.recent?.let { recent -> put("recent", JsonArray(recent.map { JsonPrimitive("${it.id}") })) }
    facts.newest?.let { newest -> put("newest", JsonArray(newest.map { JsonPrimitive("${it.id}") })) }
    maybe("neverOpened", facts.neverOpened)
    maybe("birthDate", facts.birthDate)
    maybe("addedThisWeek", facts.addedThisWeek)
    maybe("face", facts.face)
  }

  /** A string key's name, as the shared fixtures write it: [de.opennoodle.gallery.ui.design.strings.S] by its getters. */
  private val names: Map<Int, String> by lazy {
    S::class.java.declaredMethods.filter { it.name.startsWith("get") && it.parameterCount == 0 && it.returnType == Int::class.javaPrimitiveType }
      .associate { (it.invoke(S) as Int) to it.name.removePrefix("get").substringBefore("-").replaceFirstChar(Char::lowercase) }
  }

  private fun text(text: WidgetText): JsonObject = buildJsonObject {
    text.said?.let { put("said", it) }
    text.key?.let { key ->
      put("key", names.getValue(keyIndex(key)))
      if (text.args.isNotEmpty()) {
        put(
          "args",
          JsonObject(
            text.args.mapValues { (_, value) ->
              when (value) {
                is Number -> JsonPrimitive(value)
                is WidgetTime -> buildJsonObject { put("at", value.at) }
                is WidgetDay -> buildJsonObject { put("day", value.at) }
                is WidgetWeekday -> buildJsonObject { put("weekday", value.at) }
                is WidgetDate -> buildJsonObject { put("date", value.at) }
                is WidgetBytes -> buildJsonObject { put("bytes", value.bytes) }
                else -> JsonPrimitive("$value")
              }
            },
          ),
        )
      }
    }
  }

  private fun keyIndex(key: StringKey): Int = StringKey::class.java.getDeclaredMethod("unbox-impl").invoke(key) as Int

  private fun JsonObjectBuilder.maybe(key: String, value: WidgetText?) = value?.let { put(key, text(it)) }

  private fun reload(reload: PlanReload) = when (reload) {
    PlanReload.AtEnd -> "atEnd"
    PlanReload.Never -> "never"
    is PlanReload.After -> "after ${reload.at}"
  }

  private fun cleanup(plan: CleanupPlan) = buildJsonObject {
    plan.message?.let { put("message", it.key) }
    plan.link?.let { put("link", it) }
    plan.wish?.let { put("wish", it.identity) }
    maybe("bytes", plan.bytes)
    put("reload", reload(plan.reload))
    maybe("title", plan.title)
    maybe("action", plan.action)
    if (plan.empty) put("empty", true)
    maybe("stale", plan.stale)
    if (plan.rows.isNotEmpty()) {
      put(
        "rows",
        JsonArray(
          plan.rows.map { row ->
            buildJsonObject {
              put("queue", row.queue)
              put("name", text(row.name))
              put("count", row.count)
              put("bytes", row.bytes)
              put("link", row.link)
              maybe("countText", row.countText)
              maybe("picture", row.picture)
            }
          },
        ),
      )
    }
  }

  private fun pulse(plan: PulsePlan) = buildJsonObject {
    plan.message?.let { put("message", it.key) }
    plan.space?.let { card ->
      put(
        "space",
        buildJsonObject {
          put("id", "${card.id}")
          put("name", card.name)
          put("link", card.link)
          maybe("color", card.color)
          maybe("count", card.count)
          maybe("caption", card.caption)
          card.contributor?.let { who ->
            put(
              "contributor",
              buildJsonObject {
                put("id", "${who.id}")
                put("name", who.name)
                maybe("color", who.color)
              },
            )
          }
          maybe("cover", card.cover?.id?.toString())
          maybe("detail", card.detail)
          if (card.photos.isNotEmpty()) put("photos", JsonArray(card.photos.map { JsonPrimitive("${it.id}") }))
          maybe("more", card.more)
          maybe("row", card.row)
          maybe("inline", card.inline)
        },
      )
    }
    plan.title?.let { title ->
      put("title", text(title))
      maybe("subtitle", plan.subtitle)
      put(
        "rows",
        JsonArray(
          plan.rows.map { row ->
            buildJsonObject {
              put("id", "${row.id}")
              put("name", row.name)
              put("link", row.link)
              maybe("cover", row.cover?.id?.toString())
              maybe("color", row.color)
              maybe("count", row.count)
              maybe("text", row.text)
            }
          },
        ),
      )
    }
    maybe("link", plan.link)
    put("reload", reload(plan.reload))
    maybe("wish", plan.wish?.identity)
    plan.relevance?.let { put("relevance", it) }
  }

  private fun mosaic(plan: MosaicPlan) = buildJsonObject {
    plan.message?.let { put("message", it.key) }
    maybe("name", plan.name)
    maybe("family", plan.family)
    maybe("color", plan.color)
    maybe("count", plan.count)
    maybe("countText", plan.countText)
    maybe("detail", plan.detail)
    if (plan.message == null) {
      put(
        "cells",
        JsonArray(
          plan.cells.map { cell ->
            buildJsonObject {
              put("photo", "${cell.photo.id}")
              maybe("link", cell.link)
            }
          },
        ),
      )
    }
    maybe("link", plan.link)
    put("reload", reload(plan.reload))
    maybe("wish", plan.wish?.identity)
  }

  private fun person(plan: PersonPlan) = buildJsonObject {
    plan.message?.let { put("message", it.key) }
    maybe("name", plan.name)
    maybe("link", plan.link)
    maybe("face", plan.face)
    maybe("backdrop", plan.backdrop?.id?.toString())
    plan.photos?.let { photos -> put("photos", JsonArray(photos.map { JsonPrimitive("${it.id}") })) }
    maybe("countText", plan.countText)
    maybe("newText", plan.newText)
    plan.birthday?.let { birthday ->
      put(
        "birthday",
        buildJsonObject {
          maybe("title", birthday.title)
          maybe("when", birthday.whenText)
          maybe("line", birthday.line)
        },
      )
    }
    maybe("next", plan.next)
    put("reload", reload(plan.reload))
    maybe("wish", plan.wish?.identity)
  }

  private fun birthdays(plan: BirthdaysPlan) = buildJsonObject {
    plan.message?.let { put("message", it.key) }
    maybe("quiet", plan.quiet)
    maybe("header", plan.header)
    maybe("title", plan.title)
    maybe("subtitle", plan.subtitle)
    maybe("detail", plan.detail)
    maybe("today", plan.today)
    if (plan.rows.isNotEmpty()) {
      put(
        "rows",
        JsonArray(
          plan.rows.map { row ->
            buildJsonObject {
              put("identity", row.identity)
              put("name", row.name)
              put("title", text(row.title))
              put("day", row.day)
              maybe("when", row.whenText)
              maybe("face", row.face)
              maybe("spaceName", row.spaceName)
              if (row.isPet) put("isPet", true)
              put("link", row.link)
            }
          },
        ),
      )
    }
    maybe("more", plan.more)
    maybe("inline", plan.inline)
    maybe("link", plan.link)
    maybe("next", plan.next)
    put("reload", reload(plan.reload))
    maybe("wish", plan.wish?.identity)
    plan.relevance?.let { put("relevance", it) }
  }

  private fun backup(plan: BackupPlan) = buildJsonObject {
    val message = plan.message
    if (message != null) {
      put("message", message.key)
    } else {
      put("state", plan.state)
      put("total", plan.total)
      put("done", plan.done)
      put("waiting", plan.waiting)
      maybe("time", plan.time)
      put("alert", plan.alert)
      maybe("percent", plan.percent)
      maybe("label", plan.label)
      maybe("title", plan.title)
      maybe("detail", plan.detail)
      maybe("action", plan.action)
      maybe("inline", plan.inline)
    }
    maybe("link", plan.link)
    put("reload", reload(plan.reload))
  }

  /** [frame]: with what a photo frame adds to each entry. */
  private fun plan(plan: WidgetPlan, frame: Boolean = false) = buildJsonObject {
    put(
      "entries",
      JsonArray(
        plan.entries.map { entry ->
          buildJsonObject {
            put("at", entry.at)
            maybe("photo", entry.photo?.id?.toString())
            maybe("link", entry.photo?.link)
            maybe("caption", entry.caption)
            maybe("message", entry.message?.key)
            if (frame) {
              maybe("captionDate", entry.captionDate)
              maybe("from", entry.from)
              entry.badge?.let { badge ->
                put(
                  "badge",
                  buildJsonObject {
                    put("kind", badge.kind)
                    maybe("name", badge.name)
                    maybe("color", badge.color)
                  },
                )
              }
              put("controls", entry.controls)
              entry.photo?.memory?.let { memory ->
                put(
                  "memory",
                  buildJsonObject {
                    put("id", "${memory.id}")
                    put("title", memory.title)
                    maybe("yearsAgo", memory.yearsAgo)
                    maybe("count", memory.count)
                    maybe("yearsAgoText", memory.yearsAgoText)
                    maybe("countText", memory.countText)
                  },
                )
              }
              if (entry.rows.isNotEmpty()) put("rows", JsonArray(entry.rows.map { JsonPrimitive("${it.id}") }))
              entry.relevance?.let { put("relevance", it) }
            }
          }
        },
      ),
    )
    put(
      "reload",
      when (val reload = plan.reload) {
        PlanReload.AtEnd -> "atEnd"
        PlanReload.Never -> "never"
        is PlanReload.After -> "after ${reload.at}"
      },
    )
    maybe("wish", plan.wish?.identity)
  }
}
