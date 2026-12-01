package de.opennoodle.gallery.bench.probe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReportTest {
  private val lines = mutableListOf<String>()
  private val report = Report("run-1") { lines += it }

  @Test
  fun `records are numbered from zero without gaps, and name the run`() {
    report.record("start") { put("a", 1) }
    report.say("for a person")
    report.record("end") {}
    val records = lines.filter { it.startsWith(Report.PREFIX) }.map { Json.parseToJsonElement(it.removePrefix(Report.PREFIX)).jsonObject }
    assertEquals(listOf(0, 1), records.map { it.getValue("seq").jsonPrimitive.int })
    assertEquals(setOf("run-1"), records.map { it.getValue("run").jsonPrimitive.content }.toSet())
    assertEquals("for a person", lines[1])
  }

  @Test
  fun `a record is one line whatever it holds`() {
    report.record("stall") { put("stack", "a\nb\"c") }
    assertFalse('\n' in lines.single())
  }

  @Test
  fun `numbers that JSON cannot hold are written as zero`() {
    report.record("x") { number("v", Float.NaN); number("i", Float.POSITIVE_INFINITY); number("w", 1f / 3) }
    val o = Json.parseToJsonElement(lines.single().removePrefix(Report.PREFIX)).jsonObject
    assertEquals("0.0", o.getValue("v").jsonPrimitive.content)
    assertEquals("0.0", o.getValue("i").jsonPrimitive.content)
    assertEquals("0.333", o.getValue("w").jsonPrimitive.content)
  }
}
