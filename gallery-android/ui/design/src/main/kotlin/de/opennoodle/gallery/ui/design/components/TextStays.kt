package de.opennoodle.gallery.ui.design.components

import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/** What is written and selected here stays here: see [TextStays]. A window of its own asks this, as every [Sheet] does. */
val LocalTextStays = staticCompositionLocalOf { false }

/**
 * While [on], for the details of a locked photo: words typed or selected in [content] do not leave it. The menu over a selection has no
 * other app and no copying in it, what a keyboard's shortcut copies can be pasted only here, the keyboard is asked not to learn, and a
 * draft goes into no saved state, so that it does not survive a turn either.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TextStays(on: Boolean, content: @Composable () -> Unit) {
  if (!on) return content()
  val phone = LocalClipboard.current
  val own = remember(phone) { OwnClipboard(phone) }
  InterceptPlatformTextInput(Unlearned) {
    // A dialog sets these three anew, so this is not enough for one that is opened from within.
    CompositionLocalProvider(LocalTextStays provides true, LocalClipboard provides own, LocalSaveableStateRegistry provides null) {
      Box(Modifier.filterTextContextMenuComponents { it.key in HARMLESS }, propagateMinConstraints = true) { content() }
    }
  }
}

/** Whatever else there is, now or later, may be another app. */
private val HARMLESS = setOf(TextContextMenuKeys.PasteKey, TextContextMenuKeys.SelectAllKey)

private class OwnClipboard(private val phone: Clipboard) : Clipboard by phone {
  private var own: ClipEntry? = null

  override suspend fun getClipEntry() = own ?: phone.getClipEntry()

  override suspend fun setClipEntry(clipEntry: ClipEntry?) {
    own = clipEntry
  }
}

@OptIn(ExperimentalComposeUiApi::class)
private val Unlearned = PlatformTextInputInterceptor { request, next ->
  next.startInputMethod(
    PlatformTextInputMethodRequest { info ->
      request.createInputConnection(info).also { info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
    },
  )
}
