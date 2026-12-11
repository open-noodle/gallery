import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// Photos as files, for the system's share sheet (16.5). Each sharing has a folder of its own, which goes when it is over.
public final class ShareFolder: ShareFiles {
  private let folder: URL
  private let device: any DeviceFiles
  private let source: @Sendable () -> (any FileSource)?
  private let log: any AppLog
  private var files: FileManager { .default }

  /// `source` is the session's server; nil while nobody is signed in.
  public init(
    _ folder: URL, device: any DeviceFiles, log: any AppLog, source: @escaping @Sendable () -> (any FileSource)?
  ) {
    self.folder = folder
    self.device = device
    self.log = log
    self.source = source
  }

  public func sweep() { try? files.removeItem(at: folder) }

  public func discard(_ shared: [SharedFile]) {
    // What was made for one sharing is in one folder.
    for url in Set(shared.map { $0.url.deletingLastPathComponent() }) where url.deletingLastPathComponent().path == folder.path {
      try? files.removeItem(at: url)
    }
  }

  public func prepare(
    _ photos: [ViewerRow], _ quality: ShareQuality, progress: @escaping @Sendable (Double) -> Void
  ) async throws -> [SharedFile] {
    let own = folder.appendingPathComponent(UUID().uuidString)
    var attributes: [FileAttributeKey: Any] = [:]
    #if os(iOS)
      attributes[.protectionKey] = FileProtectionType.complete
    #endif
    try files.createDirectory(at: own, withIntermediateDirectories: true, attributes: attributes)
    var out: [SharedFile] = [], names = Set<String>()
    do {
      for (i, photo) in photos.enumerated() {
        try Task.checkCancellation()
        let whole = Progress(done: i, of: photos.count, tell: progress)
        whole.set(0)
        // The name of one that could not be had is free again.
        let before = names
        do {
          if let file = try await file(photo, quality, own, &names, whole) { out.append(file) }
        } catch {
          try Task.checkCancellation()
          names = before
          log.warning("share", "a photo could not be had", error)
        }
      }
      progress(1)
    } catch {
      try? files.removeItem(at: own)
      throw error
    }
    if out.isEmpty { try? files.removeItem(at: own) }
    return out
  }

  /// Of all photos: those before this one, and how far this one is.
  private struct Progress: Sendable {
    let done: Int, of: Int
    let tell: @Sendable (Double) -> Void
    func set(_ fraction: Double) { tell((Double(done) + min(max(fraction, 0), 1)) / Double(max(of, 1))) }
  }

  private func file(
    _ photo: ViewerRow, _ quality: ShareQuality, _ folder: URL, _ names: inout Set<String>, _ progress: Progress
  ) async throws -> SharedFile? {
    if quality == .preview, !photo.isVideo, let remote = photo.ref.remote {
      let url = folder.appendingPathComponent(Self.free(ShareNames.preview(photo), &names))
      do {
        try await fetch(.preview(remote), to: url, progress)
        return SharedFile(url: url)
      } catch {
        try Task.checkCancellation()
        try? files.removeItem(at: url)
        // The edit is on the server alone.
        if photo.isEdited || photo.ref.device == nil { throw error }
      }
    }
    let url = folder.appendingPathComponent(Self.free(ShareNames.original(photo), &names))
    if let device = photo.ref.device, !photo.isEdited {
      do {
        try await self.device.write(device, video: false, to: url) { progress.set($0) }
        return SharedFile(url: url, video: try await motion(photo, device, url, progress))
      } catch {
        try Task.checkCancellation()
        // Gone meanwhile, or in an iCloud that does not answer.
        if photo.ref.remote == nil { throw error }
      }
    }
    guard let remote = photo.ref.remote else { return nil }
    try await fetch(.original(remote, edited: photo.isEdited), to: url, progress)
    guard let motion = photo.motion, !photo.isEdited, !ShareNames.isAndroidMotion(photo.name) else { return SharedFile(url: url) }
    let video = url.deletingPathExtension().appendingPathExtension("MOV")
    do {
      try await fetch(.original(motion, edited: false), to: video, progress)
      return SharedFile(url: url, video: video)
    } catch {
      try Task.checkCancellation()
      try? files.removeItem(at: video)
      return SharedFile(url: url)
    }
  }

  /// A Live Photo whose video cannot be had is shared as its picture.
  private func motion(_ photo: ViewerRow, _ device: DeviceKey, _ url: URL, _ progress: Progress) async throws -> URL? {
    guard photo.isDeviceLive, !photo.isVideo else { return nil }
    let video = url.deletingPathExtension().appendingPathExtension("MOV")
    do {
      try await self.device.write(device, video: true, to: video) { progress.set($0) }
      return video
    } catch {
      try Task.checkCancellation()
      try? files.removeItem(at: video)
      return nil
    }
  }

  private func fetch(_ file: RemoteFile, to url: URL, _ progress: Progress) async throws {
    guard let source = source() else { throw AppError.unauthorized }
    try await FileFetcher(source: source).fetch(file, to: url) { done, total in
      if let total, total > 0 { progress.set(Double(done) / Double(total)) }
    }
  }

  /// The first name that is free: "a.jpg", "a (1).jpg".
  private static func free(_ name: String, _ taken: inout Set<String>) -> String {
    let stem = (name as NSString).deletingPathExtension, suffix = (name as NSString).pathExtension
    var out = name, n = 0
    // A Live Photo's video takes the name with another extension.
    while taken.contains((out as NSString).deletingPathExtension.lowercased()) {
      n += 1
      out = suffix.isEmpty ? "\(stem) (\(n))" : "\(stem) (\(n)).\(suffix)"
    }
    taken.insert((out as NSString).deletingPathExtension.lowercased())
    return out
  }
}

/// What files are called.
enum ShareNames {
  /// No path, and something to call it by.
  static func clean(_ name: String, or other: String) -> String {
    let kept = name.unicodeScalars.filter { $0.value >= 32 }.map { "/\\:".unicodeScalars.contains($0) ? "_" : $0 }
    var text = String(String.UnicodeScalarView(kept)).trimmingCharacters(in: CharacterSet(charactersIn: ". "))
    if text.allSatisfy({ $0 == "_" || $0 == "." }) { text = "" }
    // 255 bytes is the longest a file may be called; the extension matters more than the rest.
    if text.utf8.count > 200 {
      let suffix = (text as NSString).pathExtension.prefix(10)
      text = String(text.unicodeScalars.prefix(40)) + (suffix.isEmpty ? "" : ".\(suffix)")
    }
    return text.isEmpty ? other : text
  }

  static func original(_ photo: ViewerRow) -> String { clean(photo.name, or: photo.ref.remote?.description ?? "photo") }

  static func preview(_ photo: ViewerRow) -> String {
    let stem = (clean(photo.name, or: "") as NSString).deletingPathExtension
    return "\(stem.isEmpty ? photo.ref.remote?.description ?? "photo" : stem)-preview.jpg"
  }

  /// An Android motion photo has its video inside: it is no pair the library takes (`download.repository.dart`).
  static func isAndroidMotion(_ name: String) -> Bool { name.contains(".MP") }
}
