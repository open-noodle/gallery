import CoreAPI
import CoreModel
import Foundation
import Security
import Synchronization
import Testing
@testable import FeatureLocked

/// The folder's question (30.1, 30.2), as Android's `LockedModelTest` and Flutter's `pin_auth.page.dart` have it.
@MainActor @Suite(.timeLimit(.minutes(1)))
struct LockedModelTests {
  final class Folder: LockedFolderPort {
    struct State {
      var facts: Result<PinFacts, AppError> = .success(PinFacts(hasPin: true, hasPassword: true))
      var pin = "123456"
      var opened: [String] = []
      var created: [String] = []
      var closed = 0
      var factsAsked = 0
      var failing: AppError.Kind?
    }

    let isOpen = LiveValue(false)
    let state = Mutex(State())

    func facts() async throws -> PinFacts {
      try state.withLock { state in
        state.factsAsked += 1
        return try state.facts.get()
      }
    }

    func create(_ pin: PinCode) async -> PinAnswer {
      state.withLock { state in
        state.created.append(pin.digitsForServer)
        state.pin = pin.digitsForServer
        state.facts = .success(PinFacts(hasPin: true, hasPassword: true))
      }
      return .done
    }

    func change(_ pin: PinCode, to: PinCode) async -> PinAnswer {
      state.withLock { state in
        guard state.pin == pin.digitsForServer else { return .wrong }
        state.pin = to.digitsForServer
        return .done
      }
    }

    func reset(password: String) async -> PinAnswer { password == "secret" ? .done : .wrong }

    func open(_ pin: PinCode) async -> PinAnswer {
      let answer = state.withLock { state -> PinAnswer in
        state.opened.append(pin.digitsForServer)
        if let failing = state.failing { return .failed(failing) }
        return state.pin == pin.digitsForServer ? .done : .wrong
      }
      if answer == .done { isOpen.set(true) }
      return answer
    }

    func close() {
      state.withLock { $0.closed += 1 }
      isOpen.set(false)
    }

    func touched() {}
    func check() {}
  }

  final class Keeper: PinKeeper {
    struct State {
      var kept: String?
      var has = true
      var read: ReadPin?
      var saveAnswer = SavedPin.done
      var reads = 0
    }

    let box = Mutex(State())

    func state() -> BiometricsState { box.withLock { $0.has ? ($0.kept == nil ? .off : .on) : .none } }

    func save(_ pin: PinCode) async -> SavedPin {
      box.withLock { state in
        if state.saveAnswer == .done { state.kept = pin.digitsForServer }
        return state.saveAnswer
      }
    }

    func read() async -> ReadPin {
      box.withLock { state in
        state.reads += 1
        if let read = state.read { return read }
        return state.kept.flatMap { PinCode($0) }.map { .pin($0) } ?? .failed
      }
    }

    func forget() { box.withLock { $0.kept = nil } }
  }

  let folder = Folder()
  let keeper = Keeper()
  let link = LiveValue<ServerLink?>(ServerLink(address: "https://photos.example", state: .reachable))

  func model() -> LockedModel { LockedModel(folder, keeper: keeper, link: link) }

  func settle(_ model: LockedModel, until: (LockedView) -> Bool) async {
    for _ in 0..<500 where !until(model.view) { try? await Task.sleep(for: .milliseconds(2)) }
  }

  func type(_ model: LockedModel, _ digits: String) { for c in digits { model.digit(Int(String(c))!) } }

  func isPin(_ view: LockedView, _ step: PinStep, problem: PinProblem? = nil) -> Bool {
    if case let .pin(now, _, found, false) = view { now == step && found == problem } else { false }
  }

  // MARK: 30.1

  @Test func theFirstTimeAPinIsMadeTypedTwiceAndTheFolderOpens() async {
    folder.state.withLock { $0.facts = .success(PinFacts(hasPin: false, hasPassword: true)) }
    let model = model()
    var said: [LockedMessage] = []
    model.onMessage = { said.append($0) }
    model.enter()
    await settle(model) { isPin($0, .new) }
    type(model, "111111")
    #expect(isPin(model.view, .confirmNew))
    type(model, "222222")
    #expect(isPin(model.view, .new, problem: .notTheSame), "two that differ start again")
    type(model, "111111")
    type(model, "111111")
    await settle(model) { $0 == .open }
    #expect(model.view == .open && folder.state.withLock { $0.created } == ["111111"] && said == [.pinMade])
  }

