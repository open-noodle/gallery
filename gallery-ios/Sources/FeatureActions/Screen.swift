#if canImport(UIKit)
import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Observation
import Photos
import SwiftUI
import UIDesign
import UIKit
import UIMotion

/// Asks and shows above whatever is on screen, the viewer included.
@MainActor public final class WindowScreen: ActionScreen {
  private let strings: Strings
  private let window: () -> UIWindow?
  /// Shows the crop page. Set once the actions exist.
  public weak var actions: PhotoActions?

  public init(strings: Strings, window: @escaping () -> UIWindow?) {
    self.strings = strings
    self.window = window
  }

  private var top: UIViewController? {
    var top = window()?.rootViewController
    while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
    return top
  }

  /// On a tablet a sheet of choices needs a place to come from: the bars are at the bottom.
  private func anchor(_ controller: UIViewController, in top: UIViewController) {
    guard let popover = controller.popoverPresentationController else { return }
    popover.sourceView = top.view
    popover.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.maxY - 90, width: 1, height: 1)
    popover.permittedArrowDirections = .down
  }

  /// A yes or no in words already said: "Add all 6,000 results?" (search spec 6.7.1).
  public func confirm(_ title: String, button: String) async -> Bool {
    guard let top else { return false }
    return await withCheckedContinuation { answer in
      let alert = UIAlertController(title: title, message: nil, preferredStyle: .alert)
      alert.addAction(UIAlertAction(title: strings(S.cancel), style: .cancel) { _ in answer.resume(returning: false) })
      alert.addAction(UIAlertAction(title: button, style: .default) { _ in answer.resume(returning: true) })
      top.present(alert, animated: true)
    }
  }

  public func ask(_ question: ActionQuestion, _ texts: [String]) async -> Bool {
    guard let top else { return false }
    return await withCheckedContinuation { answer in
      let alert = UIAlertController(
        title: strings(question.title), message: texts.joined(separator: " "), preferredStyle: .alert)
      alert.addAction(UIAlertAction(title: strings(S.cancel), style: .cancel) { _ in answer.resume(returning: false) })
      alert.addAction(UIAlertAction(title: strings(question.button), style: question.isDestructive ? .destructive : .default) { _ in
        answer.resume(returning: true)
      })
      top.present(alert, animated: true)
    }
  }

  public func choose(_ qualities: [ShareQuality]) async -> ShareQuality? {
    guard let top else { return nil }
    return await withCheckedContinuation { answer in
      let sheet = UIAlertController(title: strings(S.select_quality), message: nil, preferredStyle: .actionSheet)
      for quality in qualities {
        sheet.addAction(UIAlertAction(title: strings(quality == .original ? S.share_original : S.share_preview), style: .default) { _ in
          answer.resume(returning: quality)
        })
      }
      sheet.addAction(UIAlertAction(title: strings(S.cancel), style: .cancel) { _ in answer.resume(returning: nil) })
      anchor(sheet, in: top)
      top.present(sheet, animated: true)
    }
  }

  // MARK: Sharing

  public func share(_ prepare: @escaping @Sendable (@escaping @Sendable (Double) -> Void) async throws -> [SharedFile]) async
    -> ShareOutcome
  {
    let preparing = Preparing()
    let task = Task.detached {
      try await prepare { fraction in Task { @MainActor in preparing.fraction = fraction } }
    }
    preparing.cancel = { task.cancel() }
    // What is here already shows no progress.
    let showing = Task { @MainActor [weak self, strings] in
      try await Task.sleep(for: .seconds(Approved.Selection.patience))
      guard let top = self?.top else { return nil as UIViewController? }
      let host = UIHostingController(rootView: PreparingView(preparing: preparing).environment(\.strings, strings))
      host.modalPresentationStyle = .pageSheet
      host.sheetPresentationController?.detents = [.custom { _ in 190 }]
      host.isModalInPresentation = true
      await withCheckedContinuation { shown in top.present(host, animated: true) { shown.resume() } }
      return host
    }
    let result = await task.result
    showing.cancel()
    if let host = try? await showing.value { await withCheckedContinuation { gone in host.dismiss(animated: true) { gone.resume() } } }
    switch result {
    case let .success(files): return files.isEmpty ? .failed : await hand(out: files)
    case .failure(is CancellationError): return .cancelled
    case .failure: return task.isCancelled ? .cancelled : .failed
    }
  }

  private func hand(out files: [SharedFile]) async -> ShareOutcome {
    guard let top else { return .shared(files) }
    let items: [Any] = await withTaskGroup(of: (Int, UncheckedBox).self) { group in
      for (i, file) in files.enumerated() { group.addTask { (i, UncheckedBox(value: await Self.livePhoto(file))) } }
      var live: [Int: PHLivePhoto] = [:]
      for await (i, box) in group { live[i] = box.value }
      return files.enumerated().map { i, file in live[i].map { LiveItem(file.url, $0) as Any } ?? file.url }
    }
    await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
      let sheet = UIActivityViewController(activityItems: items, applicationActivities: nil)
      sheet.completionWithItemsHandler = { _, _, _, _ in done.resume() }
      anchor(sheet, in: top)
      top.present(sheet, animated: true)
    }
    return .shared(files)
  }

  private struct UncheckedBox: @unchecked Sendable { let value: PHLivePhoto? }

  /// Nil when the two are no Live Photo: then it is shared as its picture.
  nonisolated private static func livePhoto(_ file: SharedFile) async -> PHLivePhoto? {
    guard let video = file.video else { return nil }
    let box: UncheckedBox = await withCheckedContinuation { done in
      let once = Once()
      PHLivePhoto.request(
        withResourceFileURLs: [file.url, video], placeholderImage: nil, targetSize: .zero, contentMode: .aspectFit
      ) { photo, info in
        // A rough one comes first.
        if info[PHLivePhotoInfoIsDegradedKey] as? Bool == true { return }
        if once.first { done.resume(returning: UncheckedBox(value: photo)) }
      }
    }
    return box.value
  }

  private final class Once: @unchecked Sendable {
    private let lock = NSLock()
    private var isOver = false
    var first: Bool {
      lock.lock()
      defer {
        isOver = true
        lock.unlock()
      }
      return !isOver
    }
  }

  /// Moving where that is understood, else the picture's file.
  private final class LiveItem: NSObject, UIActivityItemSource {
    private let url: URL
    private let photo: PHLivePhoto

    init(_ url: URL, _ photo: PHLivePhoto) {
      self.url = url
      self.photo = photo
    }

    func activityViewControllerPlaceholderItem(_: UIActivityViewController) -> Any { url }

    func activityViewController(_: UIActivityViewController, itemForActivityType type: UIActivity.ActivityType?) -> Any? {
      switch type {
      case .saveToCameraRoll, .message, .airDrop, .mail: photo
      default: url
      }
    }
  }

  // MARK: The profile picture

  public func crop(_ row: ViewerRow) {
    guard let top, let actions, let picture = actions.hooks.picture else { return }
    let model = CropModel { await picture(row) } send: { await actions.setProfilePicture($0) }
    let host = UIHostingController(rootView: ProfileCropScreen(model: model).environment(\.strings, strings))
    model.close = { [weak host] in host?.dismiss(animated: true) }
    host.overrideUserInterfaceStyle = .dark
    host.modalPresentationStyle = .fullScreen
    top.present(host, animated: true)
  }
}

@MainActor @Observable final class Preparing {
  var fraction = 0.0
  @ObservationIgnored var cancel: () -> Void = {}
}

struct PreparingView: View {
  let preparing: Preparing
  @Environment(\.strings) private var tr

  var body: some View {
    VStack(spacing: 18) {
      ProgressView(value: preparing.fraction) { Text(tr(S.share_dialog_preparing)) } currentValueLabel: {
        Text(preparing.fraction.formatted(.percent.precision(.fractionLength(0)))).monospacedDigit()
      }
      .accessibilityIdentifier("share-progress")
      Button(tr(S.cancel), role: .cancel) { preparing.cancel() }
        .button(.secondary).keyboardShortcut(.cancelAction).accessibilityIdentifier("share-cancel")
    }
    .padding(24)
    .frame(maxWidth: 460)
  }
}
#endif
