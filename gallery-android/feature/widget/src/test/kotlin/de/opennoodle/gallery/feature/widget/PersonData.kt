package de.opennoodle.gallery.feature.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import de.opennoodle.gallery.core.model.RemoteId
import java.time.ZoneOffset

/** What the person widget tests draw: the mockup's people (`specs/mockups/2026-12-15-native-widgets-ideas.html`, `#w-person`). */
internal object PersonData {
  /** Friday 15 January 2027, 08:00 UTC. */
  const val NOW = StatusData.NOW

  val mia = WidgetSource.Person(id(80))
  val ana = WidgetSource.SpacePerson(id(60), id(81))
  val tom = WidgetSource.Person(id(82))
  val noa = WidgetSource.Person(id(83))
  val ben = WidgetSource.Person(id(84))
  val nobody = WidgetSource.Person(id(85))

  private fun recent(source: WidgetSource, vararg ns: Int) = ns.map { ShelfPhoto(id(it), "$it.jpg", ShelfWriter.linkOf(source, id(it))) }

  val contents = ShelfContents.Ready(
    Shelf(
      NOW - 60_000, anna.local,
      collections = listOf(mia, ana, tom, noa, ben, nobody).zip(listOf("Mia", "Ana", "Tom", "Noa", "Ben", "Zoe")).map { (source, name) ->
        ShelfCollection(source.identity, name, ShelfCollection.PERSON, ShelfWriter.PEOPLE)
      },
      facts = mapOf(
        // Tuesday, in four days: she turns 4.
        mia.identity to ShelfFacts("Mia", count = 342, birthDate = "2023-01-19", addedThisWeek = 12, face = ShelfWriter.faceOf(mia.id, 1), recent = recent(mia, 101, 102, 103, 104)),
        ana.identity to ShelfFacts("Ana", count = 58, birthDate = "1990-06-01", addedThisWeek = 0, face = ShelfWriter.faceOf(ana.person, null), recent = recent(ana, 201, 202, 203)),
        tom.identity to ShelfFacts("Tom", count = 120, birthDate = "1980-01-15", addedThisWeek = 1, face = ShelfWriter.faceOf(tom.id, null), recent = recent(tom, 301, 302)),
        noa.identity to ShelfFacts("Noa", count = 9, birthDate = "--01-16", face = ShelfWriter.faceOf(noa.id, null), recent = recent(noa, 401)),
        ben.identity to ShelfFacts("Ben", count = 5, recent = recent(ben, 501, 502)),
        nobody.identity to ShelfFacts("Zoe", count = 0, recent = emptyList()),
      ),
    ),
  )

  fun plan(source: WidgetSource?, family: String, shown: ShelfContents = contents) = PersonPlanner.plan(source, shown, family, NOW, ZoneOffset.UTC)

  /** Every photo's picture and a face, each its own colours; no face for Ben, who has none. */
  fun pictures(source: WidgetSource?, family: String): PersonPictures {
    val plan = plan(source, family)
    val photos = (101..104) + (201..203) + (301..302) + listOf(401, 501, 502)
    val all = photos.associate { n -> id(n) to gradient(n, 160) }
    return PersonPictures(face = plan.face?.let { face() }, photos = all, backdrop = plan.backdrop?.let { blurred(all.getValue(it.id)) })
  }

  /** A face, roughly: skin on a warm background, hair on top. */
  fun face(): Bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { out ->
    val canvas = Canvas(out)
    canvas.drawColor(Color.rgb(246, 201, 176))
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = Color.rgb(78, 130, 243)
    canvas.drawCircle(80f, 190f, 70f, paint)
    paint.color = Color.rgb(233, 180, 143)
    canvas.drawCircle(80f, 72f, 38f, paint)
    paint.color = Color.rgb(107, 62, 38)
    canvas.drawArc(42f, 30f, 118f, 100f, 180f, 180f, true, paint)
  }

  private fun gradient(n: Int, side: Int): Bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also { out ->
    val colors = PALETTE[n % PALETTE.size]
    Canvas(out).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, side.toFloat(), side.toFloat(), colors, null, Shader.TileMode.CLAMP) })
  }

  private val PALETTE = arrayOf(
    intArrayOf(Color.rgb(250, 200, 120), Color.rgb(200, 90, 60)), intArrayOf(Color.rgb(170, 220, 230), Color.rgb(30, 90, 120)),
    intArrayOf(Color.rgb(250, 220, 230), Color.rgb(200, 110, 140)), intArrayOf(Color.rgb(200, 230, 180), Color.rgb(60, 110, 60)),
  )

  fun idOf(n: Int): RemoteId = id(n)
}
