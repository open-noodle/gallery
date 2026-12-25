package de.opennoodle.gallery.buildlogic

import de.opennoodle.gallery.buildlogic.ModuleGraph.Edge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleGraphTest {
  private fun problems(module: String, vararg to: String) = ModuleGraph.check(module, to.map { Edge(it, "implementation") })

  @Test
  fun `the edges of 4_1 pass`() {
    for ((module, uses) in mapOf(
      ":core:api" to listOf(":core:model"),
      ":core:http" to listOf(":core:api", ":core:model"),
      ":core:rest" to listOf(":core:http"),
      ":core:sync" to listOf(":core:http", ":core:db"),
      ":ui:timeline" to listOf(":core:api", ":ui:motion"),
      ":ui:map" to listOf(":core:api", ":ui:design", ":ui:motion"),
      ":ui:editing" to listOf(":core:rest", ":ui:design", ":ui:motion"),
      ":feature:create" to listOf(":core:api", ":core:rest", ":ui:design", ":ui:editing", ":ui:motion"),
      ":feature:places" to listOf(":core:api", ":core:image", ":ui:map"),
      ":feature:connect" to listOf(":core:api", ":core:rest", ":core:image", ":core:backup", ":ui:design", ":ui:motion"),
      ":feature:viewer" to listOf(":core:http"),
      ":app" to listOf(":core:db", ":core:sync", ":feature:connect"),
      ":bench" to listOf(":app"),
    )) assertEquals(module, emptyList<String>(), problems(module, *uses.toTypedArray()))
  }

  @Test
  fun `any other edge fails and names both ends`() {
    for ((module, uses) in listOf(
      ":feature:connect" to ":core:db",
      ":feature:connect" to ":core:sync",
      ":feature:connect" to ":core:http",
      ":feature:connect" to ":feature:viewer",
      ":core:model" to ":core:api",
      ":core:api" to ":core:http",
      ":core:http" to ":core:rest",
      ":core:db" to ":core:http",
      ":core:backup" to ":core:db",
      ":core:backup" to ":core:rest",
      ":core:image" to ":core:media",
      ":core:sync" to ":core:rest",
      ":ui:timeline" to ":core:db",
      ":ui:design" to ":core:api",
      ":ui:motion" to ":ui:design",
      ":ui:map" to ":core:image",
      ":ui:editing" to ":core:image",
      ":ui:editing" to ":feature:editor",
      ":ui:timeline" to ":ui:map",
      ":ui:timeline" to ":feature:connect",
      ":app" to ":bench",
    )) {
      val found = problems(module, uses)
      assertEquals("$module -> $uses", 1, found.size)
      assertTrue(found.single(), module in found.single() && uses in found.single())
    }
  }

  @Test
  fun `a test or debug edge counts like any other`() {
    val found = ModuleGraph.check(":feature:connect", listOf(Edge(":core:db", "testImplementation")))
    assertEquals(listOf(":feature:connect must not depend on :core:db (testImplementation)"), found)
  }

  @Test
  fun `the harness reaches the app in debug and benchmark builds only`() {
    for (configuration in listOf("debugImplementation", "benchmarkReleaseImplementation")) {
      assertEquals(emptyList<String>(), ModuleGraph.check(":app", listOf(Edge(":bench:probe", configuration))))
    }
    for (configuration in listOf("implementation", "releaseImplementation", "nonMinifiedReleaseImplementation", "runtimeOnly", "api")) {
      assertEquals(
        listOf(":app must not depend on :bench:probe ($configuration)"),
        ModuleGraph.check(":app", listOf(Edge(":bench:probe", configuration))),
      )
    }
    assertEquals(1, ModuleGraph.check(":app", listOf(Edge(":bench:host", "debugImplementation"))).size)
    assertEquals(1, problems(":feature:connect", ":bench:probe").size)
    assertEquals(emptyList<String>(), problems(":bench:host", ":bench:probe"))
  }

  @Test
  fun `any module may time its pure code in its own tests, and only there`() {
    for (module in listOf(":core:http", ":ui:timeline", ":feature:connect", ":app")) {
      assertEquals(emptyList<String>(), ModuleGraph.check(module, listOf(Edge(":bench:pure", "testImplementation"))))
      assertEquals(1, ModuleGraph.check(module, listOf(Edge(":bench:pure", "implementation"))).size)
    }
  }

  @Test
  fun `a benchmark may measure the modules that draw`() {
    assertEquals(emptyList<String>(), problems(":bench:host", ":bench:probe", ":ui:timeline", ":ui:design", ":ui:motion"))
    assertEquals(1, problems(":bench:host", ":core:db").size)
  }

  @Test
  fun `the fixture module is test support, seen only from test configurations and seeing only core model`() {
    assertEquals(emptyList<String>(), problems(":testing:fixtures", ":core:model"))
    for (hidden in listOf(":core:sync", ":core:http", ":ui:timeline", ":app")) {
      assertEquals(hidden, 1, problems(":testing:fixtures", hidden).size)
    }
    for (module in listOf(":core:sync", ":core:http", ":ui:timeline", ":feature:connect", ":core:model")) {
      assertEquals(module, emptyList<String>(), ModuleGraph.check(module, listOf(Edge(":testing:fixtures", "testImplementation"))))
      assertEquals(
        module,
        listOf("$module must not depend on :testing:fixtures (implementation)"),
        ModuleGraph.check(module, listOf(Edge(":testing:fixtures", "implementation"))),
      )
    }
    assertEquals(
      1,
      ModuleGraph.check(":app", listOf(Edge(":testing:fixtures", "releaseImplementation"))).size,
    )
  }

  @Test
  fun `the device index and the uploader are tested against the real database, which nothing that ships sees`() {
    val edges = listOf(":core:device" to ":core:db", ":core:media" to ":core:db", ":core:media" to ":core:device") +
      listOf(":core:db", ":core:device", ":core:sync").map { ":core:backup" to it } +
      listOf(":core:sync" to ":core:rest")
    for ((module, other) in edges) {
      for (configuration in listOf("testImplementation", "androidTestImplementation")) {
        assertEquals(emptyList<String>(), ModuleGraph.check(module, listOf(Edge(other, configuration))))
      }
      assertEquals(1, ModuleGraph.check(module, listOf(Edge(other, "implementation"))).size)
    }
    assertEquals(1, ModuleGraph.check(":core:rest", listOf(Edge(":core:db", "testImplementation"))).size)
    for (module in listOf(":core:device", ":core:backup")) assertTrue(module in ModuleGraph.plainModules)
  }

  @Test
  fun `the conformance suite knows a core by its ports only, and is seen only from tests`() {
    assertEquals(emptyList<String>(), problems(":testing:conformance", ":core:api"))
    for (hidden in listOf(":core:sync", ":core:db", ":core:http")) assertEquals(hidden, 1, problems(":testing:conformance", hidden).size)
    assertEquals(emptyList<String>(), ModuleGraph.check(":core:sync", listOf(Edge(":testing:conformance", "testImplementation"))))
    assertEquals(1, ModuleGraph.check(":core:sync", listOf(Edge(":testing:conformance", "implementation"))).size)
    assertEquals(1, ModuleGraph.check(":app", listOf(Edge(":testing:conformance", "implementation"))).size)
  }

  @Test
  fun `the fixture module holds no Android code`() {
    assertEquals(
      listOf(":testing:fixtures is a plain module and must not depend on androidx.core:core"),
      ModuleGraph.checkPlainDependencies(":testing:fixtures", listOf("androidx.core:core"), emptyList()),
    )
    assertTrue(":testing:fixtures" in ModuleGraph.plainModules)
  }

  @Test
  fun `only core model may be re-exported`() {
    assertEquals(emptyList<String>(), ModuleGraph.check(":core:api", listOf(Edge(":core:model", "api"))))
    assertEquals(
      listOf(":core:rest must not re-export :core:http (api)"),
      ModuleGraph.check(":core:rest", listOf(Edge(":core:http", "api"))),
    )
  }

  @Test
  fun `a module nobody listed fails even with no edges`() {
    assertEquals(1, problems(":core:surprise").size)
  }

  @Test
  fun `plain modules take no Android dependency or plugin`() {
    assertEquals(
      emptyList<String>(),
      ModuleGraph.checkPlainDependencies(":core:http", listOf("com.squareup.okhttp3:okhttp"), emptyList()),
    )
    assertEquals(
      listOf(
        ":core:http is a plain module and must not depend on androidx.core:core",
        ":core:http is a plain module and must not apply com.android.library",
      ),
      ModuleGraph.checkPlainDependencies(":core:http", listOf("androidx.core:core"), listOf("com.android.library")),
    )
  }

  @Test
  fun `only core db may use SQLite's own library, and only that of AndroidX`() {
    val sqlite = listOf("androidx.sqlite:sqlite", "androidx.sqlite:sqlite-bundled")
    for (module in listOf(":core:db", ":core:backup")) assertEquals(emptyList<String>(), ModuleGraph.checkPlainDependencies(module, sqlite, emptyList()))
    for (module in ModuleGraph.plainModules - ":core:db" - ":core:backup") {
      assertEquals(module, sqlite.map { "$module is a plain module and must not depend on $it" },
        ModuleGraph.checkPlainDependencies(module, sqlite, emptyList()))
    }
    for (other in listOf("androidx.sqlite:sqlite-framework", "androidx.sqlite:sqlite-ktx", "androidx.room3:room3-runtime", "androidx.core:core")) {
      assertEquals(
        listOf(":core:db is a plain module and must not depend on $other"),
        ModuleGraph.checkPlainDependencies(":core:db", listOf(other), emptyList()),
      )
    }
  }

  @Test
  fun `the sources of core db may name it too, and no other Android package`() {
    val references = SourceScan.androidReferences("import androidx.sqlite.SQLiteDriver\nimport androidx.core.content.X\nimport android.os.Build")
    assertEquals(listOf(2, 3), ModuleGraph.checkPlainReferences(":core:db", references).map { it.line })
    assertEquals(listOf(1, 2, 3), ModuleGraph.checkPlainReferences(":core:http", references).map { it.line })
  }
}
