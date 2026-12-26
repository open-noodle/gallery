import com.android.build.api.artifact.SingleArtifact
import groovy.json.JsonSlurper
import de.opennoodle.gallery.buildlogic.ApkSizeReport
import de.opennoodle.gallery.buildlogic.LicenseList
import de.opennoodle.gallery.buildlogic.NativeAlignmentCheck
import de.opennoodle.gallery.buildlogic.RecordApkSize
import de.opennoodle.gallery.buildlogic.ReleaseContentsCheck

plugins {
  id("com.android.application")
  id("androidx.baselineprofile")
  id("org.jetbrains.kotlin.plugin.serialization")
  id("gallery.checks")
  id("gallery.compose")
}

fun env(name: String) = providers.environmentVariable(name)

android {
  namespace = "de.opennoodle.gallery.app"
  // Compose on the JVM, for tests across the seams only App sees (the shell, search and the lists).
  testOptions { unitTests.isIncludeAndroidResources = true }
  compileSdk = 36
  defaultConfig {
    // The preview installs beside the Flutter app; the native release workflow builds the store app's id instead.
    applicationId = env("GALLERY_ANDROID_APPLICATION_ID").orElse("de.opennoodle.gallery.preview").get()
    minSdk = 30
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    // No phone of Android 11 or later runs 32-bit x86, and every library would come once more for it.
    ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    versionCode = env("GALLERY_ANDROID_VERSION_CODE").orElse("1").get().toInt()
    versionName = env("GALLERY_ANDROID_VERSION_NAME").orElse("0.1.0").get()
    // Previews are numbered on their own; these are the Gallery release whose servers they are made for, and the Immich it is based on.
    val branding = providers.fileContents(layout.settingsDirectory.file("../branding/config.json")).asText
    buildConfigField("String", "IMMICH_VERSION", "\"${((JsonSlurper().parseText(branding.get()) as Map<*, *>)["upstream"] as Map<*, *>)["version"]}\"")
    buildConfigField("String", "GALLERY_VERSION", "\"${env("GALLERY_VERSION").orElse("5.11.1").get()}\"")
    // Casting needs no Google library (app/cast); a build may still leave it out, and then shows no way to it.
    buildConfigField("boolean", "CAST", providers.gradleProperty("gallery.cast").orElse("true").get())
  }
  // Previews have their own key. Without one in the environment the debug key signs, so a build always installs; a store build
  // without one fails instead (releaseSigningKeyCheck).
  signingConfigs {
    create("preview") {
      val keystore = env("GALLERY_PREVIEW_KEYSTORE").orNull
      if (keystore == null) {
        initWith(getByName("debug"))
      } else {
        storeFile = file(keystore)
        storePassword = env("GALLERY_PREVIEW_KEYSTORE_PASSWORD").get()
        keyAlias = env("GALLERY_PREVIEW_KEY_ALIAS").get()
        keyPassword = env("GALLERY_PREVIEW_KEY_PASSWORD").get()
      }
    }
  }
  buildTypes {
    debug { applicationIdSuffix = ".debug" }
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
      signingConfig = signingConfigs.getByName("preview")
    }
  }
  // A release that can be driven from the shell, for the soak and the overnight test: otherwise exactly what ships.
  if (providers.gradleProperty("gallery.control").isPresent) {
    sourceSets.getByName("release") {
      kotlin.directories += "src/debug/kotlin"
      manifest.srcFile("src/debug/AndroidManifest.xml")
    }
  }
  // The language can be changed inside the app; every one has to be there.
  bundle { language { enableSplit = false } }
  buildFeatures { buildConfig = true }
  packaging { resources.excludes += setOf("META-INF/*.version", "DebugProbesKt.bin", "kotlin/**", "META-INF/*.kotlin_module") }
  lint {
    warningsAsErrors = true
    checkDependencies = true
    // Versions are pinned on purpose (gradle/libs.versions.toml); the target moves with the spec.
    disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
    // Timber comes with MapLibre, for its own logging, with rules for whoever uses it. The app logs through LogBook.
    disable += setOf("LogNotTimber", "StringFormatInTimber", "ThrowableNotAtBeginning", "BinaryOperationInTimber", "TimberArgCount", "TimberArgTypes", "TimberTagLength", "TimberExceptionLogging")
  }
}

