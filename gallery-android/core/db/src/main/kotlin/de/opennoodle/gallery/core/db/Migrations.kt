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
        sql.connection.prepare("PRAGMA user_version = $version").use { it.step() }
      }
    }
    sql.schemaChanged()
    if (from < upTo) {
      val broken = sql.query("PRAGMA foreign_key_check") { it.text(0) }
      check(broken.isEmpty()) { "dangling references in $broken" }
    }
  }

  companion object {
    private const val LATEST = 2

    val Core = Migrations(
      (1..LATEST).map { version ->
        {
          // From the root: in a release build this class is in another package, and a relative name would be looked up there.
          val name = "de/opennoodle/gallery/core/db/schema/$version.sql"
          checkNotNull(Migrations::class.java.getResource("/$name")) { "no $name" }.readText()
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
