package de.opennoodle.gallery.core.db

// The vocabulary of World for albums and spaces as lists show them.

suspend fun World.user(name: String) = db.write { upsert(RemoteTable.User, id(name), name, "$name@test.local", true, 7L, "pink") }

suspend fun World.albumUser(album: String, user: String, role: String) = db.write { upsert(RemoteTable.RemoteAlbumUser, id(album), id(user), role) }

/** With its owner, who is a user. */
suspend fun World.ownedAlbum(name: String, owner: String = viewer, vararg assets: String) {
  user(owner)
  remoteAlbum(name, *assets)
  albumUser(name, owner, "owner")
}

suspend fun World.albumRow(
  name: String, title: String = name, description: String = "", created: String = World.NOON, updated: String = World.NOON, cover: String? = null, activity: Boolean = true,
  order: String = "desc",
) = db.write {
  upsert(RemoteTable.RemoteAlbum, id(name), title, description, World.millis(created), World.millis(updated), cover?.let(::id), activity, false, order)
}

suspend fun World.space(
  name: String, createdBy: String = viewer, title: String = name, color: String? = null, cover: String? = null, activity: Long? = null, people: Boolean = true,
) = db.write {
  upsert(RemoteTable.SharedSpace, id(name), title, "about $name", color, id(createdBy), cover?.let(::id), 30, people, true, activity, 1L, 2L)
}

suspend fun World.spaceAlbum(
  name: String, title: String = name, description: String? = null, cover: String? = null, created: String = World.NOON, updated: String = World.NOON,
) = db.write {
  upsert(RemoteTable.SharedSpaceAlbum, id(name), title, description, cover?.let(::id), World.millis(created), World.millis(updated), true, "asc")
}

suspend fun World.link(space: String, album: String, shown: Boolean = true, folder: String? = null, at: String = World.NOON) =
  db.write { upsert(RemoteTable.SharedSpaceAlbumLink, id(space), id(album), shown, folder?.let(::id), null, World.millis(at), World.millis(at)) }

suspend fun World.folder(name: String, space: String, parent: String? = null, title: String = name) =
  db.write { upsert(RemoteTable.SharedSpaceAlbumFolder, id(name), id(space), parent?.let(::id), title, 0L, 0L) }
