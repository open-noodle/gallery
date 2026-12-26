#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// Undo, redo and the list of every step, in the middle of the editor's bar.
struct StepButtons: View {
  @Bindable var model: EditorModel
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
      Button { model.showsHistory = true } label: { icon(S.editor_history, "clock.arrow.circlepath") }
        .disabled(model.isSaving)
        .accessibilityIdentifier("editor-history")
    }
    .sheet(isPresented: $model.showsHistory) { HistorySheet(model: model) }
  }

  private func move(_ act: () -> Void) { withAnimation(policy.move(Motion.photo)) { act() } }

  private func icon(_ title: StringKey, _ symbol: String) -> some View {
    Image(systemName: symbol).frame(minWidth: 40, minHeight: 44).contentShape(Rectangle()).accessibilityLabel(tr(title))
  }
}

/// Every step since the editor opened, the newest first. A tap goes to it, and the photo behind shows it.
struct HistorySheet: View {
  let model: EditorModel
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    let steps = model.history.steps
    NavigationStack {
      List {
        ForEach(steps.indices.reversed(), id: \.self) { index in row(StepWords(steps[index], tr), index) }
      }
      .navigationTitle(tr(S.editor_history))
      .inlineTitle()
      .toolbar {
        ToolbarItem(placement: .confirmationAction) {
          Button(tr(S.done)) { dismiss() }.accessibilityIdentifier("editor-history-done")
        }
      }
    }
    .presentationDetents([.medium, .large])
    .environment(\.colorScheme, .dark)
  }

  private func row(_ words: StepWords, _ index: Int) -> some View {
    let isShown = index == model.history.position, isUndone = index > model.history.position
    return Button {
      withAnimation(policy.move(Motion.photo)) { model.jump(to: index) }
    } label: {
      HStack(spacing: 12) {
        Image(systemName: "checkmark").opacity(isShown ? 1 : 0).accessibilityHidden(true)
        Text(words.name).fontWeight(isShown ? .semibold : .regular)
        Spacer(minLength: 12)
        Text(words.amount).monospacedDigit().foregroundStyle(.secondary)
      }
      .contentShape(Rectangle())
    }
    .buttonStyle(.plain)
    .opacity(isUndone ? 0.45 : 1)
    .accessibilityElement(children: .combine)
    .accessibilityAddTraits(isShown ? [.isButton, .isSelected] : .isButton)
    .accessibilityIdentifier("editor-step-\(index)")
  }
}
#endif
