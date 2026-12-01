package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId

class DatabaseServerCache(private val db: CoreDatabase, private val now: () -> Long = System::currentTimeMillis) : ServerCache {
  override suspend fun read(account: AccountKey, key: String): String? = db.read {
    single(
      "SELECT c.value FROM server_cache c JOIN account a ON a.id = c.account WHERE a.user_id = ?1 AND a.local = ?2 AND c.key = ?3",
      account.userId, account.local, key,
    ) { it.text(0) }
  }

  override suspend fun write(account: AccountKey, key: String, value: String) = db.write {
    execute(
      "INSERT INTO server_cache VALUES (?1, ?2, ?3, ?4) " +
        "ON CONFLICT (account, key) DO UPDATE SET value = excluded.value, fetched_at = excluded.fetched_at",
      accountId(account), key, value, now(),
    )
  }

  override suspend fun clear(account: AccountKey) = db.write {
    execute(
      "DELETE FROM server_cache WHERE account = (SELECT id FROM account WHERE user_id = ?1 AND local = ?2)", account.userId, account.local,
    )
  }
}

const val PREFERENCES = "SELECT value FROM user_metadata WHERE user_id = ?1 AND key = 'preferences'"

/** The user's preferences as the server sent them. */
fun Sql.preferences(user: RemoteId): String? = single(PREFERENCES, user) { it.text(0) }
