package de.opennoodle.gallery.bench.host

import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.Point
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.model.RemoteId

/**
 * Today's memories in the lane at the top of the Photos tab, and the player opened from it over the shell, as the app has them. Their
 * photos are the server's previews, through the app's pipeline.
 */
class MemoriesStage(private val app: BenchApp) {
  private val stage get() = app.view

  private val first = "memory:${RemoteId(8, 0)}"

  /**
   * The first card of the lane, where it is drawn; else a card that is. Closing the player leaves the lane at the memory it showed
   * last, and a place worked out for the first card was the header's: the next pass's drags moved nothing.
   */
  internal fun card(): Point = tagged(stage, first) ?: taggedAll(stage) { it.startsWith("memory:") }.firstOrNull()
    ?: Point(stage.width * .25f, stage.resources.displayMetrics.density * 150)

  fun scenes(to: ScenesBuilder) = with(to) {
    // The tab at its top, where the lane is.
    step {
      app.reset()
      pause(2500)
      // Every pass begins at the first card, wherever the last one's player left the lane.
      repeat(8) {
        if (tagged(stage, first) == null) {
          val y = card().y
          drag(Point(stage.width * .15f, y), Point(stage.width * .85f, y), 140)
          pause(400)
        }
      }
    }
    scene("memory lane", Kind.TRANSITION) {
      repeat(3) {
        val y = card().y
        drag(Point(stage.width * .8f, y), Point(stage.width * .2f, y), 140)
        pause(700)
        drag(Point(stage.width * .2f, y), Point(stage.width * .8f, y), 140)
        pause(700)
      }
    }
    step { pause(800) }
    scene("memory open", Kind.TRANSITION) {
      repeat(3) {
        tap(card())
        pause(900)
        drag(screen.at(.5f, .35f), screen.at(.55f, .75f), 220)
        pause(900)
      }
    }
    step {
      tap(card())
      pause(1500)
    }
    // Two photos by themselves, then by taps.
    scene("memory play", Kind.VIEWER) {
      pause(10_500)
      repeat(5) {
        tap(screen.at(.8f, .5f))
        pause(450)
      }
    }
    scene("memory drag", Kind.VIEWER) {
      repeat(2) {
        drag(screen.at(.85f, .5f), screen.at(.15f, .5f), 250)
        pause(700)
        drag(screen.at(.5f, .4f), screen.at(.5f, .44f), 500)
        pause(600)
        drag(screen.at(.15f, .5f), screen.at(.85f, .5f), 250)
        pause(700)
      }
    }
    scene("memory back", Kind.TRANSITION) {
      back(commit = false, ms = 350)
      pause(700)
      back(commit = true, ms = 250)
      pause(1200)
    }
    step {
      // Closed as a person closes it, should the back have left it open.
      if (app.memories.play != null) back(commit = true, ms = 250)
      pause(800)
    }
  }
}