  @Test func aWrongPinSaysSoAndOpensNothing() async {
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter) }
    type(model, "000000")
    await settle(model) { isPin($0, .enter, problem: .wrong) }
    #expect(isPin(model.view, .enter, problem: .wrong) && !folder.isOpen.value)
    type(model, "123456")
    await settle(model) { $0 == .open }
    #expect(model.view == .open)
  }

  @Test func whatIsTypedIsKnownByItsCountAlone() async {
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter) }
    type(model, "123")
    guard case let .pin(_, digits, _, _) = model.view else {
      Issue.record("no pin")
      return
    }
    #expect(digits == 3)
    model.erase()
    type(model, "3456")
    await settle(model) { $0 == .open }
    // Nothing of it stays in the model once it was sent.
    var all = ""
    dump(model, to: &all)
    #expect(!all.contains("123456") && !all.contains("123"))
  }

  @Test func outOfSightWhatWasTypedIsGone() async {
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter) }
    type(model, "123")
    model.hide()
    guard case let .pin(_, digits, _, _) = model.view else {
      Issue.record("no pin")
      return
    }
    #expect(digits == 0)
    type(model, "123456")
    await settle(model) { $0 == .open }
    #expect(folder.state.withLock { $0.opened } == ["123456"])
  }

  @Test func leavingThePageClosesTheFolder() async {
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter) }
    type(model, "123456")
    await settle(model) { $0 == .open }
    model.leave()
    #expect(!folder.isOpen.value && folder.state.withLock { $0.closed } == 1 && model.view == .checking)
  }

  @Test func closedElsewhereThePageAsksAgain() async {
    let model = model()
    let running = Task { await model.run() }
    model.enter()
    await settle(model) { isPin($0, .enter) }
    type(model, "123456")
    await settle(model) { $0 == .open }
    // The background, the server going, the session ending.
    folder.close()
    await settle(model) { isPin($0, .enter) }
    #expect(isPin(model.view, .enter))
    running.cancel()
  }

  @Test func offlineTheFolderCannotOpenAndSaysSo() async {
    link.set(ServerLink(address: "https://photos.example", state: .unreachable))
    let model = model()
    model.enter()
    await settle(model) { $0 != .checking }
    #expect(model.view == .missing(.offline) && folder.state.withLock { $0.factsAsked } == 0)
  }

  @Test func aServerWithoutTheFolderSaysSo() async {
    folder.state.withLock { $0.facts = .failure(.unsupported) }
    let model = model()
    model.enter()
    await settle(model) { $0 != .checking }
    #expect(model.view == .missing(.unsupported))
  }

  @Test func aServerThatCannotBeReachedWhileOpeningIsOffline() async {
    folder.state.withLock { $0.failing = .unreachable }
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter) }
    type(model, "123456")
    await settle(model) { isPin($0, .enter, problem: .offline) }
    #expect(isPin(model.view, .enter, problem: .offline) && !folder.isOpen.value)
  }

  @Test func aPinIsChangedWithTheCurrentOneAndWhatFaceIdKeptGoes() async {
    keeper.box.withLock { $0.kept = "123456" }
    keeper.box.withLock { $0.read = .cancelled }
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter) }
    type(model, "123456")
    await settle(model) { $0 == .open }
    model.changePin()
    type(model, "999999")
    type(model, "654321")
    type(model, "654321")
    await settle(model) { isPin($0, .current, problem: .wrong) }
    type(model, "123456")
    type(model, "654321")
    type(model, "654321")
    await settle(model) { $0 == .open }
    #expect(folder.state.withLock { $0.pin } == "654321" && keeper.box.withLock { $0.kept } == nil)
  }

  @Test func aForgottenPinIsResetWithThePassword() async {
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter) }
    model.resetPin()
    model.reset(password: "nope")
    await settle(model) { $0 == .reset(problem: .wrongPassword, busy: false) }
    #expect(model.view == .reset(problem: .wrongPassword, busy: false))
    model.reset(password: "secret")
    await settle(model) { isPin($0, .new) }
    #expect(isPin(model.view, .new))
  }

  // MARK: 30.2 Face ID and Touch ID

  @Test func faceIdIsTurnedOnWithThePinAndKeepsItOnlyOnceTheServerTookIt() async {
    let model = model()
    var said: [LockedMessage] = []
    model.onMessage = { said.append($0) }
    model.enter()
    await settle(model) { isPin($0, .enter) }
    #expect(model.biometrics == .off)
    model.useBiometrics()
    #expect(isPin(model.view, .enterForBiometrics))
    type(model, "000000")
    await settle(model) { isPin($0, .enterForBiometrics, problem: .wrong) }
    #expect(keeper.box.withLock { $0.kept } == nil, "a wrong PIN is never kept")
    type(model, "123456")
    await settle(model) { $0 == .open }
    #expect(keeper.box.withLock { $0.kept } == "123456" && said == [.biometricsOn] && model.biometrics == .on)
  }

  @Test func faceIdOpensWithWhatItKeptAndTheServerStillDecides() async {
    keeper.box.withLock { $0.kept = "123456" }
    let model = model()
    model.enter()
    await settle(model) { $0 == .open }
    #expect(model.view == .open && folder.state.withLock { $0.opened } == ["123456"])
    model.leave()
    // Changed on another device: what is kept opens nothing and goes.
    folder.state.withLock { $0.pin = "777777" }
    model.enter()
    await settle(model) { isPin($0, .enter, problem: .wrong) }
    #expect(keeper.box.withLock { $0.kept } == nil && !folder.isOpen.value)
  }

  @Test func newFacesOrFingersEndWhatWasKept() async {
    keeper.box.withLock {
      $0.kept = "123456"
      $0.read = .changed
    }
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .enter, problem: .biometricsChanged) }
    #expect(isPin(model.view, .enter, problem: .biometricsChanged) && folder.state.withLock { $0.opened }.isEmpty)
  }

  @Test func whatWasKeptGoesWhenThereIsNoPinAnyMore() async {
    keeper.box.withLock { $0.kept = "123456" }
    folder.state.withLock { $0.facts = .success(PinFacts(hasPin: false, hasPassword: true)) }
    let model = model()
    model.enter()
    await settle(model) { isPin($0, .new) }
    #expect(keeper.box.withLock { $0.kept } == nil && keeper.box.withLock { $0.reads } == 0)
  }

  // MARK: 30.4

  @Test func coveredWhileTheFolderOrItsQuestionIsOnScreen() {
    #expect(LockedModel.covers(isOpen: true, pageShown: false))
    #expect(LockedModel.covers(isOpen: false, pageShown: true))
    #expect(!LockedModel.covers(isOpen: false, pageShown: false))
  }
}

