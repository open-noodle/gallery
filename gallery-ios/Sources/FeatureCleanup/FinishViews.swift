#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The finish screen of a rewind or a queue of photos (39.3): what was marked, how far, and what applying does.
struct FinishView: View {
  let model: SessionModel
  let apply: (SessionModel.Apply) -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    let s = model.summary
    ScrollView {
      VStack(alignment: .leading, spacing: 18) {
        Text(model.isRewind ? tr(S.cleanup_finish_day_named, ["date": .text(model.words.monthDay(model.target.date ?? 101))])
          : model.words.queue(model.target.queue))
          .font(.title2.bold())
          .accessibilityAddTraits(.isHeader)
        Grid(alignment: .leading, horizontalSpacing: 16, verticalSpacing: 10) {
          row("checkmark.circle", .green, tr(S.cleanup_day_done_kept), s.kept.formatted())
          row("heart.circle", .pink, tr(S.favorite), s.favorited.formatted())
          row("trash.circle", .red, tr(S.cleanup_finish_to_trash), "\(s.trash.formatted()) · \(model.words.size(s.trashBytes))")
        }
        if !s.allDecided {
          Text(tr(S.cleanup_finish_gone_through, ["done": .text(s.decided.formatted()), "total": .text(s.total.formatted())]))
            .font(.subheadline).foregroundStyle(.secondary)
        }
        if let progress = model.applying {
          ApplyingBar(progress: progress)
        }
        if !model.isOnline { Notice(tr(S.sharing_changes_need_server)) }
        buttons(s)
      }
      .padding(20)
      .frame(maxWidth: 560)
      .frame(maxWidth: .infinity)
    }
  }

  @ViewBuilder private func buttons(_ s: SessionModel.Summary) -> some View {
    let busy = model.applying != nil, offline = !model.isOnline
    VStack(spacing: 10) {
      if model.isRewind {
        if s.allDecided {
          MainButton(s.trash > 0 ? tr(S.cleanup_finish_move_and_finish, ["count": .text(s.trash.formatted())]) : tr(S.cleanup_finish_day),
                     isBusy: busy) { apply(.finishDay) }
            .disabled(busy || offline)
            .accessibilityIdentifier("cleanup-finish-day")
        } else {
          MainButton(tr(S.cleanup_finish_apply_and_stop), isBusy: busy) { apply(.apply) }
            .disabled(busy || offline || model.pending == 0)
            .accessibilityIdentifier("cleanup-apply")
          Button(tr(S.cleanup_finish_keep_rest)) { apply(.keepTheRestAndFinish) }
            .buttonStyle(.bordered).frame(maxWidth: .infinity)
            .disabled(busy || offline)
            .accessibilityIdentifier("cleanup-keep-rest")
        }
      } else {
        MainButton(tr(S.cleanup_finish_apply), isBusy: busy) { apply(.apply) }
          .disabled(busy || offline || model.pending == 0)
          .accessibilityIdentifier("cleanup-apply")
      }
      if s.trash > 0 {
        Button(tr(S.cleanup_finish_review_first, ["count": .text(s.trash.formatted())])) { model.phase = .review }
          .buttonStyle(.bordered).frame(maxWidth: .infinity).disabled(busy)
          .accessibilityIdentifier("cleanup-review")
      }
      Button(tr(S.cleanup_finish_keep_going)) { model.phase = .cards }
        .frame(maxWidth: .infinity, minHeight: 44).disabled(busy)
        .accessibilityIdentifier("cleanup-keep-going")
    }
  }

  private func row(_ symbol: String, _ tint: Color, _ title: String, _ value: String) -> some View {
    GridRow {
      Image(systemName: symbol).foregroundStyle(tint).font(.title2).accessibilityHidden(true)
      Text(title)
      Text(value).monospacedDigit().fontWeight(.semibold).gridColumnAlignment(.trailing)
    }
    .accessibilityElement(children: .combine)
  }
}

