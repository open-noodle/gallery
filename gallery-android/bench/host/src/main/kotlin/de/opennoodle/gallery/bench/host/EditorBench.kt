package de.opennoodle.gallery.bench.host

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import de.opennoodle.gallery.bench.probe.Kind
import de.opennoodle.gallery.bench.probe.ScenesBuilder
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.editor.Adjust
import de.opennoodle.gallery.core.rest.editor.CropBox
import de.opennoodle.gallery.core.rest.editor.EditAction
import de.opennoodle.gallery.core.rest.editor.EditCalls
import de.opennoodle.gallery.core.rest.editor.EditSession
import de.opennoodle.gallery.core.rest.editor.EditTools
import de.opennoodle.gallery.core.rest.editor.EditedPhoto
import de.opennoodle.gallery.core.rest.editor.EditorState
import de.opennoodle.gallery.core.rest.editor.PhotoSize
import de.opennoodle.gallery.core.rest.editor.Trim
import de.opennoodle.gallery.feature.editor.EditorClip
import de.opennoodle.gallery.feature.editor.EditorOverlay
import de.opennoodle.gallery.feature.editor.EditorPorts
import de.opennoodle.gallery.feature.editor.EditorStage
import de.opennoodle.gallery.ui.design.strings.ProvideStrings
import de.opennoodle.gallery.ui.design.strings.rememberStringsLoader
import de.opennoodle.gallery.ui.design.theme.GalleryTheme
import de.opennoodle.gallery.ui.motion.ProvideMotionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.math.PI
import kotlin.math.sin

/**
 * The editor in place of the grid (slice 34): the live preview of colours while a slider moves, a crop frame under a finger, and
 * quarter turns. Its photo is a busy picture as large as the editor draws them; its server answers at once and keeps nothing.
 */
class EditorBench(private val activity: ComponentActivity, private val stage: FrameLayout, private val grid: View) {
  private var view: ComposeView? = null
  private var scope: CoroutineScope? = null
  private var editor: EditorStage? = null

  private val picture by lazy {
    val (w, h) = 2048 to 1536
    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bitmap ->
      val canvas = Canvas(bitmap)
      canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.rgb(40, 90, 160), Color.rgb(230, 180, 90), Shader.TileMode.CLAMP) })
      val dot = Paint()
      for (i in 0 until 6000) {
        dot.color = Color.HSVToColor(180, floatArrayOf((i * 37 % 360).toFloat(), .6f, .8f))
        canvas.drawCircle((i * 7919 % w).toFloat(), (i * 104729L % h).toFloat(), 3f + i % 13, dot)
      }
    }
  }

  private object Server : EditCalls {
    override suspend fun photo(id: RemoteId) = EditedPhoto(PhotoSize(4032, 3024), false, null)
    override suspend fun edits(id: RemoteId) = emptyList<EditAction>()
    override suspend fun saveEdits(id: RemoteId, actions: List<EditAction>) = Unit
    override suspend fun adjust(id: RemoteId) = Adjust.Neutral
    override suspend fun saveAdjust(id: RemoteId, adjust: Adjust) = Unit
    override suspend fun trim(id: RemoteId): Trim? = null
    override suspend fun saveTrim(id: RemoteId, trim: Trim) = Unit
  }

  private inner class Ports : EditorPorts {
    override val online = MutableStateFlow(true)
    override fun session(photo: RemoteId, tools: EditTools, kept: EditSession.Kept?, scope: CoroutineScope) = EditSession(photo, tools, Server, emptyFlow(), scope, kept)
    override suspend fun picture(photo: RemoteId, longest: Int): Bitmap = picture
    override fun clip(photo: RemoteId): EditorClip? = null
    override fun saved(photo: RemoteId) = Unit
  }

  fun show() {
    picture
    grid.visibility = View.GONE
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { this.scope = it }
    val editor = EditorStage(scope, Ports()).also { this.editor = it }
    editor.open(RemoteId(34, 1), EditTools(transforms = true, adjust = true))
    view = ComposeView(activity).also {
      stage.addView(it)
      it.setContent { ProvideStrings(rememberStringsLoader()) { ProvideMotionPolicy { GalleryTheme { EditorOverlay(editor, {}) } } } }
    }
  }

  fun hide() {
    view?.let(stage::removeView)
    view = null
    editor?.close()
    scope?.cancel()
    grid.visibility = View.VISIBLE
  }

  private val session get() = editor!!.opened!!.session
  private val ready get() = session.state.value as EditorState.Ready

  fun scenes(to: ScenesBuilder) = with(to) {
    step {
      show()
      pause(2500)
    }
    // A finger on a slider: a new amount every frame, as a drag gives them, and one step of undo at the end.
    step {
      editor!!.opened!!.tool = 1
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
      editor!!.opened!!.tool = 0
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
    step { hide() }
  }
}