/// The PIN in the keychain only behind Face ID or Touch ID, on this device, while it has a passcode (30.2).
struct KeychainPinKeeperTests {
  final class Keychain: @unchecked Sendable {
    let lock = NSLock()
    var added: [[CFString: Any]] = []
    var deleted: [[CFString: Any]] = []
    var copied: (OSStatus, Data?) = (errSecItemNotFound, nil)
    var confirmed: ReadPin?
    var available = true

    var calls: KeychainCalls {
      KeychainCalls(
        add: { query in self.lock.withLock { self.added.append(query) }; return errSecSuccess },
        copy: { _ in self.lock.withLock { self.copied } },
        delete: { query in self.lock.withLock { self.deleted.append(query) }; return errSecSuccess },
        biometrics: { (self.available, false) },
        confirm: { _ in self.confirmed }
      )
    }
  }

  func keeper(_ chain: Keychain, account: String? = "anna") -> KeychainPinKeeper {
    KeychainPinKeeper(service: "app", group: nil, account: { account }, reason: { "why" }, calls: chain.calls)
  }

  @Test func itIsKeptBehindTheFacesAndFingersOfNowOnThisDeviceOnly() async throws {
    #expect(KeychainPinKeeper.flags == .biometryCurrentSet)
    #expect(KeychainPinKeeper.accessible as String == kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly as String)
    let chain = Keychain()
    #expect(await keeper(chain).save(PinCode("123456")!) == .done)
    let item = try #require(chain.added.first)
    #expect(item[kSecAttrAccessControl] != nil && item[kSecAttrAccessible] == nil)
    #expect(item[kSecAttrSynchronizable] as? Bool == false && item[kSecUseDataProtectionKeychain] as? Bool == true)
    #expect(item[kSecAttrAccount] as? String == "locked-pin.anna" && item[kSecAttrService] as? String == "app")
    #expect(item[kSecValueData] as? Data == Data("123456".utf8))
  }

  @Test func nothingIsKeptWithoutAFaceOrFingerFirst() async {
    let chain = Keychain()
    chain.confirmed = .cancelled
    #expect(await keeper(chain).save(PinCode("123456")!) == .cancelled)
    chain.confirmed = nil
    chain.available = false
    #expect(await keeper(chain).save(PinCode("123456")!) == .unavailable)
    #expect(await keeper(chain, account: nil).save(PinCode("123456")!) == .failed)
    #expect(chain.added.isEmpty)
  }

  @Test func whatTheKeychainNoLongerHasIsAChangedSetOfFaces() async {
    let chain = Keychain()
    chain.copied = (errSecItemNotFound, nil)
    #expect(await keeper(chain).read() == .changed)
    #expect(chain.deleted.count == 1)
    chain.copied = (errSecSuccess, Data("246802".utf8))
    #expect(await keeper(chain).read() == .pin(PinCode("246802")!))
    chain.copied = (errSecUserCanceled, nil)
    #expect(await keeper(chain).read() == .cancelled)
  }

  @Test func eachAccountHasItsOwnAndNobodySignedInHasNone() {
    let chain = Keychain()
    keeper(chain, account: "ben").forget()
    #expect(chain.deleted.first?[kSecAttrAccount] as? String == "locked-pin.ben")
    #expect(keeper(chain, account: nil).state() == .none)
  }
}
