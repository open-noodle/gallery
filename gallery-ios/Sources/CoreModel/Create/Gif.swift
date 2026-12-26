/// Writes an animated GIF, byte for byte what the web's `gif.ts` writes: `gallery-android/fixtures/creations` checks it. The system
/// has a writer too, but it would choose other colours for the same flipbook.
public enum Gif {
  /// Red, green, blue and alpha of every pixel.
  public struct Image: Sendable {
    let width, height: Int
    let pixels: [UInt8]

    public init(width: Int, height: Int, pixels: [UInt8]) {
      precondition(width > 0 && height > 0 && pixels.count == width * height * 4)
      (self.width, self.height, self.pixels) = (width, height, pixels)
    }
  }

  private static let mostColors = 256
  /// Colours are counted and looked up with 5 bits each.
  private static let bins = 1 << 15
  /// Added before a colour is looked up, so an even sky becomes a fine pattern instead of stripes. It is the same in every frame, so
  /// what does not move does not flicker.
  private static let pattern = [0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5].map { $0 - 7 }

  private static func binOf(_ red: Int, _ green: Int, _ blue: Int) -> Int { (red >> 3) << 10 | (green >> 3) << 5 | blue >> 3 }

  /// The file: `order` says which image is shown when, each for `delay` hundredths of a second, over and over. All have one size.
  public static func file(_ images: [Image], order: [Int], delay: Int) -> [UInt8] {
    let palette = colors(of: images)
    var known = [Int16](repeating: -1, count: bins)
    // An image that is shown twice is compressed once.
    let frames = images.map { compress(indices($0, palette, &known)) }

    func short(_ value: Int) -> [UInt8] { [UInt8(value & 255), UInt8(value >> 8)] }
    let size = short(images[0].width) + short(images[0].height)
    var file = Array("GIF89a".utf8) + size + [0xF7, 0, 0]
    file += palette.map(UInt8.init) + [UInt8](repeating: 0, count: mostColors * 3 - palette.count)
    file += [0x21, 0xFF, 11] + Array("NETSCAPE2.0".utf8) + [3, 1, 0, 0, 0]
    for frame in order {
      file += [0x21, 0xF9, 4, 4] + short(delay) + [0, 0, 0x2C, 0, 0, 0, 0] + size + [0, 8]
      file += frames[frame]
    }
    return file + [0x3B]
  }

  private struct Bin {
    let index, count: Int
    let color: [Int]
  }

  private struct Box {
    let bins: [Bin]
    let total: Int
    /// The one its colours differ most in.
    let channel: Int
    /// How far it is from being one colour.
    let weight: Int

    init(_ bins: [Bin]) {
      var channel = 0, range = 0
      for candidate in [1, 0, 2] {
        var low = 255, high = 0
        for bin in bins { (low, high) = (min(low, bin.color[candidate]), max(high, bin.color[candidate])) }
        if high - low > range { (channel, range) = (candidate, high - low) }
      }
      total = bins.reduce(0) { $0 + $1.count }
      (self.bins, self.channel, weight) = (bins, channel, total * range * range)
    }
  }

  /// At most 256 colours for all images together, by splitting the group of colours that is furthest from being one.
  private static func colors(of images: [Image]) -> [Int] {
    var counts = [Int](repeating: 0, count: bins), sums = [Int](repeating: 0, count: bins * 3)
    for image in images {
      image.pixels.withUnsafeBufferPointer { pixels in
        for at in stride(from: 0, to: pixels.count, by: 4) {
          let (red, green, blue) = (Int(pixels[at]), Int(pixels[at + 1]), Int(pixels[at + 2])), bin = binOf(red, green, blue)
          counts[bin] += 1
          sums[bin * 3] += red
          sums[bin * 3 + 1] += green
          sums[bin * 3 + 2] += blue
        }
      }
    }
    func mean(_ sum: Int, _ count: Int) -> Int { (2 * sum + count) / (2 * count) }

    var boxes = [Box(counts.indices.filter { counts[$0] > 0 }.map { bin in
      Bin(index: bin, count: counts[bin], color: (0..<3).map { mean(sums[bin * 3 + $0], counts[bin]) })
    })]
    while boxes.count < mostColors {
      var widest = 0
      for index in boxes.indices where boxes[index].weight > boxes[widest].weight { widest = index }
      let box = boxes[widest]
      if box.weight == 0 { break }
      let sorted = box.bins.sorted { ($0.color[box.channel], $0.index) < ($1.color[box.channel], $1.index) }
      var split = 0, before = 0
      repeat {
        before += sorted[split].count
        split += 1
      } while split < sorted.count - 1 && 2 * (before + sorted[split].count) <= box.total
      boxes[widest] = Box(Array(sorted[..<split]))
      boxes.append(Box(Array(sorted[split...])))
    }
    return boxes.flatMap { box in
      (0..<3).map { channel in mean(box.bins.reduce(0) { $0 + $1.count * $1.color[channel] }, box.total) }
    }
  }

