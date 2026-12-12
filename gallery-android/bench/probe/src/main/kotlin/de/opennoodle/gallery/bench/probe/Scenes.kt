package de.opennoodle.gallery.bench.probe

/** Which budget a scene is held to (`bench/budgets.toml`). */
enum class Kind { GRID, OVERVIEW, TRANSITION, VIEWER }

/** What a screen gives the harness. The harness knows no screen. */
interface SceneProvider {
  /** Waits until everything the scenes need is there. */
  suspend fun ready()

  fun scenes(): List<Part>

  /** Printed with each scene, such as the zoom level. */
  fun state(): String

  /** What was measured: rows, columns, variant. Recorded with the run. */
  val facts: Map<String, String>

  /** Whether the screen's drawing runs inside a [DrawMeter]. Without one there is no counting pass. */
  val countsDrawing: Boolean
}

sealed interface Part

/** Not measured: puts the screen where the next scene starts. */
class Step(val body: suspend Gestures.() -> Unit) : Part

class Scene(val name: String, val kind: Kind, val body: suspend Gestures.() -> Unit) : Part

/** Measures how long something takes to become true. */
class Wait(val name: String, val timeoutMs: Long, val until: () -> Boolean) : Part

class ScenesBuilder internal constructor() {
  internal val parts = ArrayList<Part>()

  fun step(body: suspend Gestures.() -> Unit) {
    parts += Step(body)
  }

  fun scene(name: String, kind: Kind, body: suspend Gestures.() -> Unit) {
    require(parts.none { it is Scene && it.name == name }) { "two scenes named $name" }
    parts += Scene(name, kind, body)
  }

  fun wait(name: String, timeoutMs: Long, until: () -> Boolean) {
    require(parts.none { it is Wait && it.name == name }) { "two waits named $name" }
    parts += Wait(name, timeoutMs, until)
  }
}

fun buildScenes(body: ScenesBuilder.() -> Unit): List<Part> = ScenesBuilder().apply(body).parts
