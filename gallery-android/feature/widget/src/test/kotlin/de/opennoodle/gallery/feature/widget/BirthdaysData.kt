package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import java.time.ZoneOffset

/** What the Birthdays widget tests draw: the mockup's people (`specs/mockups/2026-12-15-native-widgets-ideas.html`, `#w-birthdays`). */
internal object BirthdaysData {
  /** Friday 15 January 2027, 08:00 UTC. */
  const val NOW = StatusData.NOW

  val family = id(60)
  val everyone = WidgetSource.Birthdays(null)
  val ofFamily = WidgetSource.Birthdays(WidgetSource.Birthdays.Whose.Space(family))

  val mia = WidgetSource.SpacePerson(family, id(80))
  val tom = WidgetSource.Person(id(81))

  private fun person(source: WidgetSource, name: String, born: String, spaceName: String? = null, isPet: Boolean = false, face: Boolean = true) =
    ShelfBirthday(source.identity, name, born, if (face) "face$name.jpg" else null, spaceName, isPet)

  /** Mia turns 4 today, Tom 35 tomorrow; then Ana, Rex the dog, Grandma, Leo and Kim within 30 days; Eve in June. */
  private val people = listOf(
    person(mia, "Mia", "2023-01-15", "Family"),
    person(tom, "Tom", "1992-01-16"),
    person(WidgetSource.Person(id(82)), "Ana", "1989-01-22"),
    person(WidgetSource.Person(id(83)), "Rex", "2019-01-25", isPet = true),
    person(WidgetSource.SpacePerson(family, id(84)), "Grandma", "1947-02-02", "Family", face = false),
    person(WidgetSource.Person(id(85)), "Leo", "2020-02-06"),
    person(WidgetSource.Person(id(86)), "Kim", "1985-02-10"),
    person(WidgetSource.Person(id(87)), "Eve", "1979-06-01"),
  )

  private fun shelf(list: List<ShelfBirthday>?) = ShelfContents.Ready(
    Shelf(
      NOW - 60_000, anna.local, collections = listOf(ShelfCollection("space:$family", "Family", ShelfCollection.SPACE, ShelfWriter.SPACES)),
      birthdays = list?.let { mapOf(BirthdaysPlanner.EVERYONE to it) }.orEmpty(),
    ),
  )

  val contents = shelf(people)

  /** Nobody today or tomorrow: Ana next. */
  val quiet = shelf(people.drop(2))

  /** Nobody in 30 days. */
  val nobody = shelf(people.takeLast(1))

  /** The app has not written the list yet. */
  val unwritten = shelf(null)

  fun plan(family: String, shown: ShelfContents = contents, source: WidgetSource? = everyone) = BirthdaysPlanner.plan(source, shown, family, NOW, ZoneOffset.UTC)

  /** A face for everyone who has one. */
  fun faces(): Map<String, Bitmap> = people.filter { it.face != null }.associate { it.identity to PersonData.face() }
}
