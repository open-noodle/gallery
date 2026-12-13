package de.opennoodle.gallery.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CreditsTest {
  @Test
  fun `names and where they lead, once each`() {
    assertEquals(
      listOf(Credit("© OpenMapTiles", "https://openmaptiles.org/"), Credit("© OpenStreetMap contributors", "https://www.openstreetmap.org/copyright"), Credit("Immich")),
      Credit.of(
        listOf(
          """<a href="https://openmaptiles.org/" target="_blank">&copy; OpenMapTiles</a> <a href='https://www.openstreetmap.org/copyright' target="_blank">&#169; OpenStreetMap contributors</a>""",
          "Immich", "Immich",
        ),
      ),
    )
  }

  @Test
  fun `nothing that does anything comes with them`() {
    val told = Credit.of(
      listOf(
        """<a href="javascript:alert(1)">Evil</a><script>alert(1)</script>""", "<a href=\"intent://x\"><b>Bold</b></a>", "a‮b" + "x".repeat(100_000), "<a href=\"https://x\">unclosed",
        "&#999999999; &#x1F30D;",
      ) + List(100) { "name $it" },
    )
    assertTrue(told.none { it.link?.startsWith("http") == false })
    assertTrue(told.none { "<" in it.name || "‮" in it.name })
    assertTrue(told.all { it.name.length <= 200 } && told.size <= 8)
    assertEquals(Credit("Evil"), told[0])
    assertTrue(told.any { it.name == "Bold" && it.link == null })
  }

  @Test
  fun `what is empty is nobody`() = assertEquals(emptyList<Credit>(), Credit.of(listOf("", " ", "<a href=\"https://x\"> </a>", "<br>", " | ")))
}
