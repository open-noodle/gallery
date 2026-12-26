package de.opennoodle.gallery.bench.host

import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.feature.editor.EditorTool
import kotlin.math.PI
import kotlin.math.sin

/**
 * The editor, opened as the app opens it: a photo of the grid in the viewer, then its Edit, the viewer staying open beneath
 * it. The live preview of colours while a slider moves, a crop frame under a finger, and quarter turns. Its photo is the server's
 * preview, decoded as the app decodes it; its server answers at once and keeps nothing. The amounts are set in code, a frame each.
 */
class EditorBench(private val app: BenchApp) {
  private val editor get() = app.editor
  private val session get() = editor.opened!!.session
  private val ready get() = session.state.value as EditorState.Ready

  fun scenes(to: ScenesBuilder) = with(to) {
    step {
      app.reset()
      pause(1000)
      tap(screen.at(.5f, .5f))
      await(2000) { app.viewer.opened != null }
      pause(1200)
      tap(app.viewerButton("bar:Edit"))
      await(3000) { (editor.opened?.session?.state?.value as? EditorState.Ready) != null }
      pause(1500)
    }
    // A finger on a slider: a new amount every frame, as a drag gives them, and one step of undo at the end.
    step {
      editor.opened!!.tool = EditorTool.Adjust
      pause(1000)
    }
    scene("editor colors", Kind.VIEWER) {
      repeat(3) { round ->
        for (frame in 0 until 90) {
          val amount = (sin(frame / 90.0 * 2 * PI) * 80).toInt().toDouble()
          session.move(ready.draft.copy(adjust = Adjust(exposure = amount, contrast = amount / 2, saturation = if (round == 1) amount else 0.0)))
          pause(16)
        }
        session.settle()
        pause(400)
      }
    }
    step {
      editor.opened!!.tool = EditorTool.Crop
      pause(1000)
    }
    scene("editor crop", Kind.VIEWER) {
      repeat(3) {
        for (frame in 0 until 60) {
          val inset = .05 + .2 * sin(frame / 60.0 * PI)
          session.move(ready.draft.cropped(CropBox(inset, inset / 2, 1 - inset / 2, 1 - inset)))
          pause(16)
        }
        session.settle()
        pause(400)
      }
    }
    scene("editor turn", Kind.TRANSITION) {
      repeat(4) {
        session.change(ready.draft.turned(1))
        pause(700)
      }
      session.change(ready.draft.flippedHorizontally())
      pause(700)
    }
    step {
      editor.close()
      pause(600)
      app.viewer.close()
      pause(600)
    }
  }
}
