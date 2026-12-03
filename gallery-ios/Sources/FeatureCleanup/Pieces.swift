#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

extension Int {
  /// In the app's language, which may not be the device's.
  func text(_ tr: Strings) -> String { formatted(.number.locale(tr.locale.locale)) }
}

/// A photo of a cleanup: its preview once decoded, else its thumbnail over its thumbhash. Never blank (39.8).
struct CleanupPicture: View {
  let asset: CleanupAsset
  let pictures: CleanupPictures
  var fit = false

  var body: some View {
    ZStack {
      if let hash = pictures.hash(asset) {
        Image(decorative: hash, scale: 1).resizable().aspectRatio(contentMode: fit ? .fit : .fill)
      } else {
        Rectangle().fill(.quaternary)
      }
      if let image = pictures.face(asset.id) == .preview ? pictures.previews[asset.id] ?? pictures.thumbnails[asset.id]
        : pictures.thumbnails[asset.id]
      {
        Image(decorative: image, scale: 1).resizable().aspectRatio(contentMode: fit ? .fit : .fill)
      }
    }
    .accessibilityHidden(true)
  }
}

/// A tile in a grid, its picture asked for when it shows.
struct CleanupTile: View {
  let asset: CleanupAsset
  let pictures: CleanupPictures
  let mark: CleanupMark?
  var isSelected = false
  var keepsShape = false

  var body: some View {
    Color.clear
      .aspectRatio(keepsShape ? shape : 1, contentMode: .fit)
      .overlay {
        ZStack {
          if let image = pictures.best(asset.id) {
            Image(decorative: image, scale: 1).resizable().aspectRatio(contentMode: keepsShape ? .fit : .fill)
          } else if let hash = pictures.hash(asset) {
            Image(decorative: hash, scale: 1).resizable().aspectRatio(contentMode: .fill)
          } else {
            Rectangle().fill(.quaternary)
          }
        }
        .saturation(mark == .trash ? 0 : 1)
        .opacity(mark == .trash ? 0.6 : 1)
      }
      .clipped()
      .overlay { MarkLayer(mark: mark, isSelected: isSelected) }
      .onAppear { pictures.thumbnail(asset) }
  }

  /// A phone screen when the shape is not known (`cleanup_queue_grid.dart`).
  private var shape: CGFloat {
    guard let w = asset.width, let h = asset.height, w > 0, h > 0 else { return 9 / 19.5 }
    return CGFloat(w) / CGFloat(h)
  }
}

/// Marks look as on web: keep and favorite a ring and a corner badge, trash a grey tile with its word.
struct MarkLayer: View {
  let mark: CleanupMark?
  var isSelected = false
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @Environment(\.accent) private var accent

  var body: some View {
    ZStack(alignment: .topTrailing) {
      if let mark {
        RoundedRectangle(cornerRadius: 2).strokeBorder(mark.color, lineWidth: mark == .trash ? 0 : 3)
        Image(systemName: mark.symbol)
          .font(.caption.bold())
          .foregroundStyle(.white)
          .padding(5)
          .background(mark.color, in: .circle)
          .padding(4)
          .transition(policy.reduced ? .opacity : .scale.combined(with: .opacity))
        if mark == .trash {
          Text(tr(S.trash)).font(.caption2.bold()).foregroundStyle(.white).padding(4)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
        }
      }
      if isSelected {
        RoundedRectangle(cornerRadius: 2).strokeBorder(accent.color, lineWidth: 4)
        Image(systemName: "checkmark.circle.fill").font(.title3).foregroundStyle(.white, accent.color).padding(4)
          .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
      }
    }
    .animation(policy.fade(), value: mark)
    .allowsHitTesting(false)
  }
}

extension CleanupMark {
  var color: Color {
    switch self {
    case .keep: .green
    case .favorite: .pink
    case .trash: .red
    }
  }

  var symbol: String {
    switch self {
    case .keep: "checkmark"
    case .favorite: "heart.fill"
    case .trash: "xmark"
    }
  }

  func name(_ tr: Strings) -> String {
    switch self {
    case .keep: tr(S.keep)
    case .favorite: tr(S.favorite)
    case .trash: tr(S.trash)
    }
  }
}

