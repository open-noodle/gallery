package de.opennoodle.gallery.buildlogic

import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LicensesTest {
  @get:Rule val folder = TemporaryFolder()

  private var count = 0

  private fun pom(body: String): File = folder.newFile("${count++}.pom").apply { writeText("<?xml version=\"1.0\"?><project xmlns=\"x\">$body</project>") }

  private val apache = "<licenses><license><name>Apache\n 2</name><url>https://a</url></license></licenses>"

  @Test
  fun `one line for each, in order`() {
    assertEquals(
      "a:x\t1\tApache 2\thttps://a\nb:y\t2\tMIT / BSD\thttps://m\n",
      Licenses.list(
        listOf(
          pom("<groupId>b</groupId><artifactId>y</artifactId><version>2</version><licenses><license><name>MIT</name><url>https://m</url></license><license><name>BSD</name></license></licenses>"),
          pom("<parent><groupId>a</groupId><version>1</version></parent><artifactId>x</artifactId>$apache<dependencies><dependency><groupId>no</groupId></dependency></dependencies>"),
        ),
      ),
    )
  }

  @Test
  fun `one that says nothing fails`() {
    val error = assertThrows(GradleException::class.java) { Licenses.list(listOf(pom("<groupId>a</groupId><artifactId>x</artifactId>"))) }
    assertEquals("a:x says nothing about its license", error.message)
  }
}
