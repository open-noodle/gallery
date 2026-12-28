/// The colours of a pixel, which the editor can count and hide one by one.
public enum ToneChannel: String, CaseIterable, Hashable, Sendable { case red, green, blue }

/// How many pixels have each of the 256 tones, per colour and in brightness: `tones.ts` of the web, held to it by
/// `editor/editor.json`.
public struct Tones: Equatable, Sendable {
  public private(set) var red = [Int](repeating: 0, count: 256)
  public private(set) var green = [Int](repeating: 0, count: 256)
  public private(set) var blue = [Int](repeating: 0, count: 256)
  public private(set) var brightness = [Int](repeating: 0, count: 256)

  public init(rgba: [UInt8]) {
    for i in stride(from: 0, to: rgba.count - 3, by: 4) where rgba[i + 3] != 0 {
      let r = Int(rgba[i]), g = Int(rgba[i + 1]), b = Int(rgba[i + 2])
      red[r] += 1
      green[g] += 1
      blue[b] += 1
      brightness[Int(webRound(0.213 * Double(r) + 0.715 * Double(g) + 0.072 * Double(b)))] += 1
    }
  }

  public subscript(_ channel: ToneChannel) -> [Int] {
    switch channel {
    case .red: red
    case .green: green
    case .blue: blue
    }
  }

  /// What the others are measured by. Black and white themselves do not count: a burnt-out sky would flatten the rest.
  public static func highest(_ counts: [[Int]]) -> Int { max(counts.flatMap { $0[1..<255] }.max() ?? 1, 1) }

  /// How high each tone stands, 0 to 1. Square roots, so a large even area does not flatten everything else.
  public static func heights(_ counts: [Int], highest: Int) -> [Double] {
    counts.map { min((Double($0) / Double(highest)).squareRoot(), 1) }
  }
}
