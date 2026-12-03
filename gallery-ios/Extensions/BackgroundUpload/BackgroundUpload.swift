import CoreHTTP
import CoreModel
import ExtensionFoundation
import Foundation
import Photos
import ShareHandOver

/// The system's upload extension (spec 4.5, slice 9c): iOS sends photos the app has never seen while the app is closed. It
/// runs only where the app enabled it, which it does only when it has written the rules this follows; it sends with the
/// share extension's upload key, never the account's token. What it heard goes into outcome files the app's journal takes in.
@main
final class BackgroundUpload: PHBackgroundResourceUploadJobExtension {
  private let stop = StopFlag()

  required init() {}

  func processJobs() async -> PHBackgroundResourceUploadProcessingResult {
    guard let jobs = UploadJobs.make(stop) else { return .completed }
    do {
      return try await jobs.process()
    } catch {
      return .failure
    }
  }

  func willTerminate() async { stop.set() }
}
