package de.opennoodle.gallery.bench.probe

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RunnerTest {
  private val lines = mutableListOf<String>()
  private val calls = mutableListOf<String>()
  private val measured = mutableListOf<String>()
  private var frames = 100
  private var full = false

  private val gauge = object : Gauge {
    override fun begin(counted: Boolean) { measured += if (counted) "counted" else "timed" }
    override suspend fun end() = Sample(
      ms = 1000, ticks = 120, gap = 17f, stalls = emptyList(), gcs = 0, cpu = 1f, dropped = 0,
      frames = FrameLog().apply { repeat(frames) { add(9f, 0f, 0f, 0f, 0f, 0f, 0f) } }.take(),
      drawing = if (measured.last() == "counted") Drawing(frames = 50, objects = 0, bytes = 0, worst = 0) else null,
    )
    override suspend fun memory() = Memory(pssMb = 300, nativeMb = 50, javaMb = 20)
    override fun stop() { calls += "stopped" }
  }

  private fun provider(drawingMeasured: Boolean = true, body: ScenesBuilder.() -> Unit) = object : SceneProvider {
    override val countsDrawing = drawingMeasured
    override val facts = mapOf("cells" to "200000")
    override suspend fun ready() { calls += "ready" }
    override fun state() = "z2"
    override fun scenes() = buildScenes(body)
  }

  private val grid = provider {
    step { calls += "reset" }
    scene("fling days", Kind.GRID) { calls += "fling" }
    wait("screen full", 1000) { full }
    scene("open", Kind.TRANSITION) { calls += "open" }
  }

  private suspend fun run(provider: SceneProvider, only: String = "") {
    Runner(provider, gestures, gauge, Report("r") { lines += it }, clockMs = { clock }, rest = { clock += it }, only = only).run()
  }

  private var clock = 0L
  private val gestures = Gestures({ Area(0f, 0f, 1f, 1f) }, 1f, 1, object : FrameClock {
    override val now get() = clock
    override suspend fun frame() = clock++
  }, {}, {}, {})

  private fun records(type: String): List<JsonObject> =
    lines.filter { it.startsWith(Report.PREFIX) }.map { Json.parseToJsonElement(it.removePrefix(Report.PREFIX)).jsonObject }
      .filter { it.getValue("type").jsonPrimitive.content == type }

  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

  @Test
  fun `two timed passes and one that counts allocations, reset before each`() = runTest {
    run(grid)
    assertEquals(
      listOf("1 fling days", "1 open", "2 fling days", "2 open", "3 fling days", "3 open"),
      records("scene").map { it.text("pass") + " " + it.text("name") },
    )
    assertEquals(listOf(false, false, false, false, true, true), records("scene").map { it.getValue("counted").jsonPrimitive.boolean })
    assertEquals(3, calls.count { it == "reset" })
    assertEquals("ready", calls.first())
    assertEquals("stopped", calls.last())
  }

  @Test
  fun `drawing nobody can meter has no counting pass`() = runTest {
    run(provider(drawingMeasured = false) { scene("a", Kind.GRID) {} })
    assertEquals(listOf("1", "2"), records("scene").map { it.text("pass") })
  }

  @Test
  fun `the start says what will run, the end how much did`() = runTest {
    run(grid)
    val start = records("start").single()
    assertEquals(listOf("fling days", "open"), start.getValue("scenes").jsonArray.map { it.jsonPrimitive.content })
    assertEquals(2, start.getValue("passes").jsonPrimitive.int)
    assertEquals("200000", start.getValue("facts").jsonObject.text("cells"))
    assertEquals(6, records("end").single().getValue("scenes").jsonPrimitive.int)
  }

  @Test
  fun `a scene that rendered nothing is reported, not skipped`() = runTest {
    frames = 0
    run(grid)
    assertEquals(6, records("scene").size)
    assertTrue(records("scene").all { it.getValue("frames").jsonPrimitive.int == 0 })
  }

  @Test
  fun `a wait reports how long it took, and says when it gave up`() = runTest {
    run(grid)
    val wait = records("wait").first()
    assertEquals("screen full", wait.text("name"))
    assertTrue(wait.getValue("ms").jsonPrimitive.int >= 1000)
    assertTrue(wait.getValue("timedOut").jsonPrimitive.boolean)
    full = true
    lines.clear()
    run(grid)
    assertTrue(records("wait").none { it.getValue("timedOut").jsonPrimitive.boolean })
  }

  @Test
  fun `only runs the scenes asked for, and says so`() = runTest {
    run(grid, only = "open")
    assertEquals(setOf("open"), records("scene").map { it.text("name") }.toSet())
    assertEquals("open", records("start").single().text("only"))
  }

  @Test
  fun `memory is sampled between scenes`() = runTest {
    run(grid)
    assertEquals(6, records("memory").size)
  }

  @Test
  fun `an error in a scene is reported, stops the probe and is not an end`() {
    val broken = provider { scene("a", Kind.GRID) { error("boom") } }
    assertThrows(IllegalStateException::class.java) { runTest { run(broken) } }
    assertTrue(records("failed").single().text("error").contains("boom"))
    assertTrue(records("end").isEmpty())
    assertEquals("stopped", calls.last())
  }

  @Test
  fun `an interruption is reported with the scene it spoiled`() = runTest {
    val p = provider { scene("a", Kind.GRID) { calls += "a" } }
    val report = Report("r") { lines += it }
    val runner = Runner(p, gestures, gauge, report, clockMs = { clock }, rest = { clock += it })
    runner.interrupted("window lost focus")
    runner.run()
    assertEquals("window lost focus", records("interrupted").single().text("why"))
  }

  @Test
  fun `two scenes of one name would overwrite each other, so they are refused`() {
    assertThrows(IllegalArgumentException::class.java) {
      buildScenes { scene("a", Kind.GRID) {}; scene("a", Kind.GRID) {} }
    }
  }
}
