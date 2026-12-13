package de.opennoodle.gallery.buildlogic

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceScanTest {
  private fun android(source: String) = SourceScan.androidReferences(source).map { it.line }
  private fun motion(source: String) = SourceScan.rawMotion(source).map { it.line to it.text }

  @Test
  fun `imports and full names of Android classes are found with their line`() {
    assertEquals(listOf(3), android("package x\n\nimport android.content.Context\n"))
    assertEquals(listOf(1), android("import androidx.core.content.ContextCompat as C"))
    assertEquals(listOf(2), android("fun f() {\n  val c: android.net.Uri? = null\n}"))
  }

  @Test
  fun `comments, strings and look-alikes are not Android`() {
    assertEquals(emptyList<Int>(), android("// import android.os.Build"))
    assertEquals(emptyList<Int>(), android("/* a\n android.os.Build /* nested */ android.x */ val a = 1"))
    assertEquals(emptyList<Int>(), android("val ua = \"android.os \\\" android.os.Build\""))
    assertEquals(emptyList<Int>(), android("val ua = \"\"\"android.os.Build\"\"\""))
    assertEquals(emptyList<Int>(), android("import de.opennoodle.android.Foo\nval x = myandroid.foo"))
  }

  @Test
  fun `raw springs, tweens and haptics are found`() {
    assertEquals(listOf(1 to "spring("), motion("val s = spring(.8f, 380f)"))
    assertEquals(listOf(2 to "spring<Float>("), motion("\nval s = spring<Float>(1f)"))
    assertEquals(listOf(1 to "tween ("), motion("animate(tween (300))"))
    assertEquals(listOf(1 to "performHapticFeedback("), motion("view.performHapticFeedback(0)"))
    assertEquals(listOf(1 to "HapticFeedbackConstants"), motion("import android.view.HapticFeedbackConstants"))
    assertEquals(listOf(1 to "SpringSpec("), motion("SpringSpec(1f)"))
    assertEquals(listOf(1 to "ValueAnimator.ofFloat("), motion("ValueAnimator.ofFloat(0f, 1f)"))
  }

  @Test
  fun `tokens, comments and names that contain the words pass`() {
    assertEquals(emptyList<Any>(), motion("val a = Springs.photo.spec<Float>()"))
    assertEquals(emptyList<Any>(), motion("// spring( is rejected\nval x = offspring(1)\nval between(2)"))
    assertEquals(emptyList<Any>(), motion("log(\"tween(\")"))
  }
}
