package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.bench.pure.PureBenchmark
import org.junit.Test

/** Every log line passes the redactor, so a pattern that backtracks would stall whoever logs. The example for [PureBenchmark]. */
class RedactionBenchmark {
  private val redactor = Redactor().apply { remember("photos.example.net") }

  private fun line(words: Int) = buildString {
    repeat(words) { append("GET https://photos.example.net/api/assets?token=abc").append(it).append(" host 10.0.0.1:2283 aB3").append(it).append(' ') }
  }

  @Test
  fun `a log line`() = PureBenchmark().assertWithin("a 10 KB line", 60.0) { redactor.redact(line(100)) }

  @Test
  fun `a long text costs as much as its length`() =
    PureBenchmark().assertGrowth("redacting", 20, 400, atMost = 60.0) { redactor.redact(line(it)) }
}
