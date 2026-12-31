package de.opennoodle.gallery.ui.design.strings

import com.ibm.icu.text.RuleBasedNumberFormat
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.util.Locale

/** One test per case of `fixtures/hungarian_article`. */
@RunWith(Parameterized::class)
class HungarianArticleFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = Runner.check(case)

  private object Runner : SuiteRunner {
    override val suite = "hungarian_article"
    override val functions = setOf("article")
    override fun run(fn: String, input: JsonObject): JsonElement = JsonPrimitive(HungarianArticle.before(input.getValue("next").jsonPrimitive.content, 0))
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Fixtures.load(File(System.getProperty("gallery.fixtures.dir")!!).resolve("hungarian_article")).flatMap { it.cases.orEmpty() }
  }
}

class HungarianArticleTest {
  /** The rule against the numbers written in words by ICU, as they are said. */
  @Test
  fun `a number takes the article of its name`() {
    val words = RuleBasedNumberFormat(Locale.forLanguageTag("hu"), RuleBasedNumberFormat.SPELLOUT)
    val numbers = (0L..12_000) + (12_001L..12_000_000 step 997) + (3..12).flatMap { zeros -> (1L..9).map { it * "1".padEnd(zeros + 1, '0').toLong() } }
    for (number in numbers) {
      val said = words.format(number)
      assertEquals("$number, $said", if (said.first() in "aáeéiíoóöőuúüű") "az" else "a", HungarianArticle.before("$number", 0))
    }
  }
}