kotlin {
  jvmToolchain(21)
  compilerOptions { allWarningsAsErrors = true }
}

androidComponents.onVariants { variant ->
  if (variant.name !in setOf("debug", "release")) return@onVariants
  val name = variant.name.replaceFirstChar(Char::uppercase)
  val apk = variant.artifacts.get(SingleArtifact.APK)
  val alignment = tasks.register<NativeAlignmentCheck>("nativeAlignmentCheck$name") {
    group = "verification"
    description = "Fails on a native library that cannot be loaded on 16 KB pages."
    apkFolder = apk
    marker = layout.buildDirectory.file("checks/native-alignment-$name.txt")
  }
  val size = tasks.register<ApkSizeReport>("apkSize$name") {
    group = "verification"
    description = "Reports the size of the APK and of its largest parts."
    this.variant = variant.name
    apkFolder = apk
    report = layout.buildDirectory.file("reports/apk-size/$name.txt")
  }
  tasks.matching { it.name == "assemble$name" }.configureEach { finalizedBy(size) }
  if (variant.name == "release") {
    val contents = tasks.register<ReleaseContentsCheck>("releaseContentsCheck$name") {
      group = "verification"
      description = "Fails on a release that contains the benchmark harness."
      projects = variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { root -> reachableProjects(root) }
      apkFolder = apk
      marker = layout.buildDirectory.file("checks/release-contents-$name.txt")
    }
    // What the release contains, for its licenses page. Their descriptions are fetched apart from them.
    val shipped = variant.runtimeConfiguration.incoming.resolutionResult.rootComponent.map { root -> reachableModules(root) }
    val poms = configurations.detachedConfiguration().apply {
      isTransitive = false
      dependencies.addAllLater(shipped.map { modules -> modules.map { project.dependencies.create("$it@pom") } })
    }
    fun licenses(name: String, records: Boolean) = tasks.register<LicenseList>(name) {
      group = "verification"
      this.poms.from(poms)
      record = records
      target = layout.projectDirectory.file("src/main/assets/licenses.tsv")
      if (!records) existing.from(target)
      marker = layout.buildDirectory.file("checks/$name.txt")
      if (records) outputs.upToDateWhen { false }
    }
    licenses("recordLicenses", records = true).configure { description = "Writes the list of licenses into the app." }
    val licenses = licenses("licensesCheck", records = false)
    licenses.configure { description = "Fails when the list of licenses is not the one of what the app contains." }
    tasks.named("check") { dependsOn(alignment, contents, licenses) }
    // The debug key stands in for a preview's own only: a store build without its key is refused, not signed with the debug key.
    val storeId = env("GALLERY_ANDROID_APPLICATION_ID").orNull?.takeIf { it != "de.opennoodle.gallery.preview" }
    if (storeId != null && env("GALLERY_PREVIEW_KEYSTORE").orNull == null) {
      val refusal = "A release of $storeId needs its key: GALLERY_PREVIEW_KEYSTORE is not set, and the debug key does not sign it."
      val key = tasks.register("releaseSigningKeyCheck") {
        group = "verification"
        description = "Fails on a store release without its signing key."
        doLast { throw GradleException(refusal) }
      }
      tasks.matching { it.name in setOf("package$name", "package${name}Bundle", "sign${name}Bundle") }.configureEach { dependsOn(key) }
    }
    tasks.register<RecordApkSize>("recordApkSize") {
      group = "verification"
      description = "Adds the release size to bench/apk-size.tsv under -Plabel=…"
      label = providers.gradleProperty("label")
      report = size.flatMap { it.report }
      history = layout.settingsDirectory.file("bench/apk-size.tsv")
    }
  }
}

fun reachableProjects(root: ResolvedComponentResult): List<String> = reachable(root).mapNotNull { (it.id as? ProjectComponentIdentifier)?.projectPath }

