import AVFoundation
import CoreImage
import Foundation
import ImageIO
import Photos
import UIKit
import UniformTypeIdentifiers

/// Makes files. Every one has other bytes.
enum Media {
  static func folder() throws -> URL {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("media-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    return folder
  }

  static func image(_ hue: Double, width: Int = 320, height: Int = 240) -> CGImage {
    let size = CGSize(width: width, height: height)
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    return UIGraphicsImageRenderer(size: size, format: format).image { context in
      UIColor(hue: hue, saturation: 0.8, brightness: 0.9, alpha: 1).setFill()
      context.fill(CGRect(origin: .zero, size: size))
      UUID().uuidString.draw(at: CGPoint(x: 8, y: 8), withAttributes: [.foregroundColor: UIColor.white])
    }.cgImage!
  }

  /// `at` becomes the time it was taken, `content` the identifier that joins a Live Photo's two files, `burst` the one the
  /// camera gives every frame of a burst.
  static func jpeg(
    _ name: String = "IMG.JPG", at: String? = nil, content: String? = nil, burst: String? = nil, hue: Double = .random(in: 0...1)
  ) throws -> URL {
    let url = try folder().appendingPathComponent(name)
    let destination = CGImageDestinationCreateWithURL(url as CFURL, UTType.jpeg.identifier as CFString, 1, nil)!
    var properties: [CFString: Any] = [:]
    if let at {
      properties[kCGImagePropertyExifDictionary] = [kCGImagePropertyExifDateTimeOriginal: at, kCGImagePropertyExifDateTimeDigitized: at]
    }
    if let content { properties[kCGImagePropertyMakerAppleDictionary] = ["17": content] }
    if let burst { properties[kCGImagePropertyMakerAppleDictionary] = ["11": burst] }
    CGImageDestinationAddImage(destination, image(hue), properties as CFDictionary)
    guard CGImageDestinationFinalize(destination) else { throw CocoaError(.fileWriteUnknown) }
    return url
  }

  static func gif() throws -> URL {
    let url = try folder().appendingPathComponent("ANIMATED.GIF")
    let destination = CGImageDestinationCreateWithURL(url as CFURL, UTType.gif.identifier as CFString, 2, nil)!
    let frame = [kCGImagePropertyGIFDictionary: [kCGImagePropertyGIFDelayTime: 0.2]] as CFDictionary
    for hue in [0.1, 0.6] { CGImageDestinationAddImage(destination, image(hue), frame) }
    guard CGImageDestinationFinalize(destination) else { throw CocoaError(.fileWriteUnknown) }
    return url
  }

  /// A second of video. With `content`, the one of a Live Photo.
  static func video(_ name: String = "VID.MOV", content: String? = nil) async throws -> URL {
    let url = try folder().appendingPathComponent(name)
    let writer = try AVAssetWriter(outputURL: url, fileType: .mov)
    let input = AVAssetWriterInput(mediaType: .video, outputSettings: [
      AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 320, AVVideoHeightKey: 240,
    ])
    let frames = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: [
      kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32ARGB, kCVPixelBufferWidthKey as String: 320,
      kCVPixelBufferHeightKey as String: 240,
    ])
    writer.add(input)
    var stills: AVAssetWriterInputMetadataAdaptor?
    if let content {
      let item = AVMutableMetadataItem()
      item.key = "com.apple.quicktime.content.identifier" as NSString
      item.keySpace = .quickTimeMetadata
      item.value = content as NSString
      item.dataType = kCMMetadataBaseDataType_UTF8 as String
      writer.metadata = [item]
      var format: CMFormatDescription?
      let spec: [String: Any] = [
        kCMMetadataFormatDescriptionMetadataSpecificationKey_Identifier as String: "mdta/com.apple.quicktime.still-image-time",
        kCMMetadataFormatDescriptionMetadataSpecificationKey_DataType as String: kCMMetadataBaseDataType_SInt8 as String,
      ]
      CMMetadataFormatDescriptionCreateWithMetadataSpecifications(
        allocator: nil, metadataType: kCMMetadataFormatType_Boxed, metadataSpecifications: [spec] as CFArray, formatDescriptionOut: &format
      )
      let adaptor = AVAssetWriterInputMetadataAdaptor(
        assetWriterInput: AVAssetWriterInput(mediaType: .metadata, outputSettings: nil, sourceFormatHint: format)
      )
      writer.add(adaptor.assetWriterInput)
      stills = adaptor
    }
    guard writer.startWriting() else { throw writer.error ?? CocoaError(.fileWriteUnknown) }
    writer.startSession(atSourceTime: .zero)
    if let stills {
      let item = AVMutableMetadataItem()
      item.key = "com.apple.quicktime.still-image-time" as NSString
      item.keySpace = .quickTimeMetadata
      item.value = 0 as NSNumber
      item.dataType = kCMMetadataBaseDataType_SInt8 as String
      stills.append(AVTimedMetadataGroup(
        items: [item], timeRange: CMTimeRange(start: CMTime(value: 1, timescale: 10), duration: CMTime(value: 1, timescale: 100))
      ))
      stills.assetWriterInput.markAsFinished()
    }
    for frame in 0..<10 {
      while !input.isReadyForMoreMediaData { try await Task.sleep(for: .milliseconds(5)) }
      var buffer: CVPixelBuffer?
      CVPixelBufferCreate(nil, 320, 240, kCVPixelFormatType_32ARGB, nil, &buffer)
      guard let buffer else { throw CocoaError(.fileWriteUnknown) }
      CIContext().render(CIImage(cgImage: image(.random(in: 0...1))), to: buffer)
      frames.append(buffer, withPresentationTime: CMTime(value: CMTimeValue(frame), timescale: 10))
    }
    input.markAsFinished()
    await writer.finishWriting()
    if let error = writer.error { throw error }
    return url
  }
}

