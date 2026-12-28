package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.editor.Signature
import de.opennoodle.gallery.core.rest.editor.StickerCalls
import de.opennoodle.gallery.core.rest.editor.StickerMemory
import de.opennoodle.gallery.core.rest.editor.StickerServer
import de.opennoodle.gallery.ui.editing.MarkupKept

/** On this device only. A signature is of whoever is signed in, stickers are of everybody. */
class AppMarkupKept(private val core: AppCore) : MarkupKept {
  private val session get() = (core.sessions.state.value as? SessionState.Active)?.session
  private val user get() = session?.account?.userId?.toString()

  override var signature: Signature?
    get() = user?.let(core.appSettings.state.value::signatureFor)?.let(Signature::of)
    set(value) {
      val by = user ?: return
      core.appSettings.change { it.copy(signature = value?.text, signatureOf = by) }
    }

  override var stickers: StickerMemory
    get() = StickerMemory.of(core.appSettings.state.value.stickers)
    set(value) = core.appSettings.change { it.copy(stickers = value.text) }

  /** On the server, for whoever is signed in. */
  override val own: StickerCalls?
    get() = session?.let { by ->
      StickerServer(core.connection.transport(by)) { id -> core.connection.picture(by, listOf("stickers", id), emptyList(), STICKER_LIMIT) }
    }

  private companion object {
    const val STICKER_LIMIT = 4 * 1024 * 1024
  }
}