/** Without boms, which contain nothing. */
fun reachableModules(root: ResolvedComponentResult): List<String> = reachable(root).filter { component ->
  component.variants.none { "org.gradle.category=platform" in it.attributes.toString() }
}.mapNotNull { component -> (component.id as? ModuleComponentIdentifier)?.let { "${it.group}:${it.module}:${it.version}" } }

fun reachable(root: ResolvedComponentResult): Set<ResolvedComponentResult> {
  val seen = linkedSetOf<ResolvedComponentResult>()
  val queue = ArrayDeque(listOf(root))
  while (queue.isNotEmpty()) {
    val next = queue.removeFirst()
    if (seen.add(next)) queue += next.dependencies.filterIsInstance<ResolvedDependencyResult>().map { it.selected }
  }
  return seen
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:backup"))
  implementation(project(":core:db"))
  implementation(project(":core:device"))
  implementation(project(":core:http"))
  implementation(project(":core:image"))
  implementation(project(":core:media"))
  implementation(project(":core:model"))
  implementation(project(":core:rest"))
  implementation(project(":core:sync"))
  implementation(project(":feature:actions"))
  implementation(project(":feature:backup"))
  implementation(project(":feature:cleanup"))
  implementation(project(":feature:collections"))
  implementation(project(":feature:connect"))
  implementation(project(":feature:editor"))
  implementation(project(":feature:folders"))
  implementation(project(":feature:incoming"))
  implementation(project(":feature:locked"))
  implementation(project(":feature:library"))
  implementation(project(":feature:memories"))
  implementation(project(":feature:people"))
  implementation(project(":feature:photos"))
  implementation(project(":feature:places"))
  implementation(project(":feature:search"))
  implementation(project(":feature:settings"))
  implementation(project(":feature:sharing"))
  implementation(project(":feature:shell"))
  implementation(project(":feature:viewer"))
  implementation(project(":feature:widget"))
  implementation(project(":ui:design"))
  implementation(project(":ui:map"))
  implementation(project(":ui:motion"))
  implementation(project(":ui:timeline"))
  implementation(libs.activity.compose)
  implementation(libs.androidx.core)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.lifecycle.viewmodel.savedstate)
  implementation(libs.media3.datasource.okhttp)
  implementation(libs.media3.exoplayer)
  implementation(libs.profileinstaller)
  implementation(libs.serialization.json)
  implementation(libs.sqlite.bundled)
  implementation(libs.work.runtime)
  baselineProfile(project(":bench"))
  debugImplementation(project(":bench:probe"))
  // benchmarkRelease is otherwise exactly what ships, so that startup is measured on what ships.
  if (providers.gradleProperty("gallery.probe").isPresent) {
    // The profile plugin adds the build type after this block.
    configurations.matching { it.name == "benchmarkReleaseImplementation" }.configureEach { add(name, project(":bench:probe")) }
  }
  testImplementation(libs.junit)
  testImplementation(libs.coroutines.test)
  // A television of the test's own speaks TLS (cast/FakeReceiver) and fetches from a server of the test's own.
  testImplementation(libs.okhttp.tls)
  testImplementation(libs.mockwebserver)
  testImplementation(platform(libs.compose.bom))
  testImplementation(libs.compose.ui.test.junit4)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.robolectric)
  // The bundled SQLite as built for the computer that runs the tests, in place of the phone's (below).
  testRuntimeOnly(libs.sqlite.bundled.jvm)
  // The plain activity that device tests put a screen in.
  debugImplementation(platform(libs.compose.bom))
  debugImplementation(libs.compose.ui.test.manifest)
  androidTestImplementation(testFixtures(project(":core:db")))
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.mockwebserver)
  androidTestImplementation(libs.okhttp.tls)
  androidTestImplementation(libs.test.runner)
  androidTestImplementation(libs.uiautomator)
}

configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach { exclude(group = "androidx.sqlite", module = "sqlite-bundled-android") }

// Without a preview key the release borrows the debug key, which the debug signing check creates on a machine that has none yet
// (a CI runner): without this order the release's check can run first and find no file.
if (env("GALLERY_PREVIEW_KEYSTORE").orNull == null) {
  tasks.matching { it.name == "validateSigningRelease" }.configureEach { dependsOn("validateSigningDebug") }
}
