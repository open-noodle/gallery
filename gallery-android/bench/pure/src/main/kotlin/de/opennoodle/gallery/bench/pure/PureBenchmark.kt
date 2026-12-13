package de.opennoodle.gallery.bench.pure

import java.util.Locale

/**
 * Times pure code in an ordinary JVM test, so that CI notices what no phone is needed for. It says nothing about a phone.
 *
 * Two bounds, both generous, because runners are shared and slow: [assertWithin] catches code many times slower than
 * measured, [assertGrowth] catches work that grows faster than its input whatever the machine. Set the first to about ten
 * times what a laptop needs.
 *
 * ```
 * @Test fun `the index of 200,000 rows`() = PureBenchmark().assertWithin("index", 400.0) { build(rows) }
 * ```
 *
 * Timed only with `-Pscale` (the nightly run): on a shared machine under load a wall-clock bound says little and costs much.
 * Without it each body runs once, so what it does is still checked to work.
 */
class PureBenchmark(
  private val nanoTime: () -> Long = System::nanoTime,
  private val timed: Boolean = System.getProperty("gallery.scale") == "true",
) {
  fun medianMs(body: () -> Unit): Double {
    repeat(WARM_UP) { body() }
    val times = LongArray(ROUNDS) {
      val t0 = nanoTime()
      body()
      nanoTime() - t0
    }
    times.sort()
    return times[ROUNDS / 2] / 1e6
  }

  fun assertWithin(name: String, limitMs: Double, body: () -> Unit) {
    if (!timed) return body()
    val best = best { medianMs(body).also { if (it <= limitMs) return } }
    throw AssertionError(String.format(Locale.ROOT, "%s took %.1f ms, at most %.1f", name, best, limitMs))
  }

  /** [body] with [large] may take [atMost] times as long as with [small]. */
  fun assertGrowth(name: String, small: Int, large: Int, atMost: Double, body: (Int) -> Unit) {
    if (!timed) return body(small).also { body(large) }
    val best = best {
      val little = medianMs { body(small) }
      if (little < MEASURABLE_MS) throw AssertionError("$name with $small is too little work to time")
      (medianMs { body(large) } / little).also { if (it <= atMost) return }
    }
    throw AssertionError(String.format(Locale.ROOT, "%s with %d took %.1f times as long as with %d, at most %.1f", name, large, best, small, atMost))
  }

  /** A shared runner has bad moments; code that is slow is slow every time. */
  private inline fun best(attempt: () -> Double): Double {
    var best = Double.MAX_VALUE
    repeat(ATTEMPTS) { best = minOf(best, attempt()) }
    return best
  }

  internal companion object {
    const val WARM_UP = 20
    const val ROUNDS = 11
    const val ATTEMPTS = 3
    const val MEASURABLE_MS = .02
  }
}
