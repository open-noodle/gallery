package de.opennoodle.gallery.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/** Merged and branded locale files, exactly as the Flutter builds make them. */
@CacheableTask
abstract class BrandTranslations : DefaultTask() {
  @get:Inject abstract val exec: ExecOperations
  @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val script: RegularFileProperty

  /** Everything the script reads. */
  @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val sources: ConfigurableFileCollection
  @get:OutputDirectory abstract val output: DirectoryProperty

  @TaskAction
  fun run() {
    exec.exec { commandLine(script.get().asFile.path, output.get().asFile.path) }
  }
}

@CacheableTask
abstract class CompileTranslations : DefaultTask() {
  @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE) abstract val branded: DirectoryProperty
  @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val localesDart: RegularFileProperty
  @get:Input abstract val packageName: Property<String>

  /** Keys that become resources as well: what the system shows without the app. */
  @get:Input abstract val systemStrings: ListProperty<String>
  @get:OutputDirectory abstract val assets: DirectoryProperty
  @get:OutputDirectory abstract val resources: DirectoryProperty
  @get:OutputDirectory abstract val kotlin: DirectoryProperty

  @TaskAction
  fun run() = Translations.compile(
    branded.get().asFile, localesDart.get().asFile, assets.get().asFile, resources.get().asFile, kotlin.get().asFile,
    packageName.get(), systemStrings.get(),
  )
}

@CacheableTask
abstract class GenerateApiClient : DefaultTask() {
  @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val spec: RegularFileProperty
  @get:Input abstract val packageName: Property<String>
  @get:OutputDirectory abstract val output: DirectoryProperty

  @TaskAction
  fun run() {
    val folder = output.get().asFile.apply { deleteRecursively() }
    for ((path, text) in OpenApi(spec.get().asFile.readText(), packageName.get()).generate()) {
      folder.resolve(path).apply { parentFile.mkdirs() }.writeText(text)
    }
  }
}

/** Files of another part of the repository, as assets in [folder]. */
@CacheableTask
abstract class CopyAssets : DefaultTask() {
  @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val files: ConfigurableFileCollection
  @get:Input abstract val folder: Property<String>
  @get:OutputDirectory abstract val output: DirectoryProperty

  @TaskAction
  fun run() {
    val root = output.get().asFile
    root.deleteRecursively()
    for (file in files) file.copyTo(root.resolve(folder.get()).resolve(file.name))
  }
}
