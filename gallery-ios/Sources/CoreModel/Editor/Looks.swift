import Foundation

/// One-tap looks (`web/src/lib/gallery/edit/looks.ts`). A look is only a set of slider values, so the server stores and draws
/// nothing new, and every look can be changed by hand afterwards.
public enum Look: String, CaseIterable, Hashable, Sendable {
  case vivid, warm, cool, golden, soft, film, faded, dramatic, mono, noir

  private var values: [ImageAdjust.Amount: Double] {
    switch self {
    case .vivid: [.contrast: 12, .vibrance: 45, .saturation: 8, .shadows: 12]
    case .warm: [.warmth: 40, .exposure: 4, .vibrance: 12]
    case .cool: [.warmth: -38, .contrast: 6, .tint: 4]
    case .golden: [.warmth: 62, .tint: 10, .highlights: -25, .shadows: 25, .vignette: 18]
    case .soft: [.contrast: -16, .shadows: 28, .highlights: -18, .fade: 22, .exposure: 5]
    case .film: [.fade: 34, .warmth: 14, .contrast: 10, .saturation: -14, .highlights: -20]
    case .faded: [.fade: 68, .saturation: -28, .contrast: -8]
    case .dramatic: [.contrast: 34, .highlights: -30, .shadows: -10, .saturation: -12, .vignette: 38]
    case .mono: [.saturation: -100, .contrast: 10]
    case .noir: [.saturation: -100, .contrast: 46, .shadows: -30, .vignette: 55]
    }
  }

  /// At `strength` percent. It takes the place of the other sliders; a negative stays inverted.
  public func adjust(strength: Double, invert: Bool = false) -> ImageAdjust {
    ImageAdjust(values.mapValues { webRound($0 * strength / 100) }, invert: invert)
  }
}

/// The Auto button: values for the same sliders, worked out from the tones of the photo as it was taken
/// (`web/src/lib/gallery/edit/auto-adjust.ts`). The rules follow the auto adjustment of RapidRAW
/// (https://github.com/CyberTimon/RapidRAW, AGPL-3.0), with two differences the web's file explains.
public func autoAdjust(rgba: [UInt8], invert: Bool = false) -> ImageAdjust {
  var adjust = ImageAdjust(invert: invert)
  let count = Double(rgba.count / 4)
  guard count > 0 else { return adjust }
  var brightness = [Int](repeating: 0, count: 256)
  var saturation = 0.0, chroma = 0.0, red = 0.0, blue = 0.0
  for i in stride(from: 0, to: rgba.count, by: 4) {
    func channel(_ c: Int) -> Double { Double(invert ? 255 - rgba[i + c] : rgba[i + c]) }
    let r = channel(0), g = channel(1), b = channel(2)
    if rgba[i + 3] != 0 { brightness[Int(webRound(0.213 * r + 0.715 * g + 0.072 * b))] += 1 }
    let most = max(r, g, b), spread = most - min(r, g, b)
    saturation += most == 0 ? 0 : spread / most
    chroma += spread / 255
    red += r
    blue += b
  }
  /// The part of the photo from one tone up to another.
  func share(_ from: Double, _ to: Double) -> Double {
    let low = min(max(Int(from.rounded(.up)), 0), 256), high = min(max(Int(to.rounded(.up)), low), 256)
    return Double(brightness[low..<high].reduce(0, +)) / count
  }
  /// The tone below which a part of the pixels lie.
  func tone(_ part: Double) -> Double {
    var seen = 0
    return Double(brightness.firstIndex { n in
      seen += n
      return Double(seen) >= count * part
    } ?? -1)
  }
  func between(_ v: Double, _ low: Double, _ high: Double) -> Double { webRound(min(max(v, low), high)) }

  let darkest = tone(0.01), middle = tone(0.5), brightest = tone(0.99)
  let white = share(250, 256), bright = share(240, 256)
  let wanted = 1 + (120 / max(middle, 12) - 1) * 0.45
  if wanted > 1 {
    adjust[.exposure] = between((min(wanted, 247 / max(brightest, 12), 1.6) - 1) * 100, 0, 60)
  } else if white < 0.005 {
    adjust[.exposure] = between((wanted - 1) * 40, -8, 0)
  }
  let lift = 1 + adjust[.exposure] / 100
  let range = max((brightest - darkest) * lift, 1)
  adjust[.contrast] = between((220 / range - 1) * (bright > 0.02 ? 10 : 20), 0, 22)
  let dark = share(0, 32 / lift)
  adjust[.shadows] = dark > 0.05 ? between(dark * 60, 0, 40) : 0
  adjust[.highlights] = bright > 0.02 ? between((white - bright) * 92, -30, 0) : 0
  if chroma / count > 0.02 {
    adjust[.vibrance] = between((0.2 - saturation / count) * 120, 0, 20)
    // The orange base of a film negative is a cast that nobody meant.
    adjust[.warmth] = invert ? between((blue - red) / (red + blue) * 250, -25, 25) : 0
  }
  return adjust
}
