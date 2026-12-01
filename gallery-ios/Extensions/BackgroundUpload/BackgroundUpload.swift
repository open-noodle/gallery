import ExtensionFoundation
import Photos

/// Slice 9c. Never enabled before.
@main
final class BackgroundUpload: PHBackgroundResourceUploadJobExtension {
  required init() {}
  func processJobs() async -> PHBackgroundResourceUploadProcessingResult { .completed }
  func willTerminate() async {}
}
