#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Undo and redo, in the middle of the editor's bar whichever tool is open.
struct StepButtons: View {
  let model: EditorModel
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    HStack(spacing: 4) {
      Button { move { model.undo() } } label: { icon(S.undo, "arrow.uturn.backward") }
        .disabled(!model.canUndo)
        .keyboardShortcut("z", modifiers: .command)
        .accessibilityIdentifier("editor-undo")
      Button { move { model.redo() } } label: { icon(S.redo, "arrow.uturn.forward") }
        .disabled(!model.canRedo)
        .keyboardShortcut("z", modifiers: [.command, .shift])
        .accessibilityIdentifier("editor-redo")
    }
  }

  private func move(_ act: () -> Void) { withAnimation(policy.move(Motion.photo)) { act() } }

  private func icon(_ title: StringKey, _ symbol: String) -> some View {
    Image(systemName: symbol).frame(minWidth: 40, minHeight: 44).contentShape(Rectangle()).accessibilityLabel(tr(title))
  }
}
#endif
