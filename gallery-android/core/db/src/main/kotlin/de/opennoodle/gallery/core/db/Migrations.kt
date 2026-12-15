package de.opennoodle.gallery.core.db

/** Numbered scripts; `user_version` says which have run. A script that has shipped is never edited: add the next one. */
class Migrations internal constructor(internal val scripts: List<() -> String>) {
  val latest: Int get() = scripts.size

  internal suspend fun run(sql: Sql, upTo: Int = latest) {
    val from = sql.long("PRAGMA user_version").toInt()
    if (from > latest) throw NewerDatabaseException(from, latest)
    for (version in from + 1..upTo) {
      sql.transaction("BEGIN EXCLUSIVE") {
        statements(scripts[version - 1]()).forEach { sql.connection.prepare(it).use { s -> s.step() } }
        // Before the version is: a step that leaves a dangling reference is rolled back, and fails again at the next start.
        val broken = sql.connection.prepare("PRAGMA foreign_key_check").use { s -> buildList { while (s.step()) add(s.getText(0)) } }
        check(broken.isEmpty()) { "dangling references in $broken after schema/$version" }
        sql.connection.prepare("PRAGMA user_version = $version").use { it.step() }
      }
    }
    sql.schemaChanged()
  }

  companion object {
    private const val LATEST = 10

    val Core = Migrations(
      (1..LATEST).map { version ->
        {
          // The whole path: R8 moves classes to other packages, and files stay where they are.
          val path = "/de/opennoodle/gallery/core/db/schema/$version.sql"
          checkNotNull(Migrations::class.java.getResource(path)) { "no schema/$version.sql" }.readText()
        }
      },
    )

    /** One connection call runs one statement. Semicolons inside literals or trigger bodies do not end one. */
    internal fun statements(script: String): List<String> {
      val out = mutableListOf<String>()
      val current = StringBuilder()
      var trigger = false
      for (line in script.lineSequence()) {
        val code = line.substringBefore("--").trimEnd()
        if (code.isBlank()) continue
        if (current.isEmpty()) trigger = code.trimStart().startsWith("CREATE TRIGGER", ignoreCase = true)
        current.append(code).append('\n')
        if (code.endsWith(';') && (!trigger || code.trim().equals("END;", ignoreCase = true))) {
          out += current.toString().trim().removeSuffix(";")
          current.clear()
        }
      }
      require(current.isBlank()) { "unfinished statement: $current" }
      return out
    }
  }
}

/** The app was downgraded. The caller decides: remote data can be dropped and synced again, device choices cannot. */
class NewerDatabaseException(val found: Int, val known: Int) :
  Exception("the database has version $found and this app knows $known")
