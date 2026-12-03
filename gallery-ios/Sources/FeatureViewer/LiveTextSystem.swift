#if canImport(UIKit)
import CoreGraphics
import UIKit
import VisionKit

// The only file that sees VisionKit (40, LintTests). Everything it decides is in `LiveText.swift`.

/// Apple's recognition, on the device, offline: text, codes and what Visual Look Up knows.
struct SystemLiveTextReader: LiveTextReader {
  private let analyzer = ImageAnalyzer()

  /// Nil where the device has no recognition (older chips, some simulators): the viewer then shows the server's boxes.
  @MainActor static func make() -> (any LiveTextReader)? { ImageAnalyzer.isSupported ? SystemLiveTextReader() : nil }

  func read(_ picture: CGImage) async throws -> LiveTextReading {
    let configuration = ImageAnalyzer.Configuration([.text, .machineReadableCode, .visualLookUp])
    // The viewer's pictures are decoded upright.
    let analysis = try await analyzer.analyze(picture, orientation: .up, configuration: configuration)
    try Task.checkCancellation()
    var found: LiveTextFound = []
    if analysis.hasResults(for: [.text, .machineReadableCode]) { found.insert(.text) }
    if analysis.hasResults(for: .visualLookUp) { found.insert(.lookUp) }
    return LiveTextReading(found: found, pixels: picture.width * picture.height, analysis: LiveTextAnalysisBox(analysis))
  }
}

/// The system's interaction on the photo's stage, which the zoom scales: marks, selection and its menu follow the zoom.
@MainActor final class LiveTextLayer: NSObject, ImageAnalysisInteractionDelegate {
  private let interaction = ImageAnalysisInteraction()
  private weak var content: UIView?
  private(set) var scene = LiveTextScene()
  /// The system's button or a selection turned marks on or off.
  var onHighlight: (Bool) -> Void = { _ in }

  init(on stage: UIView, content: UIView) {
    self.content = content
    super.init()
    interaction.delegate = self
    interaction.preferredInteractionTypes = []
    interaction.isSupplementaryInterfaceHidden = true
    // A long press on a phone number or an address is the system's menu, as in Photos.
    interaction.allowLongPressForDataDetectorsInTextMode = true
    stage.addInteraction(interaction)
  }

  /// A reading for this photo, or none.
  func show(_ reading: LiveTextReading?, motion: Bool) {
    interaction.analysis = reading?.analysis?.value as? ImageAnalysis
    var s = scene
    s.found = interaction.analysis == nil ? [] : reading?.found ?? []
    if s.found.isEmpty { s.highlighted = false }
    // A long press on a Live Photo plays it; there only text is offered, not lifting the subject.
    interaction.preferredInteractionTypes = s.found.isEmpty ? [] : motion ? .automaticTextOnly : .automatic
    apply(s)
  }

  func update(controls: Bool, away: Bool) {
    var s = scene
    s.controls = controls
    s.away = away
    apply(s)
  }

  func pinching(_ on: Bool) {
    var s = scene
    s.pinching = on
    apply(s)
    if !on { interaction.setContentsRectNeedsUpdate() }
  }

  /// Marks every line, as the system's button does: the details' text switch asks for it where Live Text owns the photo.
  func highlight(_ on: Bool) {
    guard !scene.found.isEmpty, interaction.selectableItemsHighlighted != on else { return }
    interaction.selectableItemsHighlighted = on
    var s = scene
    s.highlighted = on
    apply(s)
  }

  func reset() {
    interaction.resetTextSelection()
    show(nil, motion: false)
  }

  private func apply(_ s: LiveTextScene) {
    let wasShown = scene.showsButton
    scene = s
    if s.showsButton != wasShown || interaction.isSupplementaryInterfaceHidden == s.showsButton {
      interaction.setSupplementaryInterfaceHidden(!s.showsButton, animated: true)
    }
    if !s.interactive, interaction.hasActiveTextSelection { interaction.resetTextSelection() }
  }

  /// Keeps the button above the viewer's bars: `covered` is how much of the stage's bottom and trailing edge they hide.
  func keepClear(bottom: CGFloat, trailing: CGFloat) {
    let insets = UIEdgeInsets(top: 0, left: 0, bottom: max(0, bottom) + 8, right: max(0, trailing) + 8)
    if interaction.supplementaryInterfaceContentInsets != insets { interaction.supplementaryInterfaceContentInsets = insets }
  }

  func claims(_ g: LiveTextScene.Gesture, at p: CGPoint, in view: UIView) -> Bool {
    guard scene.interactive, let on = interaction.view else { return false }
    let q = view.convert(p, to: on)
    return scene.claims(
      g, onButton: interaction.hasSupplementaryInterface(at: q), onItem: interaction.hasInteractiveItem(at: q),
      onText: interaction.hasText(at: q), selecting: interaction.hasActiveTextSelection)
  }

  /// The words read, for VoiceOver's custom action.
  var text: String { interaction.text }

  // MARK: ImageAnalysisInteractionDelegate

  func contentView(for interaction: ImageAnalysisInteraction) -> UIView? { content }

  /// Translate and Look Up open their sheets over the viewer, which is presented over everything else.
  func presentingViewController(for interaction: ImageAnalysisInteraction) -> UIViewController? {
    var next = content?.next
    while let r = next, !(r is UIViewController) { next = r.next }
    return next as? UIViewController
  }

  func interaction(_ interaction: ImageAnalysisInteraction, shouldBeginAt point: CGPoint, for type: ImageAnalysisInteraction.InteractionTypes) -> Bool {
    scene.interactive
  }

  func interaction(_ interaction: ImageAnalysisInteraction, highlightSelectedItemsDidChange highlighted: Bool) {
    var s = scene
    s.highlighted = highlighted
    apply(s)
    onHighlight(highlighted)
  }
}

extension LiveTextLayer {
  static func reader() -> (any LiveTextReader)? { SystemLiveTextReader.make() }
}
#endif
