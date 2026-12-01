import CoreGraphics
import Foundation
import ImageIO
import UniformTypeIdentifiers

/// The square of a photo that becomes the profile picture. Pure: where a finger and a zoom put it.
struct CropFrame: Hashable, Sendable {
  /// Of the photo, in pixels.
  let width: Double
  let height: Double
  /// 1 shows the whole shorter side.
  private(set) var zoom = 1.0
  /// The middle of the square, as a share of the photo.
  private(set) var x = 0.5
  private(set) var y = 0.5

  static let most = 5.0

  init(width: Double, height: Double) {
    self.width = max(width, 1)
    self.height = max(height, 1)
  }

  /// Of the square, in pixels of the photo.
  var side: Double { min(width, height) / zoom }

  var square: CGRect { CGRect(x: x * width - side / 2, y: y * height - side / 2, width: side, height: side) }

  /// `zoom` times as large, around the middle.
  mutating func scale(to zoom: Double) {
    self.zoom = min(max(zoom, 1), Self.most)
    keep()
  }

  /// By so many pixels of the photo.
  mutating func move(_ dx: Double, _ dy: Double) {
    x += dx / width
    y += dy / height
    keep()
  }

  /// The square never leaves the photo.
  private mutating func keep() {
    let halfX = side / 2 / width, halfY = side / 2 / height
    x = min(max(x, halfX), 1 - halfX)
    y = min(max(y, halfY), 1 - halfY)
  }

  /// As it is sent: no larger than 1,024, opaque, because the server refuses transparent pixels.
  func jpeg(_ image: CGImage, longest: Int = 1_024) -> Data? {
    let cut = square.integral.intersection(CGRect(x: 0, y: 0, width: image.width, height: image.height))
    guard let part = image.cropping(to: cut) else { return nil }
    let side = min(longest, Int(cut.width), Int(cut.height))
    guard side > 0, let space = CGColorSpace(name: CGColorSpace.sRGB), let context = CGContext(
      data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0, space: space,
      bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue)
    else { return nil }
    let all = CGRect(x: 0, y: 0, width: side, height: side)
    context.setFillColor(CGColor(gray: 1, alpha: 1))
    context.fill(all)
    context.interpolationQuality = .high
    context.draw(part, in: all)
    let out = NSMutableData()
    guard let done = context.makeImage(),
          let target = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil)
    else { return nil }
    CGImageDestinationAddImage(target, done, [kCGImageDestinationLossyCompressionQuality: 0.9] as CFDictionary)
    return CGImageDestinationFinalize(target) ? out as Data : nil
  }
}

#if canImport(UIKit)
import GalleryStrings
import Observation
import SwiftUI
import UIDesign
import UIMotion

@MainActor @Observable final class CropModel {
  enum State { case loading, failed, ready, sending }

  private(set) var state = State.loading
  private(set) var image: CGImage?
  var frame = CropFrame(width: 1, height: 1)
  @ObservationIgnored var close: () -> Void = {}
  @ObservationIgnored private let load: () async -> CGImage?
  @ObservationIgnored private let send: (Data) async -> Bool

  init(load: @escaping () async -> CGImage?, send: @escaping (Data) async -> Bool) {
    self.load = load
    self.send = send
  }

  func start() async {
    state = .loading
    image = await load()
    guard let image else { return state = .failed }
    frame = CropFrame(width: Double(image.width), height: Double(image.height))
    state = .ready
  }

  func done() async {
    guard state == .ready, let image else { return }
    state = .sending
    let frame = frame
    // Pixels are copied: not in the way of the screen.
    let box = Sent(image: image)
    let data = await Task.detached { frame.jpeg(box.image) }.value
    if let data, await send(data) { close() } else { state = data == nil ? .failed : .ready }
  }

  private struct Sent: @unchecked Sendable { let image: CGImage }
}

