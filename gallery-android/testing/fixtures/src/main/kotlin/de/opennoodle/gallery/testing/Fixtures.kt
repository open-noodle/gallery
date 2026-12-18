package de.opennoodle.gallery.testing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** One call of one function: `input` in, `expected` out (fixtures/README.md, "Case format"). */
data class FixtureStep(val fn: String, val input: JsonObject, val expected: JsonElement)

data class FixtureCase(val suite: String, val file: String, val id: String, val tags: Set<String>, val steps: List<FixtureStep>) {
  /** The name a test run shows: the ledger key of the Dart test, or the `[fixture-only]` id. */
  override fun toString() = id
}

/** [cases] is null for a file that is not a case list (a sync scenario, the action matrix). */
class FixtureFile(val path: String, val suite: String, val cases: List<FixtureCase>?)

/** The Kotlin side of one suite: calls the implementation named by a step's `fn` and returns what it computed. */
interface SuiteRunner {
  val suite: String
  val functions: Set<String>

  /** Tags (`fork`, `flutter-only`, ...) this runner knows how to honour; any other tag is a failure, never a skip. */
  val supportedTags: Set<String> get() = emptySet()

  fun run(fn: String, input: JsonObject): JsonElement
}

object Fixtures {
  private val json = Json

  /** Every `*.json` under [root], in path order, with `{"dataset": name}` references resolved inside step inputs. */
  fun load(root: File): List<FixtureFile> = root.walkTopDown()
    .filter { it.isFile && it.extension == "json" }
    .map { it.relativeTo(root).invariantSeparatorsPath to it }
    .sortedBy { it.first }
    .map { (path, file) -> parse(path, file.readText()) }
    .toList()
    .also { files ->
      val seen = mutableMapOf<Pair<String, String>, String>()
      for (f in files) for (c in f.cases.orEmpty()) {
        val first = seen.putIfAbsent(c.suite to c.id, f.path)
        if (first != null) throw AssertionError("case id '${c.id}' of suite ${c.suite} is in ${f.path} and in $first")
      }
    }

  private fun parse(path: String, text: String): FixtureFile {
    val root = json.parseToJsonElement(text).jsonObject
    val format = root["format"]?.jsonPrimitive?.int
    if (format != 1) throw AssertionError("$path: format $format, this loader reads format 1")
    val suite = root.getValue("suite").jsonPrimitive.content
    val datasets = root["datasets"]?.jsonObject.orEmpty()
    val cases = root["cases"]?.jsonArray?.map { c ->
      val o = c.jsonObject
      FixtureCase(
        suite = suite,
        file = path,
        id = o.getValue("id").jsonPrimitive.content,
        tags = o["tags"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty(),
        steps = o.getValue("steps").jsonArray.map { s ->
          val step = s.jsonObject
          FixtureStep(
            fn = step.getValue("fn").jsonPrimitive.content,
            input = resolve(step.getValue("input"), datasets, path).jsonObject,
            expected = resolve(step["expected"] ?: throw AssertionError("$path: a step of '${o["id"]}' has no expected"), datasets, path),
          )
        },
      )
    }
    return FixtureFile(path, suite, cases)
  }

  private fun resolve(element: JsonElement, datasets: Map<String, JsonElement>, path: String): JsonElement = when (element) {
    is JsonObject -> {
      val name = (element["dataset"] as? JsonPrimitive)?.takeIf { element.size == 1 }?.content
      if (name != null) {
        datasets[name] ?: throw AssertionError("$path: dataset '$name' does not exist")
      } else {
        JsonObject(element.mapValues { resolve(it.value, datasets, path) })
      }
    }
    is JsonArray -> JsonArray(element.map { resolve(it, datasets, path) })
    else -> element
  }
}

object Coverage {
  /**
   * What the fixtures hold that the Kotlin side does not consume. [pending] maps a suite no runner exists for yet to the
   * slice that will add it; an entry nobody needs any more is itself a problem, so the list cannot rot.
   */
  fun problems(files: List<FixtureFile>, runners: Collection<SuiteRunner>, pending: Map<String, String>): List<String> {
    val byName = runners.associateBy { it.suite }
    val problems = mutableListOf<String>()
    for (file in files) {
      val runner = byName[file.suite]
      if (runner == null) {
        if (file.suite !in pending) problems += "${file.path}: no runner consumes suite '${file.suite}' and it is not pending"
        continue
      }
      val cases = file.cases
      if (cases == null) {
        problems += "${file.path}: suite '${file.suite}' has a runner but this file holds no cases"
        continue
      }
      for (case in cases) {
        for (fn in case.steps.map { it.fn }.distinct().filter { it !in runner.functions }) {
          problems += "${file.path}: '${case.id}' calls '$fn', which the ${file.suite} runner does not implement"
        }
        for (tag in case.tags.filter { it !in runner.supportedTags }) {
          problems += "${file.path}: '${case.id}' is tagged '$tag', which the ${file.suite} runner does not handle"
        }
      }
    }
    val present = files.map { it.suite }.toSet()
    for (runner in runners) if (runner.suite !in present) problems += "runner ${runner.suite}: no fixture file has this suite"
    for ((suite, slice) in pending) {
      if (suite in byName) problems += "pending suite '$suite' ($slice) has a runner now: remove it from the pending list"
      if (suite !in present) problems += "pending suite '$suite' ($slice) has no fixture file: remove it from the pending list"
    }
    return problems
  }
}

/** Runs every step of [case] and fails on the first difference, naming the case, the step, the function and both values. */
fun SuiteRunner.check(case: FixtureCase) {
  case.steps.forEachIndexed { index, step ->
    val where = "'${case.id}' step $index ${step.fn} (${case.file})"
    if (step.fn !in functions) throw AssertionError("$where: the $suite runner has no function ${step.fn}")
    val actual = run(step.fn, step.input)
    if (actual != step.expected) {
      throw AssertionError("$where\n  input:    ${step.input}\n  expected: ${step.expected}\n  actual:   $actual")
    }
  }
}
