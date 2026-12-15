package de.opennoodle.gallery.feature.widget

import de.opennoodle.gallery.core.model.RemoteId

/**
 * What a widget is about, by its identity: one string, the same in the shelf, the widget state and the shared fixtures
 * (`specs/2026-12-15-native-widgets-design.md`, "The model: source × view"; iOS `WidgetSource`). An identity this version does not
 * know reads as [Unknown], which a widget shows as not found, never as another source.
 */
sealed interface WidgetSource {
  data object All : WidgetSource
  data object Favorites : WidgetSource
  data object Memories : WidgetSource
  data class Album(val id: RemoteId) : WidgetSource
  data class Space(val id: RemoteId) : WidgetSource

  /** Every Space the viewer is in. */
  data object Spaces : WidgetSource
  data class Person(val id: RemoteId) : WidgetSource
  data class SpacePerson(val space: RemoteId, val person: RemoteId) : WidgetSource

  /** Whose birthdays: everyone's the People page shows (null), the favorites', or one Space's. */
  data class Birthdays(val of: Whose?) : WidgetSource {
    sealed interface Whose {
      data object Favorites : Whose
      data class Space(val id: RemoteId) : Whose
    }
  }

  /** This phone's backup. */
  data object Backup : WidgetSource
  data object Cleanup : WidgetSource
  data object Feed : WidgetSource

  /** Reserved (Batch 4). */
  data class Place(val name: String) : WidgetSource
  data class Unknown(val text: String) : WidgetSource

  val identity: String
    get() = when (this) {
      All -> "all"
      Favorites -> "favorites"
      Memories -> "memories"
      is Album -> "album:$id"
      is Space -> "space:$id"
      Spaces -> "spaces"
      is Person -> "person:$id"
      is SpacePerson -> "space-person:$space:$person"
      is Birthdays -> when (val whose = of) {
        null -> "birthdays"
        Birthdays.Whose.Favorites -> "birthdays:favorites"
        is Birthdays.Whose.Space -> "birthdays:space:${whose.id}"
      }
      Backup -> "backup"
      Cleanup -> "cleanup"
      Feed -> "feed"
      is Place -> "place:$name"
      is Unknown -> text
    }

  /** Whether it has a set of photos on the shelf, named by its [identity]. */
  val hasPhotoSet: Boolean
    get() = when (this) {
      All, Favorites, Memories, is Album, is Space, is Person, is SpacePerson -> true
      Spaces, is Birthdays, Backup, Cleanup, Feed, is Place, is Unknown -> false
    }

  /** The family of the collections a widget can be set to it in; null for a source that is none. */
  val family: String?
    get() = when (this) {
      is Album -> ShelfCollection.ALBUM
      is Space -> ShelfCollection.SPACE
      is Person, is SpacePerson -> ShelfCollection.PERSON
      else -> null
    }

  companion object {
    fun of(identity: String): WidgetSource = parse(identity) ?: Unknown(identity)

    /** A widget's stored setting: `all`, `favorites`, the bare id of an album (as the first widgets stored it), or an identity. */
    fun entity(id: String): WidgetSource {
      val album = RemoteId.parse(id)
      return if (album != null && album.toString() == id.lowercase()) Album(album) else of(id)
    }

    private fun parse(text: String): WidgetSource? {
      when (text) {
        "all" -> return All
        "favorites" -> return Favorites
        "memories" -> return Memories
        "spaces" -> return Spaces
        "birthdays" -> return Birthdays(null)
        "birthdays:favorites" -> return Birthdays(Birthdays.Whose.Favorites)
        "backup" -> return Backup
        "cleanup" -> return Cleanup
        "feed" -> return Feed
      }
      val colon = text.indexOf(':').takeIf { it >= 0 } ?: return null
      val rest = text.substring(colon + 1)
      return when (text.substring(0, colon)) {
        "album" -> id(rest)?.let(::Album)
        "space" -> id(rest)?.let(::Space)
        "person" -> id(rest)?.let(::Person)
        "space-person" -> {
          val parts = rest.split(':')
          if (parts.size != 2) return null
          SpacePerson(id(parts[0]) ?: return null, id(parts[1]) ?: return null)
        }
        "birthdays" -> if (rest.startsWith("space:")) id(rest.removePrefix("space:"))?.let { Birthdays(Birthdays.Whose.Space(it)) } else null
        "place" -> rest.takeIf { it.isNotEmpty() }?.let(::Place)
        else -> null
      }
    }

    private fun id(text: String) = RemoteId.parse(text)
  }
}

/** The source a widget's stored choice is of. */
val PhotoChoice.source: WidgetSource
  get() = when (this) {
    PhotoChoice.All -> WidgetSource.All
    PhotoChoice.Favorites -> WidgetSource.Favorites
    is PhotoChoice.Album -> WidgetSource.Album(id)
    is PhotoChoice.Space -> WidgetSource.Space(id)
    PhotoChoice.Spaces -> WidgetSource.Spaces
    is PhotoChoice.Person -> WidgetSource.Person(id)
    is PhotoChoice.SpacePerson -> WidgetSource.SpacePerson(space, id)
    is PhotoChoice.Birthdays -> WidgetSource.Birthdays(of)
    is PhotoChoice.Unknown -> WidgetSource.Unknown(raw.toString())
  }

/** The choice a widget stores for [this]; null for a source no widget can be set to. */
val WidgetSource.choice: PhotoChoice?
  get() = when (this) {
    WidgetSource.All -> PhotoChoice.All
    WidgetSource.Favorites -> PhotoChoice.Favorites
    is WidgetSource.Album -> PhotoChoice.Album(id)
    is WidgetSource.Space -> PhotoChoice.Space(id)
    WidgetSource.Spaces -> PhotoChoice.Spaces
    is WidgetSource.Person -> PhotoChoice.Person(id)
    is WidgetSource.SpacePerson -> PhotoChoice.SpacePerson(space, person)
    is WidgetSource.Birthdays -> PhotoChoice.Birthdays(of)
    else -> null
  }

/**
 * A photo frame's place in its photos: the order's [seed], when its sequence began ([start], epoch milliseconds) and how far it was
 * moved ([offset]). Kept per kind, source and size, as on iOS, whose widgets have no id of their own: two widgets alike share it.
 */
@kotlinx.serialization.Serializable
data class WidgetState(
  /** 64 bits, read as unsigned; below 2^53 when made here, so that any JSON reader keeps it exactly. */
  val seed: Long,
  val start: Long,
  val offset: Int = 0,
) {
  companion object {
    fun newSeed(random: kotlin.random.Random = kotlin.random.Random): Long = random.nextLong(0, 1L shl 53)
  }
}

/** [family] is the system's name of the size: `systemSmall`, `systemMedium`, `systemLarge` (the iOS families Android's sizes map to). */
data class WidgetStateKey(val kind: String, val identity: String, val family: String) {
  val text: String get() = "$kind|$identity|$family"
}
