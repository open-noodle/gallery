package de.opennoodle.gallery.bench.probe

import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Locale

/** What one scene measured. */
class Sample(
  val ms: Long,
  val ticks: Int,
  val gap: Float,
  val frames: Frames,
  val stalls: List<Stall>,
  val gcs: Long,
  val cpu: Float,
  /** Frames the platform measured but could not deliver. */
  val dropped: Int,
  val drawing: Drawing?,
)

/** Allocations inside the screen's own drawing code. */
class Drawing(val frames: Int, val objects: Long, val bytes: Long, val worst: Int)

class Memory(val pssMb: Int, val nativeMb: Int, val javaMb: Int)

interface Gauge {
  /** [counted] also counts allocations, which makes every allocation slower: such a pass says nothing about time. */
  fun begin(counted: Boolean)

  suspend fun end(): Sample

  suspend fun memory(): Memory

  fun stop()
}

/**
 * Runs the scenes twice, because several hangs of the prototype only appeared once memory had built up, then once more
 * counting allocations.
 */
class Runner(
  private val provider: SceneProvider,
  private val gestures: Gestures,
  private val gauge: Gauge,
  private val report: Report,
  private val clockMs: () -> Long,
  private val rest: suspend (Long) -> Unit,
  private val only: String = "",
  private val facts: Map<String, String> = emptyMap(),
) {
  private var scenes = 0
  private var current = ""

  /** Something outside the run got in the way: a touch, a dialog, another app. */
  fun interrupted(why: String) = report.record("interrupted") {
    put("why", why)
    put("scene", current)
  }

  suspend fun run() {
    try {
      provider.ready()
      val parts = provider.scenes()
      val wanted = parts.filterIsInstance<Scene>().filter { only in it.name }
      start(wanted)
      for (pass in 1..PASSES) pass(pass, parts, counted = false)
      if (provider.countsDrawing) pass(PASSES + 1, parts, counted = true)
      report.record("end") { put("scenes", scenes) }
      report.say("done")
    } catch (e: Throwable) {
      report.record("failed") {
        put("error", e.toString())
        put("scene", current)
      }
      throw e
    } finally {
      gauge.stop()
    }
  }

  private fun start(wanted: List<Scene>) {
    report.record("start") {
      put("passes", PASSES)
      put("counting", provider.countsDrawing)
      put("only", only)
      putJsonArray("scenes") { for (s in wanted) add(s.name) }
      putJsonObject("facts") { for ((k, v) in facts + provider.facts) put(k, v) }
    }
    report.say("start ${facts + provider.facts}, p50/p95/max in ms")
  }

  private suspend fun pass(pass: Int, parts: List<Part>, counted: Boolean) {
    for (part in parts) when (part) {
      is Step -> part.body(gestures)
      is Scene -> if (only in part.name) scene(pass, part, counted)
      is Wait -> if (!counted && only.isEmpty()) wait(pass, part)
    }
  }

  private suspend fun scene(pass: Int, scene: Scene, counted: Boolean) {
    current = "$pass ${scene.name}"
    rest(300)
    gauge.begin(counted)
    scene.body(gestures)
    val sample = gauge.end()
    val memory = gauge.memory()
    scenes++
    report.record("scene") {
      put("name", scene.name)
      put("kind", scene.kind.name.lowercase(Locale.ROOT))
      put("pass", pass)
      put("counted", counted)
      put("state", provider.state())
      write(sample)
    }
    report.record("memory") {
      put("after", current)
      put("pssMb", memory.pssMb)
      put("nativeMb", memory.nativeMb)
      put("javaMb", memory.javaMb)
    }
    report.say(line(scene, sample, memory))
    for (s in sample.stalls) report.say("STALL ${s.ms}ms  ${s.stack}")
  }

  private suspend fun wait(pass: Int, wait: Wait) {
    current = "$pass ${wait.name}"
    val t0 = clockMs()
    val done = gestures.await(wait.timeoutMs, wait.until)
    val ms = clockMs() - t0
    report.record("wait") {
      put("name", wait.name)
      put("pass", pass)
      put("ms", ms)
      put("timedOut", !done)
    }
    report.say("$current $ms ms${if (done) "" else ", gave up"}")
  }

  private fun JsonObjectBuilder.write(s: Sample) {
    put("ms", s.ms)
    put("ticks", s.ticks)
    number("fps", s.ticks * 1000f / s.ms.coerceAtLeast(1))
    number("gap", s.gap)
    put("frames", s.frames.count)
    put("dropped", s.dropped)
    put("over33", s.frames.over(33f))
    put("over100", s.frames.over(100f))
    FrameLog.names.forEachIndexed { stage, name ->
      val v = s.frames.spread(stage)
      putJsonArray(name) { for (x in listOf(v.p50, v.p95, v.max)) add(Math.round(x * 1000.0) / 1000.0) }
    }
    putJsonArray("stalls") {
      for (stall in s.stalls) addJsonObject {
        put("ms", stall.ms)
        put("stack", stall.stack)
      }
    }
    put("gc", s.gcs)
    number("cpu", s.cpu)
    s.drawing?.let {
      putJsonObject("drawing") {
        put("frames", it.frames)
        put("objects", it.objects)
        put("bytes", it.bytes)
        put("worst", it.worst)
      }
    }
  }

  private fun line(scene: Scene, s: Sample, m: Memory): String {
    fun f(stage: Int) = s.frames.spread(stage).let { "%.1f/%.1f/%.0f".format(Locale.ROOT, it.p50, it.p95, it.max) }
    val stages = FrameLog.names.drop(1).withIndex().joinToString(" ") { (k, name) -> "$name ${f(k + 1)}" }
    return "%-18s %s %4.0f fps gap %5.0f | total %s | >33 %4.1f%% >100 %d | %s | gc %d cpu %.1f pss %d%s".format(
      Locale.ROOT, current, provider.state(), s.ticks * 1000f / s.ms.coerceAtLeast(1), s.gap, f(FrameLog.TOTAL),
      s.frames.over(33f) * 100f / s.frames.count.coerceAtLeast(1), s.frames.over(100f), stages, s.gcs, s.cpu, m.pssMb,
      s.drawing?.let { " | allocations ${it.objects} in ${it.frames} frames, worst ${it.worst}" }.orEmpty(),
    )
  }

  private companion object {
    const val PASSES = 2
  }
}
