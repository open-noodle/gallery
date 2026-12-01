package de.opennoodle.gallery.buildlogic

/**
 * The module graph of specs/2026-12-01-native-android-app-design.md, 4.1. A module may see `core:model` and what is
 * listed here, nothing else. A new module needs an entry before it can be built.
 */
object ModuleGraph {
  private val ui = setOf(":ui:design", ":ui:motion", ":ui:timeline")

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
    ":bench" to setOf(":app"),
    // Test support. It runs the pilot fixtures against core:model; a later slice adds the module it runs.
    ":testing:fixtures" to emptySet(),
  )
  private const val TEST_SUPPORT = ":testing:fixtures"

  /** Tests that run against the real thing on the other side of a port. Nothing that ships sees it. */
  private val testExtras = mapOf(":core:device" to setOf(":core:db"), ":core:media" to setOf(":core:db", ":core:device"))
  private val feature = setOf(":core:api", ":core:rest", ":core:image", ":core:backup") + ui

  /** Features that see more, each named in 4.1. */
  private val featureExtras = mapOf(":feature:viewer" to setOf(":core:http"))

  /** These hold no Android code, so a core can be swapped or tested on a JVM. */
  val plainModules = setOf(":core:model", ":core:api", ":core:http", ":core:db", ":core:device", ":core:sync", TEST_SUPPORT)

  fun check(module: String, edges: Collection<Edge>): List<String> {
    // The profile plugin wires bench's generated profile into the app; nothing else in app may see bench.
    if (module == ":app") {
      return edges.filter { it.to == ":bench" && it.configuration != "baselineProfile" }
        .map { "$module must not depend on :bench (${it.configuration})" } +
        edges.filter { it.to == TEST_SUPPORT && !it.configuration.startsWith("test") }
          .map { "$module must not depend on $TEST_SUPPORT (${it.configuration})" }
    }
    val mayUse = when {
      module in allowed -> allowed.getValue(module) + ":core:model"
      module.startsWith(":feature:") -> feature + featureExtras[module].orEmpty() + ":core:model"
      else -> return listOf("$module is not in ModuleGraph: add it with the modules it may see")
    }
    return edges.filter { it.to != module }.flatMap { edge ->
      buildList {
        // Test support is for tests: any module may see it through a test configuration, none through shipped code.
        val testOnly = edge.to == TEST_SUPPORT && edge.configuration.startsWith("test") ||
          edge.to in testExtras[module].orEmpty() && (edge.configuration.startsWith("test") || edge.configuration.startsWith("androidTest"))
        if (edge.to !in mayUse && !testOnly) add("$module must not depend on ${edge.to} (${edge.configuration})")
        // An `api` edge hands a module to consumers that are not allowed to see it.
        if (edge.configuration.endsWith("api", ignoreCase = true) && edge.to != ":core:model") {
          add("$module must not re-export ${edge.to} (${edge.configuration})")
        }
      }
    }.distinct()
  }

  data class Edge(val to: String, val configuration: String) : java.io.Serializable

  /** Multiplatform libraries that run on a plain JVM too, each for one module. Nothing else of their group comes with them. */
  private val plainExtras = mapOf(":core:db" to setOf("androidx.sqlite:sqlite", "androidx.sqlite:sqlite-bundled"))

  private val androidGroups = listOf("androidx.", "com.android.", "com.google.android.")

  /** [external] holds `group:name` of every declared dependency of a plain module. */
  fun checkPlainDependencies(module: String, external: Collection<String>, pluginIds: Collection<String>): List<String> =
    external.filter { dep -> dep !in plainExtras[module].orEmpty() && androidGroups.any { dep.startsWith(it) } }
      .map { "$module is a plain module and must not depend on $it" } +
      pluginIds.map { "$module is a plain module and must not apply $it" }

  /** The same for the sources, as [SourceScan.androidReferences] finds them. */
  fun checkPlainReferences(module: String, references: List<SourceScan.Hit>): List<SourceScan.Hit> =
    references.filterNot { module == ":core:db" && it.text == "androidx.sqlite" }
}