/// What a person does to their photos.
enum Person {
  static func add(_ files: [(PHAssetResourceType, URL)], at: Date? = nil, place: CLLocation? = nil) async throws -> String {
    try await change {
      let request = PHAssetCreationRequest.forAsset()
      for (type, url) in files {
        let options = PHAssetResourceCreationOptions()
        options.originalFilename = url.lastPathComponent
        request.addResource(with: type, fileURL: url, options: options)
      }
      if let at { request.creationDate = at }
      request.location = place
      return request.placeholderForCreatedAsset!.localIdentifier
    }
  }

  static func photo(_ name: String = "IMG.JPG", at: Date? = nil, place: CLLocation? = nil) async throws -> String {
    try await add([(.photo, try Media.jpeg(name))], at: at, place: place)
  }

  /// A burst as the camera makes it: Photos shows one frame of it. Returns every frame, the one it shows first.
  static func burst(_ count: Int) async throws -> [String] {
    let burst = UUID().uuidString
    for n in 0..<count {
      _ = try await add([(.photo, try Media.jpeg("BURST_\(n).JPG", at: "2026:05:06 07:08:\(String(format: "%02d", n))", burst: burst))])
    }
    let options = PHFetchOptions()
    options.includeAllBurstAssets = true
    // The library joins them a moment after they are added.
    for _ in 0..<100 {
      var frames: [PHAsset] = []
      PHAsset.fetchAssets(withBurstIdentifier: burst, options: options).enumerateObjects { asset, _, _ in frames.append(asset) }
      let shown = frames.filter(\.representsBurst)
      if frames.count == count, shown.count == 1 {
        return (shown + frames.filter { !$0.representsBurst }).map(\.localIdentifier)
      }
      try await Task.sleep(for: .milliseconds(100))
    }
    throw CocoaError(.fileReadUnknown)
  }

  static func livePhoto() async throws -> String {
    let content = UUID().uuidString
    return try await add([(.photo, try Media.jpeg("LIVE.JPG", content: content)), (.pairedVideo, try await Media.video("LIVE.MOV", content: content))])
  }

  static func favorite(_ id: String, _ isFavorite: Bool = true) async throws {
    let asset = asset(id)
    try await change { PHAssetChangeRequest(for: asset).isFavorite = isFavorite }
  }

  static func hide(_ id: String, _ isHidden: Bool = true) async throws {
    let asset = asset(id)
    try await change { PHAssetChangeRequest(for: asset).isHidden = isHidden }
  }