/// Done with its badge of pending marks; the badge pops the first time it is above zero.
struct DoneButton: View {
  let pending: Int
  let isEnabled: Bool
  let action: () -> Void
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    Button(action: action) {
      HStack(spacing: 6) {
        Text(tr(S.done)).fontWeight(.semibold)
        if pending > 0 {
          Text(pending.text(tr)).font(.caption.bold().monospacedDigit()).foregroundStyle(.white)
            .padding(.horizontal, 6).padding(.vertical, 2).background(.tint, in: .capsule)
            .contentTransition(.numericText(value: Double(pending)))
            .transition(policy.reduced ? .opacity : .scale.combined(with: .opacity))
        }
      }
      .animation(policy.move(Motion.snappy) ?? policy.fade(), value: pending)
    }
    .disabled(!isEnabled)
    .accessibilityLabel(tr(S.done))
    .accessibilityValue(pending > 0 ? tr(S.cleanup_marked_for_trash, ["count": .number(pending)]) : "")
    .accessibilityIdentifier("cleanup-done")
  }
}

/// The skeleton a page shows while it loads, in the real layout: never a spinner on an empty screen.
struct Skeleton: View {
  var cornerRadius: CGFloat = Corner.large

  var body: some View {
    RoundedRectangle(cornerRadius: cornerRadius).fill(.quaternary)
      .accessibilityHidden(true)
  }
}

/// An error in place, with retry; the top bar stays, so back still works.
struct InlineError: View {
  let text: String
  let retry: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 12) {
      Notice(text, .problem)
      Button(tr(S.retry), action: retry).button(.secondary).accessibilityIdentifier("cleanup-retry")
    }
    .padding()
    .frame(maxWidth: .infinity)
  }
}

/// While marks are sent: progress, and the screen kept awake.
struct ApplyingBar: View {
  let progress: CleanupProgress
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 8) {
      ProgressView(value: Double(progress.done), total: Double(max(progress.total, 1)))
      Text(tr(S.cleanup_finish_applying, ["done": .text(progress.done.text(tr)), "total": .text(progress.total.text(tr))]))
        .font(.footnote).foregroundStyle(.secondary)
    }
    .keepsScreenOn()
    .accessibilityElement(children: .combine)
    .accessibilityIdentifier("cleanup-applying")
  }
}

/// The question before a trash, as a dialog. Declining sends nothing.
struct TrashQuestionAlert: ViewModifier {
  let question: TrashQuestion?
  let answer: (Bool) -> Void
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    content.confirmationDialog(
      question?.title ?? "", isPresented: Binding { question != nil } set: { if !$0 { answer(false) } },
      titleVisibility: .visible, presenting: question
    ) { question in
      Button(question.button, role: .destructive) { answer(true) }.accessibilityIdentifier("cleanup-confirm-trash")
      Button(tr(S.cancel), role: .cancel) { answer(false) }
    } message: { question in
      Text(question.message)
    }
  }
}

/// ‹ with pending marks: Apply, Discard, Keep going.
struct ClosePrompt: ViewModifier {
  @Binding var isAsked: Bool
  let count: Int
  let applyTitle: String
  let apply: () -> Void
  let discard: () -> Void
  @Environment(\.strings) private var tr

  func body(content: Content) -> some View {
    content.confirmationDialog(
      tr(S.cleanup_close_title, ["count": .number(count)]), isPresented: $isAsked, titleVisibility: .visible
    ) {
      Button(applyTitle, action: apply)
      Button(tr(S.cleanup_close_discard), role: .destructive, action: discard)
      Button(tr(S.cleanup_finish_keep_going), role: .cancel) {}
    } message: {
      Text(tr(S.cleanup_close_body))
    }
  }
}

/// The page's own back button and an edge strip in place of the system's swipe, so that both can ask first. With nothing
/// pending they close at once.
struct GuardedBack: ViewModifier {
  let close: () -> Void
  @Environment(\.strings) private var tr
  @Environment(\.layoutDirection) private var direction

  func body(content: Content) -> some View {
    content
      .navigationBarBackButtonHidden(true)
      .toolbar {
        ToolbarItem(placement: .topBarLeading) {
          Button(tr(S.back), systemImage: "chevron.backward", action: close).accessibilityIdentifier("cleanup-back")
        }
      }
      .overlay(alignment: .leading) {
        Color.clear.frame(width: 20).contentShape(.rect)
          .gesture(DragGesture(minimumDistance: 10).onEnded { drag in
            let x = direction == .rightToLeft ? -drag.translation.width : drag.translation.width
            let speed = direction == .rightToLeft ? -drag.velocity.width : drag.velocity.width
            if x > 120 || speed > 500 { close() }
          })
          .accessibilityHidden(true)
      }
  }
}

extension View {
  func trashQuestion(_ question: TrashQuestion?, answer: @escaping (Bool) -> Void) -> some View {
    modifier(TrashQuestionAlert(question: question, answer: answer))
  }
}
#endif
