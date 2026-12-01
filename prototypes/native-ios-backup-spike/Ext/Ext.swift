import ExtensionFoundation
import Foundation
import Photos

@main
class SpikeExtension: PHBackgroundResourceUploadJobExtension {
  required init() {}

  /// Seven of the newest photos and one Live Photo pair, once.
  func processJobs() async -> PHBackgroundResourceUploadProcessingResult {
    let lib = PHPhotoLibrary.shared()
    await Net.log("ext", "processJobs, access \(PHPhotoLibrary.authorizationStatus(for: .readWrite).rawValue), limit \(PHAssetResourceUploadJob.jobLimit)")
    do {
      let done = PHAssetResourceUploadJob.fetchJobs(action: .acknowledge, options: nil)
      for i in 0..<done.count {
        let j = done.object(at: i)
        await Net.log("ext", "ack state \(j.state.rawValue) headers \(j.responseHeaderFields ?? [:]) error \(String(describing: j.error)) resource \(PHAssetResource.assetResource(forUploadJob: j) != nil)")
        try await lib.performChanges { PHAssetResourceUploadJobChangeRequest(for: j)?.acknowledge() }
      }
      let u = UserDefaults.standard
      if u.bool(forKey: "made") {
        // Afterwards: whatever was taken since, and only that.
        let since = Date(timeIntervalSince1970: 1796136373)
        var seen = Set(u.stringArray(forKey: "seen") ?? [])
        let o = PHFetchOptions()
        o.predicate = NSPredicate(format: "creationDate > %@", since as NSDate)
        let fresh = PHAsset.fetchAssets(with: o)
        var n = 0
        for i in 0..<fresh.count {
          let x = fresh.object(at: i)
          guard seen.insert(x.localIdentifier).inserted else { continue }
          for r in PHAssetResource.assetResources(for: x) where [.photo, .pairedVideo, .video].contains(r.type) {
            var q = URLRequest(url: URL(string: "\(Net.base)/raw?new=\(Int(Date().timeIntervalSince(x.creationDate ?? Date())))s")!)
            q.httpMethod = "POST"
            let request = q
            try await lib.performChanges { _ = PHAssetResourceUploadJobChangeRequest.creationRequestForJob(destination: request, resource: r) }
            n += 1
          }
        }
        u.set(Array(seen), forKey: "seen")
        let left = PHAssetResourceUploadJob.fetchJobs(action: .process, options: nil).count
        await Net.log("ext", "new jobs \(n), still running \(left)")
        return left > 0 ? .processing : .completed
      }
      let o = PHFetchOptions()
      o.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
      o.fetchLimit = 60
      let a = PHAsset.fetchAssets(with: .image, options: o)
      var pick: [PHAsset] = []
      var live: PHAsset?
      for i in 0..<a.count {
        let x = a.object(at: i)
        if x.mediaSubtypes.contains(.photoLive) { live = live ?? x } else if pick.count < 7 { pick.append(x) }
      }
      if let live { pick.append(live) }
      await Net.log("ext", "picked \(pick.count) of the newest \(a.count), a Live Photo among them: \(live != nil)")
      var n = 0
      for x in pick {
        for r in PHAssetResource.assetResources(for: x) where [.photo, .pairedVideo, .fullSizePhoto].contains(r.type) {
          var q = URLRequest(url: URL(string: "\(Net.base)/raw?n=\(n)")!)
          q.httpMethod = "POST"
          q.setValue("token=spike", forHTTPHeaderField: "Cookie")
          q.setValue("native-spike", forHTTPHeaderField: "x-gallery-app")
          q.setValue("type-\(r.type.rawValue)", forHTTPHeaderField: "x-gallery-part")
          let request = q
          try await lib.performChanges { _ = PHAssetResourceUploadJobChangeRequest.creationRequestForJob(destination: request, resource: r) }
          n += 1
        }
      }
      UserDefaults.standard.set(true, forKey: "made")
      await Net.log("ext", "created \(n) jobs")
      return .processing
    } catch {
      await Net.log("ext", "error \(error)")
      return .failure
    }
  }

  func willTerminate() async { await Net.log("ext", "willTerminate") }
}