  static func delete(_ id: String) async throws {
    let assets = assets([id])
    try await change { PHAssetChangeRequest.deleteAssets(assets) }
  }

  static func move(_ id: String, to place: CLLocation) async throws {
    let asset = asset(id)
    try await change { PHAssetChangeRequest(for: asset).location = place }
  }

  static func redate(_ id: String, _ date: Date) async throws {
    let asset = asset(id)
    try await change { PHAssetChangeRequest(for: asset).creationDate = date }
  }

  /// A crop, as an editor saves it.
  static func edit(_ id: String, hue: Double = .random(in: 0...1)) async throws {
    let asset = asset(id)
    let output: PHContentEditingOutput = try await withCheckedThrowingContinuation { continuation in
      let options = PHContentEditingInputRequestOptions()
      options.canHandleAdjustmentData = { _ in true }
      asset.requestContentEditingInput(with: options) { input, info in
        guard let input else { return continuation.resume(throwing: CocoaError(.fileReadUnknown, userInfo: ["info": "\(info)"])) }
        continuation.resume(returning: PHContentEditingOutput(contentEditingInput: input))
      }
    }
    output.adjustmentData = PHAdjustmentData(formatIdentifier: "de.opennoodle.test", formatVersion: "1", data: Data("\(hue)".utf8))
    if asset.mediaType == .video {
      try FileManager.default.copyItem(at: try await Media.video(), to: output.renderedContentURL)
    } else {
      let data = UIImage(cgImage: Media.image(hue)).jpegData(compressionQuality: 0.9)!
      try data.write(to: output.renderedContentURL)
    }
    try await change { PHAssetChangeRequest(for: asset).contentEditingOutput = output }
  }

  static func revert(_ id: String) async throws {
    let asset = asset(id)
    try await change { PHAssetChangeRequest(for: asset).revertAssetContentToOriginal() }
  }

  static func album(_ name: String, _ ids: [String] = []) async throws -> String {
    let assets = assets(ids)
    return try await change {
      let request = PHAssetCollectionChangeRequest.creationRequestForAssetCollection(withTitle: name)
      request.addAssets(assets)
      return request.placeholderForCreatedAssetCollection.localIdentifier
    }
  }

  static func put(_ ids: [String], in album: String) async throws {
    let assets = assets(ids), collection = collection(album)
    try await change { PHAssetCollectionChangeRequest(for: collection)!.addAssets(assets) }
  }

  static func take(_ ids: [String], outOf album: String) async throws {
    let assets = assets(ids), collection = collection(album)
    try await change { PHAssetCollectionChangeRequest(for: collection)!.removeAssets(assets) }
  }

  static func rename(_ album: String, _ name: String) async throws {
    let collection = collection(album)
    try await change { PHAssetCollectionChangeRequest(for: collection)!.title = name }
  }

  static func deleteAlbum(_ album: String) async throws {
    let collections = PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: [album], options: nil)
    try await change { PHAssetCollectionChangeRequest.deleteAssetCollections(collections) }
  }

  static func asset(_ id: String) -> PHAsset { assets([id]).firstObject! }

  private static func assets(_ ids: [String]) -> PHFetchResult<PHAsset> {
    let options = PHFetchOptions()
    options.includeHiddenAssets = true
    options.includeAllBurstAssets = true
    return PHAsset.fetchAssets(withLocalIdentifiers: ids, options: options)
  }

  private static func collection(_ id: String) -> PHAssetCollection {
    PHAssetCollection.fetchAssetCollections(withLocalIdentifiers: [id], options: nil).firstObject!
  }

  private final class Box<T>: @unchecked Sendable { var value: T? }

  private static func change<T>(_ body: @escaping () throws -> T) async throws -> T {
    let box = Box<T>()
    nonisolated(unsafe) let body = body
    nonisolated(unsafe) let failed = Box<any Error>()
    try await PHPhotoLibrary.shared().performChanges {
      do { box.value = try body() } catch { failed.value = error }
    }
    if let error = failed.value { throw error }
    return box.value!
  }
}
