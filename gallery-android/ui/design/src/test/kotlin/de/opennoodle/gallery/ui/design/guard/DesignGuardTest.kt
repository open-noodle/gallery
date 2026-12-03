package de.opennoodle.gallery.ui.design.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Screens use the parts in ui/design (spec "Keeping it"). The baseline lists the files still waiting to move over; it may only
 * shrink, and stays exact. A real exception carries `// design: <reason>` on its line or the one above.
 */
class DesignGuardTest {
  @Test
  fun `screens hold to the design language, and the baseline is exact`() {
    val root = File(System.getProperty("gallery.android") ?: error("run through Gradle"))
    val now = scan(root)
    File("build/design-guard").apply { mkdirs() }.resolve(BASELINE).writeText(write(now))
    val before = read(javaClass.getResource("/$BASELINE")!!.readText())
    val worse = mutableListOf<String>()
    val better = mutableListOf<String>()
    for (rule in Rule.entries) {
      val was = before[rule].orEmpty()
      val is_ = now[rule].orEmpty()
      for ((path, count) in is_) {
        val allowed = was[path] ?: 0
        if (count > allowed) worse += "${rule.pattern} $path: $count, allowed $allowed"
      }
      for ((path, allowed) in was) {
        val count = is_[path] ?: 0
        if (count < allowed) better += "${rule.pattern} $path: $count, baseline $allowed"
      }
    }
    if (worse.isNotEmpty()) fail("Use the parts in ui/design (specs/2026-12-03-android-design-language-design.md):\n" + worse.joinToString("\n"))
    if (better.isNotEmpty()) fail("Fewer than the baseline; lower it to ui/design/build/design-guard/$BASELINE:\n" + better.joinToString("\n"))
  }

  @Test
  fun `a part of the same name is not a material button`() {
    val line = "IconButton(a) RadioButton(b) MainButton(c) DangerButton(d) SecondButton(e) QuietButton(f) RoundButton(g) Button(h)"
    assertEquals(mapOf(Rule.Button to 1), count(line, null))
    assertEquals(mapOf(Rule.Dialog to 1, Rule.AlertDialog to 1), count("AlertDialog(x); Dialog(y); BasicAlertDialog(z)", null))
    assertEquals(mapOf(Rule.TextButton to 1, Rule.OutlinedButton to 1, Rule.FilledTonalButton to 1), count("TextButton(a) OutlinedButton(b) FilledTonalButton(c)", null))
  }

  @Test
  fun `each rule finds its own`() {
    assertEquals(mapOf(Rule.Color to 2), count("val a = Color(0xFF000000); val b = Color(0x80FFFFFF)", null))
    assertEquals(emptyMap<Rule, Int>(), count("Color(red = 1f)  colors.surface", null))
    assertEquals(mapOf(Rule.Corner to 1), count("RoundedCornerShape(12.dp) RoundedCornerShape(cell / 4) RoundedCornerShape(percent = 50)", null))
    assertEquals(mapOf(Rule.FontSize to 1), count("Text(x, fontSize = 14.sp)", null))
    assertEquals(mapOf(Rule.Sheet to 1, Rule.PageBar to 1), count("ModalBottomSheet(close) PageBar(title, back)", null))
    assertEquals(emptyMap<Rule, Int>(), count("import androidx.compose.material3.Button", null))
  }

  @Test
  fun `a reason beside the line or above it lets it through`() {
    assertEquals(emptyMap<Rule, Int>(), count("Box(Modifier.background(Color(0xFF000000))) // design: the photo's own black", null))
    assertEquals(emptyMap<Rule, Int>(), count("Color(0xFF000000)", "  // design: the photo's own black"))
    assertEquals(mapOf(Rule.Color to 1), count("Color(0xFF000000) // design:", null))
    assertEquals(mapOf(Rule.Color to 1), count("Color(0xFF000000)", "// a comment"))
  }

  @Test
  fun `the baseline reads back as it was written`() {
    val table = mapOf(Rule.Color to mapOf("feature/a/src/main/A.kt" to 2), Rule.PageBar to mapOf("feature/b/src/main/B.kt" to 1))
    assertEquals(table, read(write(table)))
    assertTrue(write(table).lines().any { it.startsWith("[Color(0x]") })
  }

  internal enum class Rule(val pattern: String, val regex: Regex) {
    Color("Color(0x", Regex("""(?<!\w)Color\(0x""")),
    Corner("RoundedCornerShape(n", Regex("""(?<!\w)RoundedCornerShape\(\s*\d""")),
    FontSize("fontSize =", Regex("""(?<!\w)fontSize\s*=(?!=)""")),
    AlertDialog("AlertDialog(", Regex("""(?<!\w)AlertDialog\(""")),
    Dialog("Dialog(", Regex("""(?<!\w)Dialog\(""")),
    Sheet("ModalBottomSheet(", Regex("""(?<!\w)ModalBottomSheet\(""")),
    Button("Button(", Regex("""(?<!\w)Button\(""")),
    OutlinedButton("OutlinedButton(", Regex("""(?<!\w)OutlinedButton\(""")),
    FilledTonalButton("FilledTonalButton(", Regex("""(?<!\w)FilledTonalButton\(""")),
    TextButton("TextButton(", Regex("""(?<!\w)TextButton\(""")),
    PageBar("PageBar(", Regex("""(?<!\w)PageBar\(""")),
  }

  private companion object {
    const val BASELINE = "design-baseline.txt"
    val reason = Regex("""//\s*design:\s*\S.*$""")

    fun count(line: String, previous: String?): Map<Rule, Int> {
      if (reason.containsMatchIn(line) || previous?.trim()?.let { reason.matches(it) } == true) return emptyMap()
      return Rule.entries.associateWith { it.regex.findAll(line).count() }.filterValues { it > 0 }
    }

    /** Rule to path to count, for every screen outside ui/design. */
    fun scan(root: File): Map<Rule, Map<String, Int>> {
      val out = Rule.entries.associateWith { sortedMapOf<String, Int>() }
      for (top in listOf("feature", "ui")) {
        for (module in root.resolve(top).listFiles().orEmpty().sortedBy { it.name }) {
          if (top == "ui" && module.name == "design") continue
          module.resolve("src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val path = file.relativeTo(root).invariantSeparatorsPath
            var previous: String? = null
            for (line in file.readLines()) {
              for ((rule, n) in count(line, previous)) out.getValue(rule).merge(path, n, Int::plus)
              previous = line
            }
          }
        }
      }
      return out
    }

    fun write(table: Map<Rule, Map<String, Int>>): String = buildString {
      appendLine("# Files still waiting to move over to ui/design's parts, as path:count per rule. It only shrinks: DesignGuardTest.")
      for (rule in Rule.entries) {
        val files = table[rule].orEmpty()
        appendLine()
        appendLine("[${rule.pattern}] ${files.values.sum()}")
        for ((path, count) in files.toSortedMap()) appendLine("$path:$count")
      }
    }

    fun read(text: String): Map<Rule, Map<String, Int>> {
      val out = mutableMapOf<Rule, MutableMap<String, Int>>()
      var rule: Rule? = null
      for (line in text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
        if (line.startsWith("[")) {
          val pattern = line.substring(1, line.lastIndexOf(']'))
          rule = Rule.entries.single { it.pattern == pattern }
          out[rule] = mutableMapOf()
        } else {
          val (path, count) = line.split(':').let { it.dropLast(1).joinToString(":") to it.last().toInt() }
          out.getValue(rule!!)[path] = count
        }
      }
      return out.filterValues { it.isNotEmpty() }
    }
  }
}
