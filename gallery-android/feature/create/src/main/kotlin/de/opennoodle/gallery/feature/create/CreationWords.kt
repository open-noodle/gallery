package de.opennoodle.gallery.feature.create

import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.ui.design.strings.S
import de.opennoodle.gallery.ui.design.strings.StringKey
import de.opennoodle.gallery.ui.design.strings.Strings

/** What creations and rules are called, the same as the web's `creation-text.ts`. */
internal val CreationWhen.words: StringKey
  get() = when (this) {
    CreationWhen.Trip -> S.creation_when_trip
    CreationWhen.Person -> S.creation_when_person
    CreationWhen.Pet -> S.creation_when_pet
    CreationWhen.Favorite -> S.creation_when_favorite
    CreationWhen.Words -> S.creation_when_words
    CreationWhen.Burst -> S.creation_when_burst
    CreationWhen.Place -> S.creation_when_place
  }

internal val CreationMake.words: StringKey
  get() = when (this) {
    CreationMake.Collage -> S.creation_make_collage
    CreationMake.Strip -> S.creation_make_strip
    CreationMake.Styled -> S.creation_make_styled
    CreationMake.ThenAndNow -> S.creation_make_then_and_now
    CreationMake.Flipbook -> S.creation_make_flipbook
    CreationMake.Film -> S.creation_make_film
  }

internal val CreationLook.words: StringKey
  get() = when (this) {
    CreationLook.None -> S.creation_look_none
    CreationLook.Golden -> S.creation_look_golden
    CreationLook.Film -> S.creation_look_film
    CreationLook.Noir -> S.creation_look_noir
    CreationLook.Lively -> S.creation_look_lively
    CreationLook.Candy -> S.creation_look_candy
  }

internal val CreationOften.words: StringKey
  get() = when (this) {
    CreationOften.Day -> S.creation_often_day
    CreationOften.Week -> S.creation_often_week
    CreationOften.Month -> S.creation_often_month
  }

private const val GOLDEN_HOUR = "golden_hour"

/** The name somebody gave their rule, or the translated one of a rule everybody has. */
internal fun Strings.nameOf(rule: CreationRule): String = when (rule.fixedKey) {
  "trip_collage" -> get(S.creation_fixed_trip_collage)
  "trip_film" -> get(S.creation_fixed_trip_film)
  GOLDEN_HOUR -> get(S.creation_fixed_golden_hour)
  "favorite_noir" -> get(S.creation_fixed_favorite_noir)
  "photo_booth" -> get(S.creation_fixed_photo_booth)
  "pet_collage" -> get(S.creation_fixed_pet_collage)
  "then_and_now" -> get(S.creation_fixed_then_and_now)
  "flipbook" -> get(S.creation_fixed_flipbook)
  // One of a later server has no name here: what it waits for says enough.
  else -> rule.name.ifEmpty { get(rule.recipe.kind.words) }
}

/** What a rule does, in one line. */
internal fun Strings.lineOf(rule: CreationRule): String {
  val recipe = rule.recipe
  val waitsFor = if (rule.fixedKey == GOLDEN_HOUR) get(S.creation_why_golden_hour) else recipe.words?.ifEmpty { null } ?: get(recipe.kind.words)
  val look = recipe.look.takeIf { it != CreationLook.None }?.let { get(it.words) }
  return listOfNotNull(waitsFor, get(recipe.make.words), look, get(rule.often.words)).joinToString(" · ")
}

fun Strings.titleOf(picture: CreationPicture): String =
  get(if (picture.make == CreationMake.Styled && picture.look != CreationLook.None) picture.look.words else picture.make.words)

/** Why this creation exists: every one says so. */
fun Strings.reasonOf(creation: Creation): String {
  val rule = creation.rule
  val reason = when {
    rule != null && rule.fixedKey == null -> get(S.creation_why_own, "name" to rule.name)
    rule?.fixedKey == GOLDEN_HOUR -> get(S.creation_why_golden_hour)
    else -> get(creation.kind.words)
  }
  return listOfNotNull(reason, creation.picture.place).joinToString(" · ")
}
