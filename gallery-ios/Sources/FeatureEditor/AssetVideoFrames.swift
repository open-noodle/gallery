import AVFoundation
import CoreGraphics
import CoreModel
import Foundation

/// Frames read with AVFoundation from a video the app opens: for a server video, the untrimmed original through the same
/// loader the viewer plays with, so certificates, basic auth and headers apply (4.6).
public struct AssetVideoFrames: VideoFrames {
  private let open: @Sendable (RemoteId) async throws -> AVAsset

  public init(_ open: @escaping @Sendable (RemoteId) async throws -> AVAsset) { self.open = open }

  public func frames(_ id: RemoteId, at times: [Double], height: Int) async throws -> [CGImage?] {
    let asset = try await open(id)
    let generator = AVAssetImageGenerator(asset: asset)
    generator.appliesPreferredTrackTransform = true
    generator.maximumSize = CGSize(width: 0, height: max(height, 1))
    // Near enough for a strip, and much quicker than the exact frame.
    let near = CMTime(seconds: 0.1, preferredTimescale: 600)
    generator.requestedTimeToleranceBefore = near
    generator.requestedTimeToleranceAfter = near
    var out: [CGImage?] = []
    for t in times {
      try Task.checkCancellation()
      out.append(try? await generator.image(at: CMTime(seconds: t, preferredTimescale: 600)).image)
    }
    return out
  }
}
