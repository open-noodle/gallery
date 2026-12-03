import CoreAPI
import Foundation
import Photos

/// Whether the system calls the upload extension (9c), from iOS 27, the form of the extension this app has (spec finding 1b).
/// Its jobs are not photos: cancelling them on sign-out is the only change this makes, in the one file of the app allowed to.
public struct SystemUploadExtension: UploadExtensionSwitch {
  public init() {}

  public var isAvailable: Bool {
    #if os(iOS)
      if #available(iOS 27, *) { return true }
    #endif
    return false
  }

  public var isEnabled: Bool {
    #if os(iOS)
      if #available(iOS 27, *) { return PHPhotoLibrary.shared().uploadJobExtensionEnabled }
    #endif
    return false
  }

  public var preventsExpensiveNetwork: Bool? {
    #if os(iOS)
      if #available(iOS 27, *), PHPhotoLibrary.shared().uploadJobExtensionEnabled {
        return PHPhotoLibrary.shared().uploadJobExtensionOptions?.preventsExpensiveNetworkAccess
      }
    #endif
    return nil
  }

  public func enable(preventsExpensiveNetwork: Bool) throws {
    #if os(iOS)
      guard #available(iOS 27, *) else { return }
      let options = PHAssetResourceUploadJobOptions()
      options.preventsExpensiveNetworkAccess = preventsExpensiveNetwork
      let library = PHPhotoLibrary.shared()
      // Enabling twice fails (spike 9a, error 3202): an enabled one only gets its options.
      if library.uploadJobExtensionEnabled {
        try library.setUploadJobExtensionOptions(options)
      } else {
        try library.enableUploadJobExtension(with: options)
      }
    #endif
  }

  public func disable() throws {
    #if os(iOS)
      guard #available(iOS 27, *), PHPhotoLibrary.shared().uploadJobExtensionEnabled else { return }
      try PHPhotoLibrary.shared().disableUploadJobExtension()
    #endif
  }

  public func cancelAll() async {
    #if os(iOS)
      guard #available(iOS 27, *) else { return }
      let running = PHAssetResourceUploadJob.fetchJobs(action: .process, options: nil)
      guard running.count > 0 else { return }
      var jobs: [PHAssetResourceUploadJob] = []
      running.enumerateObjects { job, _, _ in jobs.append(job) }
      let all = jobs
      // Only registered and pending jobs can be cancelled; the rest end by themselves and are acknowledged by the extension.
      try? await PHPhotoLibrary.shared().performChanges {
        for job in all { PHAssetResourceUploadJobChangeRequest(for: job)?.cancel() }
      }
    #endif
  }
}