/// A finished day: the ring fills, the counts, the streak, then Next and Back to Cleanup. Reduced motion: the end state at
/// once, the haptic still plays.
struct DayDoneView: View {
  let done: DayDone
  let words: CleanupWords
  let next: (Int) -> Void
  let back: () -> Void
  @State private var filled = false
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy

  var body: some View {
    ScrollView {
      VStack(spacing: 20) {
        ZStack {
          Circle().stroke(.quaternary, lineWidth: 12)
          Circle().trim(from: 0, to: filled ? 1 : 0).stroke(Color.green, style: StrokeStyle(lineWidth: 12, lineCap: .round))
            .rotationEffect(.degrees(-90))
          Image(systemName: "checkmark").font(.system(size: 44, weight: .bold)).foregroundStyle(.green)
            .scaleEffect(filled ? 1 : 0.6).opacity(filled ? 1 : 0)
        }
        .frame(width: 140, height: 140)
        .accessibilityHidden(true)
        Text(tr(S.cleanup_day_done_title, ["date": .text(words.monthDay(done.monthDay, long: true))]))
          .font(.title2.bold()).multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
        HStack(spacing: 24) {
          figure(tr(S.cleanup_day_done_kept), done.kept + done.favorited)
          figure(tr(S.cleanup_day_done_trashed), done.trashed)
        }
        if done.freed > 0 {
          Text(tr(S.cleanup_day_done_freed, ["size": .text(words.size(done.freed))])).font(.headline).foregroundStyle(.green)
        }
        if let streak = done.streak, streak > 0 {
          Text("🔥 " + tr(S.cleanup_streak, ["count": .text(streak.formatted())])).font(.headline)
            .accessibilityIdentifier("cleanup-streak")
        }
        VStack(spacing: 10) {
          if let day = done.next {
            MainButton(tr(S.cleanup_day_done_next, ["date": .text(words.monthDay(day, long: true))])) { next(day) }
              .accessibilityIdentifier("cleanup-next-day")
          }
          Button(tr(S.cleanup_day_done_hub), action: back).buttonStyle(.bordered).frame(maxWidth: .infinity)
            .accessibilityIdentifier("cleanup-back-to-hub")
        }
        .opacity(filled ? 1 : 0)
      }
      .padding(24)
      .frame(maxWidth: 520)
      .frame(maxWidth: .infinity)
    }
    .onAppear {
      Haptics.shared.play(.confirm)
      if policy.reduced { filled = true } else { withAnimation(Motion.gentle.animation) { filled = true } }
      AccessibilityNotification.Announcement(tr(S.cleanup_day_complete)).post()
    }
  }

  private func figure(_ title: String, _ value: Int) -> some View {
    VStack {
      Text(value.formatted()).font(.title.bold().monospacedDigit())
      Text(title).font(.footnote).foregroundStyle(.secondary)
    }
    .accessibilityElement(children: .combine)
  }
}

/// A queue with nothing left.
struct AllClearView: View {
  let back: () -> Void
  @Environment(\.strings) private var tr
  @Environment(\.motionPolicy) private var policy
  @State private var shown = false

  var body: some View {
    VStack(spacing: 14) {
      Image(systemName: "checkmark.circle.fill").font(.system(size: 64)).foregroundStyle(.green)
        .scaleEffect(shown || policy.reduced ? 1 : 0.5).accessibilityHidden(true)
      Text(tr(S.cleanup_all_clear)).font(.title2.bold()).accessibilityIdentifier("cleanup-all-clear")
      Text(tr(S.cleanup_queue_empty)).foregroundStyle(.secondary)
      Button(tr(S.cleanup_day_done_hub), action: back).buttonStyle(.bordered).accessibilityIdentifier("cleanup-queue-back")
    }
    .padding(24)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .onAppear { withAnimation(policy.move(Motion.bouncy)) { shown = true } }
  }
}
#endif
