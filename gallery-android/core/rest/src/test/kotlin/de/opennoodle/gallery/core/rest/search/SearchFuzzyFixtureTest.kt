package de.opennoodle.gallery.core.rest.search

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
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/** One test per case of `fixtures/search_fuzzy`: the iOS build's fuzzy matching and list search tests, named by their id. */
@RunWith(Parameterized::class)
class SearchFuzzyFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = SearchFuzzyRunner.check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("search_fuzzy")
  }
}

/** Every case of [suite] under `gallery.fixtures.dir`; never none. */
internal fun fixtureCases(suite: String): List<FixtureCase> {
  val dir = File(requireNotNull(System.getProperty("gallery.fixtures.dir")) { "gallery.fixtures.dir is not set" })
  return Fixtures.load(dir).filter { it.suite == suite }.flatMap { it.cases.orEmpty() }.also { check(it.isNotEmpty()) { "no case of $suite" } }
}

internal fun JsonElement.text(): String = jsonPrimitive.content

internal fun JsonElement?.textOrNull(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

internal fun strings(list: List<String>) = JsonArray(list.map(::JsonPrimitive))

/** Maps a `search_fuzzy` step onto the Kotlin code; the formats are the fixture's notes and `fixtures/README.md`. */
object SearchFuzzyRunner : SuiteRunner {
  override val suite = "search_fuzzy"
  override val functions = setOf("matches", "ranked", "isSame", "words", "kept", "listQuery", "listPeople", "peopleOf", "listSections")

  private fun tokens(e: JsonElement?) = e?.jsonArray?.map { ListToken(it.jsonArray[0].text(), it.jsonArray[1].text()) }.orEmpty()

  private fun person(e: JsonElement) = e.jsonObject.let { ListPerson(it.getValue("id").text(), it.getValue("name").text(), it.getValue("count").jsonPrimitive.int) }

  private fun query(input: JsonObject) = ListQuery(input["text"]?.text().orEmpty(), tokens(input["tokens"]))

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "matches" -> buildJsonObject { put("matches", Fuzzy.score(input.getValue("name").text(), input.getValue("typed").text()) != null) }
    "ranked" -> buildJsonObject {
      val items = input.getValue("items").jsonArray.map { it.jsonArray[0].text() to it.jsonArray[1].jsonPrimitive.intOrNull }
      put("names", strings(Fuzzy.ranked(items, input.getValue("typed").text(), { it.first }, { it.second }).map { it.first }))
    }
    "isSame" -> buildJsonObject { put("same", Fuzzy.isSame(input.getValue("name").text(), input.getValue("typed").text())) }
    "words" -> buildJsonObject { put("words", strings(Fuzzy.words(input.getValue("text").text()))) }
    "kept" -> buildJsonObject {
      val items = input.getValue("items").jsonArray.mapIndexed { i, names -> i to names.jsonArray.map { it.text() } }
      put("kept", JsonArray(ListMatch.kept(items, input.getValue("typed").text()) { it.second }.map { JsonPrimitive(it.first) }))
    }
    "listQuery" -> {
      var q = query(input)
      val ops = input["ops"]?.jsonArray
      for (op in ops.orEmpty()) {
        val o = op.jsonObject
        o["add"]?.let { q = q.add(person(it)) }
        o["type"]?.let { q = q.copy(text = it.text()) }
        o["remove"]?.let { q = q.remove(it.text()) }
      }
      if (ops != null) {
        buildJsonObject {
          put("text", q.text)
          put("tokens", JsonArray(q.tokens.map { strings(listOf(it.id, it.name)) }))
          put("isEmpty", q.isEmpty)
        }
      } else {
        buildJsonObject {
          put("people", q.people)
          put("words", q.words)
          put("isEmpty", q.isEmpty)
        }
      }
    }
    "listPeople" -> buildJsonObject {
      put("names", strings(ListMatch.people(input.getValue("people").jsonArray.map(::person), query(input)).map { it.name }))
    }
    "peopleOf" -> buildJsonObject {
      val items = input.getValue("items").jsonArray.map { tokens(it) }
      put("people", JsonArray(ListMatch.people(items) { it }.map { buildJsonObject { put("id", it.id); put("name", it.name); put("count", it.count) } }))
    }
    "listSections" -> buildJsonObject {
      val sections = ListMatch.sections(input.getValue("people").jsonArray.map(::person), query(input), input.getValue("counted").text())
      put(
        "sections",
        JsonArray(
          sections.map { s ->
            buildJsonObject {
              put("id", s.id)
              put("title", TypingRender.raw(s.title))
              put(
                "rows",
                JsonArray(s.items.map { buildJsonObject { put("title", TypingRender.title(it.title, TypingWords.Plain)); put("subtitle", TypingRender.raw(it.subtitle)); put("primary", TypingRender.effect(it.primary)) } }),
              )
            }
          },
        ),
      )
    }
    else -> error("no function $fn")
  }
}
