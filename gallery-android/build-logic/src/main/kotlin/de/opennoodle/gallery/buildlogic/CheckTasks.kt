package de.opennoodle.gallery.buildlogic

import org.codehaus.mojo.animal_sniffer.ClassListBuilder
import org.codehaus.mojo.animal_sniffer.SignatureChecker
import org.codehaus.mojo.animal_sniffer.logging.Logger
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.io.File
import java.util.zip.ZipFile

private fun fail(title: String, problems: List<String>): Nothing =
  throw GradleException(problems.joinToString("\n", prefix = "$title\n") { "  $it" })

private fun apks(dir: File): List<File> = dir.walkTopDown().filter { it.extension == "apk" }.toList()

@CacheableTask
abstract class ModuleGraphCheck : DefaultTask() {
  @get:Input abstract val module: Property<String>
  @get:Input abstract val edges: ListProperty<ModuleGraph.Edge>
  @get:Input abstract val external: ListProperty<String>
  @get:Input abstract val androidPlugins: ListProperty<String>
  @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
  @get:OutputFile abstract val marker: RegularFileProperty

  @TaskAction
  fun check() {
    val problems = ModuleGraph.check(module.get(), edges.get()).toMutableList()
    if (module.get() in ModuleGraph.plainModules) {
      problems += ModuleGraph.checkPlainDependencies(module.get(), external.get(), androidPlugins.get())
      for (file in sources) {
        problems += ModuleGraph.checkPlainReferences(module.get(), SourceScan.androidReferences(file.readText()))
          .map { "${file.path}:${it.line}: ${it.text} in a plain module" }
      }
    }
    if (problems.isNotEmpty()) fail("Module graph (specs/2026-12-01-native-android-app-design.md, 4.1):", problems)
    marker.get().asFile.writeText("ok\n")
  }
}

@CacheableTask
abstract class MotionCheck : DefaultTask() {
  @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
  @get:OutputFile abstract val marker: RegularFileProperty

  @TaskAction
  fun check() {
    val problems = sources.flatMap { file ->
      SourceScan.rawMotion(file.readText()).map { "${file.path}:${it.line}: raw ${it.text}, use a ui:motion token" }
    }
    if (problems.isNotEmpty()) fail("Motion and haptics outside ui:motion (spec 6.2):", problems)
    marker.get().asFile.writeText("ok\n")
  }
}

@CacheableTask
abstract class NativeAlignmentCheck : DefaultTask() {
  @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val apkFolder: DirectoryProperty
  @get:OutputFile abstract val marker: RegularFileProperty

  @TaskAction
  fun check() {
    val apks = apks(apkFolder.get().asFile)
    if (apks.isEmpty()) fail("16 KB pages:", listOf("no APK in ${apkFolder.get().asFile}"))
    val problems = apks.flatMap { apk -> NativeAlignment.check(apk).map { "${apk.name}: $it" } }
    if (problems.isNotEmpty()) fail("16 KB pages (spec 4.8):", problems)
    marker.get().asFile.writeText(apks.flatMap { NativeAlignment.libraries(it) }.joinToString("\n", postfix = "\n"))
  }
}

@CacheableTask
abstract class ReleaseContentsCheck : DefaultTask() {
  @get:Input abstract val projects: ListProperty<String>
  @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val apkFolder: DirectoryProperty
  @get:OutputFile abstract val marker: RegularFileProperty

  @TaskAction
  fun check() {
    val apks = apks(apkFolder.get().asFile)
    if (apks.isEmpty()) fail("Release contents:", listOf("no APK in ${apkFolder.get().asFile}"))
    val problems = ReleaseContents.checkDependencies(projects.get()) +
      apks.flatMap { apk -> ReleaseContents.check(apk).map { "${apk.name}: $it" } }
    if (problems.isNotEmpty()) fail("The benchmark harness is in a release (spec 9):", problems)
    marker.get().asFile.writeText("ok\n")
  }
}

/** Download size is not known without a store, so the file size and its largest parts are what is tracked. */
@DisableCachingByDefault(because = "cheap, and prints its result")
abstract class ApkSizeReport : DefaultTask() {
  @get:Input abstract val variant: Property<String>
  @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val apkFolder: DirectoryProperty
  @get:OutputFile abstract val report: RegularFileProperty

  @TaskAction
  fun run() {
    val apk = apks(apkFolder.get().asFile).single()
    val parts = ZipFile(apk).use { zip ->
      zip.entries().asSequence().groupBy { it.name.substringBefore('/').replace(Regex("""classes\d*\.dex"""), "dex") }
        .mapValues { (_, entries) -> entries.sumOf { it.compressedSize } }
    }.entries.sortedByDescending { it.value }.take(8)
    val text = buildString {
      append("${variant.get()}\t${apk.length()}\n")
      for ((name, size) in parts) append("  $name\t$size\n")
    }
    report.get().asFile.writeText(text)
    logger.lifecycle("APK size\n$text")
  }
}

/** Appends to the committed history: `./gradlew :app:recordApkSize -Plabel=slice-2`. */
@DisableCachingByDefault(because = "writes a committed file")
abstract class RecordApkSize : DefaultTask() {
  @get:Input abstract val label: Property<String>
  @get:InputFiles abstract val report: RegularFileProperty
  @get:Internal abstract val history: RegularFileProperty

  @TaskAction
  fun run() {
    val (_, bytes) = report.get().asFile.readLines().first().split('\t')
    val file = history.get().asFile
    val lines = file.readLines().filterNot { it.startsWith("${label.get()}\t") }
    file.writeText((lines + "${label.get()}\t$bytes").joinToString("\n", postfix = "\n"))
  }
}

@CacheableTask
abstract class AndroidApiCheck : DefaultTask() {
  @get:Classpath abstract val classes: ConfigurableFileCollection
  @get:Classpath abstract val classpath: ConfigurableFileCollection
  @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val signatures: ConfigurableFileCollection
  @get:OutputFile abstract val marker: RegularFileProperty

  @TaskAction
  fun check() {
    val found = mutableListOf<String>()
    val log = object : Logger {
      override fun info(message: String) = Unit
      override fun info(message: String, t: Throwable?) = Unit
      override fun debug(message: String) = Unit
      override fun debug(message: String, t: Throwable?) = Unit
      override fun warn(message: String) = Unit
      override fun warn(message: String, t: Throwable?) = Unit
      override fun error(message: String) { found += message }
      override fun error(message: String, t: Throwable?) { found += message }
    }
    // Our own classes and the libraries' are not the platform's.
    val ours = ClassListBuilder(log)
    (classes + classpath).filter { it.exists() }.forEach { ours.process(it) }
    signatures.singleFile.inputStream().use { input ->
      val checker = SignatureChecker(input, ours.packages, log).apply { setSourcePath(emptyList()) }
      classes.filter { it.exists() }.forEach { checker.process(it) }
    }
    if (found.isNotEmpty()) fail("Not on Android 11 (minSdk 30):", found)
    marker.get().asFile.writeText("ok\n")
  }
}
