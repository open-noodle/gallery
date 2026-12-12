package de.opennoodle.gallery.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.CacheableTask
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The licenses of what the app contains, one per line: name, version, license, where it is written. */
object Licenses {
  fun list(poms: Collection<File>): String = poms.map(::line).distinct().sorted().joinToString("\n", postfix = "\n")

  private fun line(pom: File): String {
    val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pom).documentElement
    val parent = root.child("parent")
    val group = root.text("groupId") ?: parent?.text("groupId")
    val version = root.text("version") ?: parent?.text("version")
    val licenses = root.child("licenses")?.children("license").orEmpty()
    val own = "$group:${root.text("artifactId")}"
    if (licenses.isEmpty()) inherited[own]?.let { (name, url) -> return "$own\t$version\t$name\t$url" }
    if (licenses.isEmpty()) throw GradleException("$own says nothing about its license")
    val names = licenses.joinToString(" / ") { it.text("name").orEmpty().replace(Regex("\\s+"), " ") }
    return "$own\t$version\t$names\t${licenses.firstNotNullOfOrNull { it.text("url") }.orEmpty()}"
  }

  /** Said by the parent of their POM, which is not resolved. */
  private val inherited = mapOf(
    "com.google.guava:failureaccess" to ("The Apache Software License, Version 2.0" to "http://www.apache.org/licenses/LICENSE-2.0.txt"),
    "com.google.guava:guava" to ("The Apache Software License, Version 2.0" to "http://www.apache.org/licenses/LICENSE-2.0.txt"),
    "com.google.guava:listenablefuture" to ("The Apache Software License, Version 2.0" to "http://www.apache.org/licenses/LICENSE-2.0.txt"),
  )

  private fun Element.children(name: String): List<Element> =
    (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { it.tagName == name }

  private fun Element.child(name: String): Element? = children(name).firstOrNull()

  private fun Element.text(name: String): String? = child(name)?.textContent?.trim()?.ifEmpty { null }
}

/** Writes the list, or with [record] off fails when it is not the one in the repository. */
@CacheableTask
abstract class LicenseList : DefaultTask() {
  @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val poms: ConfigurableFileCollection
  @get:Input abstract val record: Property<Boolean>
  @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val existing: ConfigurableFileCollection
  @get:Internal abstract val target: RegularFileProperty
  @get:OutputFile abstract val marker: RegularFileProperty

  @TaskAction
  fun run() {
    val list = Licenses.list(poms.files)
    val file = target.get().asFile
    if (record.get()) {
      file.parentFile.mkdirs()
      file.writeText(list)
    } else if (!file.exists() || file.readText() != list) {
      throw GradleException("${file.name} is not what the app contains: run ./gradlew :app:recordLicenses")
    }
    marker.get().asFile.writeText("ok\n")
  }
}
