package de.opennoodle.gallery.buildlogic

/**
 * The module graph. A module may see `core:model` and what is
 * listed here, nothing else. A new module needs an entry before it can be built.
 */
object ModuleGraph {
  private val ui = setOf(":ui:design", ":ui:editing", ":ui:map", ":ui:motion", ":ui:timeline")

  private val allowed: Map<String, Set<String>> = mapOf(
    ":core:model" to emptySet(),
    ":core:api" to emptySet(),
    ":core:http" to setOf(":core:api"),
    ":core:rest" to setOf(":core:api", ":core:http"),
    ":core:db" to setOf(":core:api"),
    ":core:db-bench" to setOf(":core:api", ":core:db"),
    ":core:sync" to setOf(":core:api", ":core:http", ":core:db"),
    ":core:device" to setOf(":core:api"),
    ":core:media" to setOf(":core:api"),
    ":core:image" to setOf(":core:api", ":core:http"),
    ":core:backup" to setOf(":core:api", ":core:http"),
    ":ui:motion" to emptySet(),
    ":ui:design" to setOf(":ui:motion"),
    ":ui:timeline" to setOf(":core:api", ":core:image", ":ui:design", ":ui:motion"),
    // The photo editor's drawing tools and looks, which the collage maker has too. core:rest has their arithmetic.
    ":ui:editing" to setOf(":core:rest", ":ui:design", ":ui:motion"),
    // The only module that knows what draws maps.
    ":ui:map" to setOf(":core:api", ":ui:design", ":ui:motion"),
    ":bench" to setOf(":app"),
    ":bench:probe" to emptySet(),
    // The harness's app contains the screens it measures, and the way to their pictures.
    // core:rest for what the viewer's extras speak, which the harness makes up.
    // It composes the signed-in app as `AppContent` does, so it has the features the app puts on its tabs and over them.
    ":bench:host" to setOf(
      ":bench:probe", ":core:api", ":core:image", ":core:rest", ":feature:actions", ":feature:cleanup", ":feature:collections", ":feature:editor",
      ":feature:folders", ":feature:library", ":feature:locked", ":feature:memories", ":feature:people", ":feature:photos", ":feature:search",
      ":feature:sharing", ":feature:shell", ":feature:viewer",
    ) + ui,
    ":bench:pure" to emptySet(),
    // Test support. It runs the pilot fixtures against core:model; a later slice adds the module it runs.
    ":testing:fixtures" to emptySet(),
    // What any core has to do, said without knowing one.
    ":testing:conformance" to setOf(":core:api"),
  )
  private val testSupport = setOf(":testing:fixtures", ":testing:conformance")

  /** Tests that run against the real thing on the other side of a port. Nothing that ships sees it. */
  private val testExtras = mapOf(
    ":core:sync" to setOf(":core:rest"),
    ":core:device" to setOf(":core:db"),
    ":core:media" to setOf(":core:db", ":core:device"),
    ":core:backup" to setOf(":core:db", ":core:device", ":core:sync"),
  )
  private val feature = setOf(":core:api", ":core:rest", ":core:image", ":core:backup") + ui

  /** Features that see more: the viewer's video player uses core:http. */
  private val featureExtras = mapOf(":feature:viewer" to setOf(":core:http"))

  /** These hold no Android code, so a core can be swapped or tested on a JVM. */
  val plainModules = setOf(":core:model", ":core:api", ":core:http", ":core:db", ":core:device", ":core:sync", ":core:backup") + testSupport

  fun check(module: String, edges: Collection<Edge>): List<String> {
    if (module == ":app") {
      return edges.filter { isBench(it.to) && it.configuration !in benchInApp[it.to].orEmpty() && !isPureBenchmark(it) }
        .map { "$module must not depend on ${it.to} (${it.configuration})" } +
        edges.filter { it.to in testSupport && !it.configuration.startsWith("test") }
          .map { "$module must not depend on ${it.to} (${it.configuration})" }
    }
    val mayUse = when {
      module in allowed -> allowed.getValue(module) + ":core:model"
      module.startsWith(":feature:") -> feature + featureExtras[module].orEmpty() + ":core:model"
      else -> return listOf("$module is not in ModuleGraph: add it with the modules it may see")
    }
    return edges.filter { it.to != module && !isPureBenchmark(it) }.flatMap { edge ->
      buildList {
        // Test support is for tests: any module may see it through a test configuration, none through shipped code.
        val testOnly = edge.to in testSupport && edge.configuration.startsWith("test") ||
          edge.to in testExtras[module].orEmpty() && (edge.configuration.startsWith("test") || edge.configuration.startsWith("androidTest"))
        if (edge.to !in mayUse && !testOnly) add("$module must not depend on ${edge.to} (${edge.configuration})")
        // An `api` edge hands a module to consumers that are not allowed to see it.
        if (edge.configuration.endsWith("api", ignoreCase = true) && edge.to != ":core:model") {
          add("$module must not re-export ${edge.to} (${edge.configuration})")
        }
      }
    }.distinct()
  }

  private fun isBench(module: String) = module == ":bench" || module.startsWith(":bench:")

  /** The profile plugin wires bench's profile into the app. The harness is for builds nobody is given. */
  private val benchInApp = mapOf(
    ":bench" to setOf("baselineProfile"),
    ":bench:probe" to setOf("debugImplementation", "benchmarkReleaseImplementation"),
  )

  /** Any module may time its pure code, in its own tests. */
  private fun isPureBenchmark(edge: Edge) = edge.to == ":bench:pure" && edge.configuration == "testImplementation"

  data class Edge(val to: String, val configuration: String) : java.io.Serializable

  /** Multiplatform libraries that run on a plain JVM too, for the modules that keep a database. Nothing else of their group comes with them. */
  private val plainExtras = listOf(":core:db", ":core:backup").associateWith { setOf("androidx.sqlite:sqlite", "androidx.sqlite:sqlite-bundled") }

  private val androidGroups = listOf("androidx.", "com.android.", "com.google.android.")

  /** [external] holds `group:name` of every declared dependency of a plain module. */
  fun checkPlainDependencies(module: String, external: Collection<String>, pluginIds: Collection<String>): List<String> =
    external.filter { dep -> dep !in plainExtras[module].orEmpty() && androidGroups.any { dep.startsWith(it) } }
      .map { "$module is a plain module and must not depend on $it" } +
      pluginIds.map { "$module is a plain module and must not apply $it" }

  /** The same for the sources, as [SourceScan.androidReferences] finds them. */
  fun checkPlainReferences(module: String, references: List<SourceScan.Hit>): List<SourceScan.Hit> =
    references.filterNot { module in plainExtras && it.text == "androidx.sqlite" }
}
