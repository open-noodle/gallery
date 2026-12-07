import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization
import Testing
@testable import CoreDevice

/// The one way around `DeviceDeletionSwitch` (owner, 2026-12-03): photos the server deleted, read again, and only after the
/// system asked.
struct DeletedOnServerCopiesTests {
  final class System: DeletedOnServerRemover {
    let state = Mutex<(asked: [Set<DeviceKey>], declines: Bool)>(([], false))
    var asked: [Set<DeviceKey>] { state.withLock { $0.asked } }
    func remove(_ allowance: DeletedOnServerAllowance) async throws -> Set<DeviceKey> {
      let declines = state.withLock { state in
        state.asked.append(Set(allowance.photos))
        return state.declines
      }
      if declines { throw CocoaError(.userCancelled) }
      return Set(allowance.photos)
    }
  }

  private let phone = Phone(), system = System()

  private func sha1(_ text: String) -> Data { Data(Insecure.SHA1.hash(data: Data(text.utf8))) }

  /// As the backup screen offers it: the bytes the server had, at the version they were read at.
  private func offer(_ id: String, had: String, inherited: Bool = false) async throws -> DeletedOnServer {
    let photo = try #require(try await phone.photos([DeviceKey(id)]).first)
    return DeletedOnServer(
      device: DeviceKey(id), row: RowKey(low: 1), name: photo.name, createdAt: 0, sha1: sha1(had), version: photo.version,
      isInherited: inherited, isInTrash: true
    )
  }

  @Test func whatIsAsTheServerHadItGoesAfterTheQuestionAndNothingElse() async throws {
    let same = phone.add("same"), other = phone.add("other"), live = phone.add("live", video: "moving")
    let offers = [
      try await offer(same, had: "bytes of same"),
      // Not the bytes the server had: never deleted, whatever the list said.
      try await offer(other, had: "bytes of something else"),
      // A Live Photo's still is what the server compared; its video went with it there.
      try await offer(live, had: "bytes of live"),
    ]
    let done = await DeletedOnServerCopies(phone, phone, remover: system).remove(offers)
    #expect(done.deleted == [DeviceKey(same), DeviceKey(live)] && done.kept == [DeviceKey(other): .differs] && !done.declined)
    #expect(system.asked == [[DeviceKey(same), DeviceKey(live)]])
  }

  @Test func onlyInICloudItGoesOnlyWhenItsChecksumWasItsOwnAtThisVersion() async throws {
    let own = phone.add("own"), inherited = phone.add("inherited"), edited = phone.add("edited")
    let offers = [
      try await offer(own, had: "bytes of own"), try await offer(inherited, had: "bytes of inherited", inherited: true),
      try await offer(edited, had: "bytes of edited"),
    ]
    phone.edit(edited, "the edit")
    for id in [own, inherited, edited] { phone.offload(id) }
    let done = await DeletedOnServerCopies(phone, phone, remover: system).remove(offers)
    #expect(done.deleted == [DeviceKey(own)])
    #expect(done.kept == [DeviceKey(inherited): .inCloud, DeviceKey(edited): .inCloud])
  }

  @Test func aDeclinedQuestionDeletesNothingAndOneThatIsGoneIsNotAsked() async throws {
    let a = phone.add("a")
    let offers = [try await offer(a, had: "bytes of a")]
    system.state.withLock { $0.declines = true }
    let declined = await DeletedOnServerCopies(phone, phone, remover: system).remove(offers)
    #expect(declined.declined && declined.deleted.isEmpty)
    phone.delete(a)
    let gone = await DeletedOnServerCopies(phone, phone, remover: system).remove(offers)
    #expect(gone.kept == [DeviceKey(a): .gone] && system.asked.count == 1)
    #expect(await DeletedOnServerCopies(phone, phone, remover: system).remove([]).deleted.isEmpty && system.asked.count == 1)
  }

  /// The general way follows the switch, on since the owner's decision of 2026-12-06; what stands in where there is none asks
  /// nobody. This way needs neither.
  @Test func theGeneralWayFollowsTheSwitch() async {
    #expect(DeviceDeletionSwitch.isOn)
    let key = DeviceKey(phone.add("a"))
    let general = CheckedDeletion(phone, phone, server: CheckedDeletionTests.Server(), remover: CheckedDeletionTests.Remover())
    #expect(general.isAllowed == DeviceDeletionSwitch.isOn)
    #expect(await NoDeviceDeletion().deleteEverywhere([key]).deleted.isEmpty && !NoDeviceDeletion().isAllowed)
    #expect(await NoDeletedOnServerRemoval().remove([]).deleted.isEmpty)
  }
}
