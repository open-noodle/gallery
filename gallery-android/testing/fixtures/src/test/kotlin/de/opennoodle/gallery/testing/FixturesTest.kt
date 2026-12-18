package de.opennoodle.gallery.testing

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FixturesTest {
  @get:Rule val folder = TemporaryFolder()

  private fun write(path: String, text: String) {
    val file = folder.root.resolve(path)
    file.parentFile.mkdirs()
    file.writeText(text)
  }

  private val echo = object : SuiteRunner {
    override val suite = "echo"
    override val functions = setOf("echo")
    override fun run(fn: String, input: JsonObject): JsonElement = input.getValue("say")
  }

  private fun suiteFile(suite: String = "echo", cases: String, extra: String = "") =
    """{"format":1,"suite":"$suite"$extra,"cases":[$cases]}"""

  private fun case(id: String, input: String = """{"say":"hi"}""", expected: String = "\"hi\"", tags: String = "", fn: String = "echo") =
    """{"id":"$id","tags":[$tags],"steps":[{"fn":"$fn","input":$input,"expected":$expected}]}"""

  @Test
  fun `a file loads into named cases with their steps and tags`() {
    write("echo/a.json", suiteFile(cases = case("one", tags = "\"fork\"") + "," + case("two")))
    val files = Fixtures.load(folder.root)
    assertEquals(listOf("echo/a.json"), files.map { it.path })
    val cases = files.single().cases!!
    assertEquals(listOf("one", "two"), cases.map { it.id })
    assertEquals(setOf("fork"), cases[0].tags)
    assertEquals("echo", cases[0].steps.single().fn)
    assertEquals(JsonPrimitive("hi"), cases[0].steps.single().expected)
  }

  @Test
  fun `a dataset reference is replaced wherever it stands in an input`() {
    write(
      "echo/a.json",
      suiteFile(
        cases = case("one", input = """{"say":{"dataset":"rows"},"deep":[{"x":{"dataset":"rows"}}]}"""),
        extra = ""","datasets":{"rows":[1,2]}""",
      ),
    )
    val input = Fixtures.load(folder.root).single().cases!!.single().steps.single().input
    assertEquals("[1,2]", input.getValue("say").toString())
    assertEquals("""[{"x":[1,2]}]""", input.getValue("deep").toString())
  }

  @Test
  fun `a dataset that does not exist fails the load and names it`() {
    write("echo/a.json", suiteFile(cases = case("one", input = """{"say":{"dataset":"nope"}}""")))
    val e = assertThrows(AssertionError::class.java) { Fixtures.load(folder.root) }
    assertTrue(e.message, "nope" in e.message!! && "echo/a.json" in e.message!!)
  }

  @Test
  fun `a format this loader does not know fails the load`() {
    write("echo/a.json", """{"format":2,"suite":"echo","cases":[]}""")
    assertThrows(AssertionError::class.java) { Fixtures.load(folder.root) }
  }

  @Test
  fun `two cases with one id fail the load, because a ledger key names one case`() {
    write("echo/a.json", suiteFile(cases = case("same") + "," + case("same")))
    val e = assertThrows(AssertionError::class.java) { Fixtures.load(folder.root) }
    assertTrue(e.message, "same" in e.message!!)
  }

  @Test
  fun `a file without cases (a sync scenario) loads as a file with no cases`() {
    write("sync/s/scenario.json", """{"format":1,"suite":"sync","syncs":[]}""")
    val file = Fixtures.load(folder.root).single()
    assertEquals("sync", file.suite)
    assertEquals(null, file.cases)
  }

  @Test
  fun `a clean tree has no coverage problems`() {
    write("echo/a.json", suiteFile(cases = case("one")))
    write("later/b.json", suiteFile(suite = "later", cases = case("x")))
    assertEquals(emptyList<String>(), Coverage.problems(Fixtures.load(folder.root), listOf(echo), mapOf("later" to "slice 9")))
  }

  @Test
  fun `a suite no runner consumes and nobody listed as pending is a problem`() {
    write("echo/a.json", suiteFile(cases = case("one")))
    write("orphan/a.json", suiteFile(suite = "orphan", cases = case("x")))
    val found = Coverage.problems(Fixtures.load(folder.root), listOf(echo), emptyMap())
    assertEquals(1, found.size)
    assertTrue(found.single(), "orphan" in found.single() && "orphan/a.json" in found.single())
  }

  @Test
  fun `a step whose function the runner lacks is a problem that names the case`() {
    write("echo/a.json", suiteFile(cases = case("ok") + "," + case("new one", fn = "shout")))
    val found = Coverage.problems(Fixtures.load(folder.root), listOf(echo), emptyMap())
    assertEquals(1, found.size)
    assertTrue(found.single(), "new one" in found.single() && "shout" in found.single())
  }

  @Test
  fun `a tag the runner does not handle is a problem instead of a silent skip`() {
    write("echo/a.json", suiteFile(cases = case("one", tags = "\"flutter-only\"")))
    val found = Coverage.problems(Fixtures.load(folder.root), listOf(echo), emptyMap())
    assertEquals(1, found.size)
    assertTrue(found.single(), "flutter-only" in found.single())
  }

  @Test
  fun `a consumed suite whose file has no cases is a problem`() {
    write("echo/a.json", """{"format":1,"suite":"echo","syncs":[]}""")
    assertEquals(1, Coverage.problems(Fixtures.load(folder.root), listOf(echo), emptyMap()).size)
  }

  @Test
  fun `a pending suite that now has a runner, or has no file, is a stale entry`() {
    write("echo/a.json", suiteFile(cases = case("one")))
    val stale = Coverage.problems(Fixtures.load(folder.root), listOf(echo), mapOf("echo" to "slice 4", "gone" to "slice 9"))
    assertEquals(2, stale.size)
    assertTrue(stale.toString(), stale.any { "echo" in it } && stale.any { "gone" in it })
  }

  @Test
  fun `a runner whose suite has no file is a problem`() {
    assertEquals(1, Coverage.problems(Fixtures.load(folder.root), listOf(echo), emptyMap()).size)
  }

  @Test
  fun `a matching case passes and a differing step fails with its position, function and both values`() {
    write("echo/a.json", suiteFile(cases = case("good") + "," + case("bad", expected = "\"bye\"")))
    val (good, bad) = Fixtures.load(folder.root).single().cases!!
    echo.check(good)
    val e = assertThrows(AssertionError::class.java) { echo.check(bad) }
    val message = e.message!!
    assertTrue(message, "bad" in message && "step 0" in message && "echo" in message && "bye" in message && "hi" in message)
  }

  @Test
  fun `object key order never matters when results are compared`() {
    val runner = object : SuiteRunner {
      override val suite = "echo"
      override val functions = setOf("echo")
      override fun run(fn: String, input: JsonObject): JsonElement = buildJsonObject { put("b", 2); put("a", 1) }
    }
    write("echo/a.json", suiteFile(cases = case("k", expected = """{"a":1,"b":2}""")))
    runner.check(Fixtures.load(folder.root).single().cases!!.single())
  }

  @Test
  fun `checking a case for a function the runner lacks fails`() {
    write("echo/a.json", suiteFile(cases = case("x", fn = "shout")))
    assertThrows(AssertionError::class.java) { echo.check(Fixtures.load(folder.root).single().cases!!.single()) }
  }
}
