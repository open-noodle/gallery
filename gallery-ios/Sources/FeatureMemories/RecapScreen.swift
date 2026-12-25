import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import ImageIO
import SwiftUI
import UIDesign
import UIMotion
import UIMusic
import UniformTypeIdentifiers

/// A recap over everything, page after page.
struct RecapScreen: View {
  @State private var model: RecapModel
  private let ports: RecapPorts, words: RecapWords, pictures: MemoryPictures
  @Environment(\.dismiss) private var dismiss
  @Environment(\.strings) private var tr

  init(_ ports: RecapPorts, year: Int?, strings: Strings, pictures: MemoryPictures) {
    self.ports = ports
    self.pictures = pictures
    words = RecapWords(strings, year: year)
    _model = State(initialValue: RecapModel(ports.recaps, year: year))
  }

  var body: some View {
    ZStack {
      Color.black.ignoresSafeArea()
      switch model.content {
      case .loading: ProgressView().tint(.white).accessibilityIdentifier("recap-loading")
      case .failed:
        EmptyMessage(
          "icloud.slash", tr(S.timeline_unreachable_title), "", action: (tr(S.retry), { Task { await model.load() } })
        )
        .environment(\.colorScheme, .dark)
        .accessibilityIdentifier("recap-failed")
      case let .recap(recap): RecapPlayer(recap: recap, words: words, pictures: pictures, face: ports.face) { dismiss() }
      }
      if case .recap = model.content {} else {
        CloseButton(ink: .white) { dismiss() }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading).padding(8)
      }
    }
    .task { await model.load() }
  }
}

private struct CloseButton: View {
  let ink: Color, close: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    RecapButton(symbol: "xmark", label: tr(S.close), ink: ink, act: close).accessibilityIdentifier("recap-close").keyboardShortcut(.cancelAction)
  }
}

private struct RecapButton: View {
  let symbol: String, label: String, ink: Color, act: () -> Void

  var body: some View {
    Button(action: act) { Image(systemName: symbol).font(.title3.weight(.semibold)).frame(width: 44, height: 44).contentShape(.circle) }
      .buttonStyle(.plain)
      .foregroundStyle(ink)
      .dynamicTypeSize(.large)
      .accessibilityLabel(label)
  }
}

private struct RecapPlayer: View {
  let recap: Recap, words: RecapWords, pictures: MemoryPictures, face: RecapPorts.Face, close: () -> Void
  @State private var play: RecapPlay
  @State private var poster: URL?
  @State private var downAt: Date?
  @State private var music = RecapMusic()
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @Environment(\.layoutDirection) private var direction
  @Environment(\.accessibilityVoiceOverEnabled) private var isHeard

  init(recap: Recap, words: RecapWords, pictures: MemoryPictures, face: @escaping RecapPorts.Face, close: @escaping () -> Void) {
    self.recap = recap
    self.words = words
    self.pictures = pictures
    self.face = face
    self.close = close
    _play = State(initialValue: RecapPlay(count: recap.pages.count))
  }

  private var page: RecapPage { recap.pages[play.page] }
  private var ink: Color { RecapInk.ink(page) }

  var body: some View {
    GeometryReader { box in
      ZStack(alignment: .top) {
        RecapPageView(recap: recap, page: page, words: words, pictures: pictures, face: face)
          .id(play.page)
          .contentShape(.rect)
          .gesture(touch(box.size))
          .accessibilityAdjustableAction { play.go($0 == .increment ? 1 : -1) }
          .accessibilityAction(.escape, close)
        chrome
      }
    }
    // On an iPad a page is as wide as a large phone, as on the web.
    .frame(maxWidth: 520)
    .overlay { clock }
    .keepsScreenOn()
    .onChange(of: phase, initial: true) { play.isCovered = phase != .active }
    .onChange(of: isHeard, initial: true) { play.isHeard = isHeard }
    .onChange(of: play.isSilent, initial: true) { music.pause(play.isSilent) }
    .task(id: music.chosen) { await music.play() }
    .onAppear { play.stay = { [music] in music.stay(Approved.Memory.photo) } }
    .onDisappear { music.close() }
    .sheet(isPresented: $play.isChoosing) { RecapMusicSheet(music: music) }
    .task(id: play.page) { await warm() }
    .task { poster = await RecapPicture.file(of: recap, words, pictures) }
    .focusable()
    .focusEffectDisabled()
    .onKeyPress(.leftArrow) { turn(direction == .rightToLeft ? 1 : -1) }
    .onKeyPress(.rightArrow) { turn(direction == .rightToLeft ? -1 : 1) }
    .onKeyPress(.space) {
      play.isPaused.toggle()
      return .handled
    }
  }

  private func turn(_ step: Int) -> KeyPress.Result {
    play.go(step)
    return .handled
  }