/// A photo under a round window: what is in it becomes the profile picture.
struct ProfileCropScreen: View {
  let model: CropModel
  @Environment(\.strings) private var tr
  @State private var zoomAt: Double?
  @State private var movedBy = CGSize.zero

  var body: some View {
    NavigationStack {
      GeometryReader { geo in
        let side = max(80, min(geo.size.width, geo.size.height) - 40)
        ZStack {
          switch model.state {
          case .loading: ProgressView()
          case .failed:
            EmptyCrop(title: tr(S.errors_unable_to_set_profile_picture), retry: tr(S.retry)) { Task { await model.start() } }
          case .ready, .sending: if let image = model.image { photo(image, side) }
          }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
      }
      .background(Color.black)
      .navigationTitle(tr(S.set_profile_picture))
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(S.cancel), systemImage: "xmark") { model.close() }.keyboardShortcut(.cancelAction)
        }
        ToolbarItem(placement: .confirmationAction) {
          if model.state == .sending {
            ProgressView()
          } else {
            Button(tr(S.done), systemImage: "checkmark") { Task { await model.done() } }
              .disabled(model.state != .ready).keyboardShortcut(.defaultAction).accessibilityIdentifier("crop-done")
          }
        }
      }
    }
    .preferredColorScheme(.dark)
    .task { await model.start() }
  }

  private func photo(_ image: CGImage, _ side: CGFloat) -> some View {
    // The square of the frame fills the window.
    let scale = side / CGFloat(model.frame.side), square = model.frame.square
    return Image(decorative: image, scale: 1).resizable()
      .frame(width: CGFloat(model.frame.width) * scale, height: CGFloat(model.frame.height) * scale)
      .offset(
        x: (CGFloat(model.frame.width) / 2 - square.midX) * scale, y: (CGFloat(model.frame.height) / 2 - square.midY) * scale)
      .frame(width: side, height: side)
      .overlay { Window(side: side).fill(.black.opacity(0.55), style: FillStyle(eoFill: true)).allowsHitTesting(false) }
      .overlay { Circle().strokeBorder(.white.opacity(0.9), lineWidth: 1.5).allowsHitTesting(false) }
      .contentShape(Rectangle())
      .gesture(drag(scale).simultaneously(with: pinch))
      .accessibilityElement()
      .accessibilityLabel(tr(S.crop_move_and_zoom))
      .accessibilityValue(model.frame.zoom.formatted(.percent.precision(.fractionLength(0))))
      .accessibilityAdjustableAction { direction in
        model.frame.scale(to: model.frame.zoom * (direction == .increment ? 1.25 : 0.8))
      }
      .accessibilityIdentifier("crop")
  }

  private func drag(_ scale: CGFloat) -> some Gesture {
    DragGesture().onChanged { g in
      let dx = g.translation.width - movedBy.width, dy = g.translation.height - movedBy.height
      movedBy = g.translation
      model.frame.move(-Double(dx / scale), -Double(dy / scale))
    }.onEnded { _ in movedBy = .zero }
  }

  private var pinch: some Gesture {
    MagnifyGesture().onChanged { g in
      let start = zoomAt ?? model.frame.zoom
      zoomAt = start
      model.frame.scale(to: start * g.magnification)
    }.onEnded { _ in zoomAt = nil }
  }

  /// All but the circle, far beyond the square: the photo is larger than it.
  private struct Window: Shape {
    let side: CGFloat
    func path(in rect: CGRect) -> Path {
      var path = Path(rect.insetBy(dx: -4_000, dy: -4_000))
      path.addEllipse(in: CGRect(x: rect.midX - side / 2, y: rect.midY - side / 2, width: side, height: side))
      return path
    }
  }
}

private struct EmptyCrop: View {
  let title: String
  let retry: String
  let action: () -> Void

  var body: some View {
    ContentUnavailableView {
      Label(title, systemImage: "photo.badge.exclamationmark")
    } actions: {
      Button(retry, action: action).buttonStyle(.borderedProminent)
    }
  }
}
#endif
