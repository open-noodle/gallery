package de.opennoodle.gallery.core.model.create

import kotlinx.serialization.Serializable

/** What the server understood of a sentence, and the photos that fit it. [title] is empty when nothing was understood. */
@Serializable
data class Described(val title: String, val parts: List<DescribedPart>, val photos: List<CreatePhoto>)

enum class DescribedKind(val id: String) {
  Person("person"),
  Place("place"),
  Time("time"),
  Favorite("favorite"),
  Search("search"),
}

/**
 * [text] are the words it was found in and [label] what they were taken for. [options] are the people it could be, when there is more
 * than one.
 */
@Serializable
data class DescribedPart(
  val kind: DescribedKind,
  val text: String,
  val label: String,
  val isUsed: Boolean = true,
  val options: List<String> = emptyList(),
)