  /// A tap turns the page, back from where reading begins; a finger that stays holds it, and one that pulls down closes it.
  private func touch(_ size: CGSize) -> some Gesture {
    DragGesture(minimumDistance: 0)
      .onChanged { _ in
        if downAt == nil { downAt = .now }
        play.isHeld = true
      }
      .onEnded { end in
        let seconds = downAt.map { Date.now.timeIntervalSince($0) } ?? 1
        downAt = nil
        play.isHeld = false
        if end.translation.height > size.height * MemoryShape.closeAt { return close() }
        guard seconds < MemoryTimes.tap, hypot(end.translation.width, end.translation.height) < MemoryShape.slop else { return }
        let share = end.location.x / max(size.width, 1)
        play.go((direction == .rightToLeft ? 1 - share : share) < MemoryShape.back ? -1 : 1)
      }
  }

  /// Steps the clock once a frame, and draws nothing.
  private var clock: some View {
    TimelineView(.animation(paused: !play.isRunning)) { now in
      Color.clear.onChange(of: now.date) { was, now in play.tick(now.timeIntervalSince(was)) }
    }
    .allowsHitTesting(false)
    .accessibilityHidden(true)
  }

  private var chrome: some View {
    VStack(spacing: 4) {
      HStack(spacing: 4) {
        ForEach(recap.pages.indices, id: \.self) { k in
          Capsule().fill(ink.opacity(0.25))
            .overlay { GeometryReader { box in Capsule().fill(ink).frame(width: box.size.width * play.fill(k)) } }
        }
      }
      .frame(height: 4)
      .padding(.horizontal, 12)
      .accessibilityHidden(true)
      HStack {
        CloseButton(ink: ink, close: close)
        Spacer()
        RecapButton(symbol: music.chosen == nil ? "speaker.slash.fill" : "music.note", label: tr(S.recap_music), ink: ink) { play.isChoosing = true }
          .accessibilityIdentifier("recap-music")
        if !play.isLast {
          RecapButton(symbol: play.isPaused ? "play.fill" : "pause.fill", label: tr(play.isPaused ? S.play : S.pause), ink: ink) { play.isPaused.toggle() }
            .accessibilityIdentifier("recap-pause")
        }
      }
      .padding(.horizontal, 8)
      Spacer()
      if play.isLast {
        HStack(spacing: 12) {
          if let poster {
            ShareLink(item: poster) { Text(tr(S.recap_save_poster)).padding(.horizontal, 20).frame(height: 48) }
              .accessibilityIdentifier("recap-save")
          }
          Button(action: close) { Text(tr(S.recap_all_recaps)).padding(.horizontal, 20).frame(height: 48) }.accessibilityIdentifier("recap-all")
        }
        .font(.headline)
        .lineLimit(1)
        .buttonStyle(.plain)
        .foregroundStyle(.white)
        .background(.black.opacity(0.35), in: .capsule)
        .padding(.bottom, 12)
      }
    }
    .padding(.top, 10)
  }

  /// The large pictures of the next page, ahead of it.
  private func warm() async {
    guard recap.pages.indices.contains(play.page + 1) else { return }
    let next: [RecapPhoto?] = switch recap.pages[play.page + 1] {
    case .first: [recap.firstPhoto]
    case .busiestDay: [recap.busiestDay?.photo]
    case .furthest: [recap.furthest?.photo]
    case .pair: [recap.pair?.photo]
    case .group: [recap.biggestGroup?.photo]
    case .ends: [recap.firstPhoto, recap.lastPhoto]
    case .milestones: recap.milestones.suffix(5).map(\.photo)
    default: []
    }
    for photo in next.compactMap({ $0 }) { pictures.warm(photo.photo, .screen, side: 1080) }
  }
}

extension RecapPicture {
  /// The last page as a JPEG, 1080 points wide. Nil where a picture of it cannot be had: there is nothing to share then.
  @MainActor static func file(of recap: Recap, _ words: RecapWords, _ pictures: MemoryPictures) async -> URL? {
    var images: [RecapPhoto: CGImage] = [:]
    for photo in recap.spread(6) {
      guard let image = await pictures.get(photo.photo, .screen, side: 720) else { return nil }
      images[photo] = image
    }
    if images.isEmpty { return nil }
    let renderer = ImageRenderer(
      content: RecapPoster(recap: recap, words: words, corner: 0) { photo in
        Color.clear.overlay { if let image = images[photo] { Image(decorative: image, scale: 1).resizable().scaledToFill() } }.clipped()
      }
      .frame(width: 360))
    renderer.scale = 3
    renderer.isOpaque = true
    guard let image = renderer.cgImage else { return nil }
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("recap", isDirectory: true)
    let url = folder.appendingPathComponent("recap-\(recap.year.map { "\($0)" } ?? "all-time").jpg")
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    guard let file = CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil) else { return nil }
    CGImageDestinationAddImage(file, image, [kCGImageDestinationLossyCompressionQuality: 0.92] as CFDictionary)
    return CGImageDestinationFinalize(file) ? url : nil
  }
}