  /// For every pixel the place of its colour in the palette. `known` keeps those looked up before.
  private static func indices(_ image: Image, _ palette: [Int], _ known: inout [Int16]) -> [UInt8] {
    func nearest(_ bin: Int) -> Int16 {
      let red = (bin >> 10) << 3 + 4, green = ((bin >> 5) & 31) << 3 + 4, blue = (bin & 31) << 3 + 4
      var best = 0, least = Int.max
      for color in 0..<palette.count / 3 {
        let r = red - palette[color * 3], g = green - palette[color * 3 + 1], b = blue - palette[color * 3 + 2]
        let distance = 3 * r * r + 6 * g * g + b * b
        if distance < least { (best, least) = (color, distance) }
      }
      return Int16(best)
    }
    func clamp(_ value: Int) -> Int { max(0, min(255, value)) }
    let (width, count) = (image.width, image.width * image.height)
    return image.pixels.withUnsafeBufferPointer { pixels in
      pattern.withUnsafeBufferPointer { pattern in
        [UInt8](unsafeUninitializedCapacity: count) { indices, size in
          for index in 0..<count {
            let step = pattern[(index / width % 4) * 4 + index % width % 4], at = index * 4
            let bin = binOf(clamp(Int(pixels[at]) + step), clamp(Int(pixels[at + 1]) + step), clamp(Int(pixels[at + 2]) + step))
            if known[bin] < 0 { known[bin] = nearest(bin) }
            indices[index] = UInt8(known[bin])
          }
          size = count
        }
      }
    }
  }

  /// The compression of GIF: codes of 9 to 12 bits for runs of colours seen before, in blocks of up to 255 bytes.
  private static func compress(_ indices: [UInt8]) -> [UInt8] {
    let clear = 256, end = 257
    // The code of a run with one more colour, or 0.
    var longer = [UInt16](repeating: 0, count: 4096 * 256)
    // The length of a block stands before it and is filled in once it is known.
    var out: [UInt8] = [0], block = 0
    out.reserveCapacity(indices.count)
    var bits = 0, held = 0, width = 9, free = end + 1

    func push(_ byte: Int) {
      out.append(UInt8(byte))
      if out.count - block == 256 {
        out[block] = 255
        block = out.count
        out.append(0)
      }
    }
    func put(_ code: Int) {
      bits |= code << held
      held += width
      while held >= 8 {
        push(bits & 255)
        bits >>= 8
        held -= 8
      }
    }

    put(clear)
    var run = Int(indices[0])
    for color in indices.dropFirst() {
      let key = run * 256 + Int(color)
      if longer[key] > 0 {
        run = Int(longer[key])
        continue
      }
      put(run)
      if free == 4096 {
        put(clear)
        longer.withUnsafeMutableBufferPointer { $0.update(repeating: 0) }
        (width, free) = (9, end + 1)
      } else {
        longer[key] = UInt16(free)
        if free == 1 << width { width += 1 }
        free += 1
      }
      run = Int(color)
    }
    put(run)
    if free == 1 << width, width < 12 { width += 1 }
    put(end)
    if held > 0 { push(bits & 255) }
    // An empty block is the end.
    out[block] = UInt8(out.count - block - 1)
    if out[block] > 0 { out.append(0) }
    return out
  }
}
