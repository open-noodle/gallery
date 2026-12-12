#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UIMotion

/// The locked folder (30): the question for the PIN, and once the server agreed, `content`. Leaving the page closes the folder;
/// whoever made the model closes it in the background too.
public struct LockedPage<Content: View>: View {
  private let model: LockedModel
  private let content: () -> Content
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @Environment(\.dismiss) private var dismiss

  public init(_ model: LockedModel, @ViewBuilder content: @escaping () -> Content) {
    self.model = model
    self.content = content
  }

  public var body: some View {
    ZStack {
      Color(.systemBackground).ignoresSafeArea()
      // The open folder names itself; the question is the folder's.
      switch model.view {
      case .open: content()
      case .checking: ProgressView().accessibilityIdentifier("locked-checking").navigationTitle(tr(S.locked_folder))
      case let .missing(kind): Missing(kind: kind) { model.retry() }.navigationTitle(tr(S.locked_folder))
      case let .pin(step, digits, problem, busy):
        PinPad(model: model, step: step, digits: digits, problem: problem, busy: busy).navigationTitle(tr(S.locked_folder))
      case let .reset(problem, busy): ResetForm(model: model, problem: problem, busy: busy).navigationTitle(tr(S.locked_folder))
      }
      // The system's questions and the app switcher see nothing of it (30.4); a window of the app's covers the viewer too.
      if phase != .active { Color(.systemBackground).ignoresSafeArea().accessibilityHidden(true) }
    }
    .inlineTitle()
    // The open folder hides it itself while selecting.
    .navigationBarBackButtonHidden(model.view != .open && model.canGoBack)
    .toolbar {
      if model.canGoBack {
        ToolbarItem(placement: .topBarLeading) {
          Button(tr(S.back), systemImage: "chevron.backward") { model.back() }.keyboardShortcut(.cancelAction)
        }
      }
    }
    .onAppear { model.enter() }
    .onDisappear { model.leave() }
    .onChange(of: phase) { _, now in if now != .active { model.hide() } }
    .simultaneousGesture(TapGesture().onEnded { model.touched() })
    .task { await model.run() }
  }
}

/// What else there is to do about the PIN, from within the folder.
public struct LockedFolderMenu: View {
  private let model: LockedModel
  @Environment(\.strings) private var tr

  public init(_ model: LockedModel) { self.model = model }

  public var body: some View {
    Menu {
      Button(tr(S.change_pin_code), systemImage: "lock.rotation") { model.changePin() }
      if model.facts?.hasPassword == true {
        Button(tr(S.reset_pin_code), systemImage: "key") { model.resetPin() }
      }
      switch model.biometrics {
      case .none: EmptyView()
      case .off: Button(tr(S.use_biometric), systemImage: "faceid") { model.turnBiometrics(true) }
      case .on: Button(tr(S.biometric_turn_off), systemImage: "faceid") { model.turnBiometrics(false) }
      }
    } label: {
      Label(tr(S.options), systemImage: "ellipsis")
    }
    .accessibilityIdentifier("locked-menu")
  }
}

private struct Missing: View {
  let kind: AppError.Kind
  let retry: () -> Void
  @Environment(\.strings) private var tr

  var body: some View {
    if kind == .unsupported {
      EmptyMessage("lock", tr(S.locked_folder_server_too_old), "").accessibilityIdentifier("locked-unsupported")
    } else if kind.isServerAway {
      EmptyMessage("icloud.slash", tr(S.offline), tr(S.locked_folder_needs_server), action: (tr(S.retry), retry))
        .accessibilityIdentifier("locked-offline")
    } else {
      EmptyMessage("exclamationmark.triangle", tr(S.errors_something_went_wrong), "", action: (tr(S.retry), retry))
        .accessibilityIdentifier("locked-failed")
    }
  }
}

func words(_ step: PinStep) -> (title: StringKey, text: StringKey?) {
  switch step {
  case .enter: (S.enter_your_pin_code, S.enter_your_pin_code_subtitle)
  case .enterForBiometrics: (S.enable_biometric_auth_description, nil)
  case .new: (S.setup_pin_code_ios, S.new_pin_code_subtitle)
  case .confirmNew, .confirmChange: (S.confirm_new_pin_code, nil)
  case .current: (S.current_pin_code, nil)
  case .changeTo: (S.new_pin_code, nil)
  }
}

func text(_ problem: PinProblem) -> StringKey {
  switch problem {
  case .wrong: S.wrong_pin_code
  case .wrongPassword: S.errors_unable_to_reset_pin_code
  case .notTheSame: S.pin_codes_do_not_match
  case .biometricsChanged: S.biometric_changed
  case .lockedOut: S.biometric_locked_out
  case .authenticationFailed: S.failed_to_authenticate
  case .offline: S.locked_folder_needs_server
  case .failed: S.errors_something_went_wrong
  }
}

public func text(_ message: LockedMessage) -> StringKey {
  switch message {
  case .pinMade: S.pin_code_setup_successfully_ios
  case .pinChanged: S.pin_code_changed_successfully
  case .pinReset: S.pin_code_reset_successfully
  case .biometricsOn: S.biometric_auth_enabled
  case .biometricsFailed: S.failed_to_authenticate
  case .biometricsLockedOut: S.biometric_locked_out
  case .biometricsUnavailable: S.biometric_not_available
  }
}

/// Six dots and the keys. The digits never reach the view: it knows how many there are.
private struct PinPad: View {
  let model: LockedModel
  let step: PinStep
  let digits: Int
  let problem: PinProblem?
  let busy: Bool
  @Environment(\.strings) private var tr
  @Environment(\.dynamicTypeSize) private var size
  @FocusState private var isFocused: Bool

  var body: some View {
    let (title, text) = words(step)
    ScrollView {
      VStack(spacing: 20) {
        Image(systemName: step == .enterForBiometrics ? "faceid" : "lock.fill")
          .font(.system(size: 34)).foregroundStyle(.tint).accessibilityHidden(true)
          .padding(.top, 24)
        VStack(spacing: 8) {
          Text(tr(title)).font(.title2.weight(.semibold)).multilineTextAlignment(.center).accessibilityAddTraits(.isHeader)
          if let text { Text(tr(text)).font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center) }
        }
        .padding(.horizontal, 24)
        dots
        Group {
          if let problem {
            Text(tr(FeatureLocked.text(problem))).font(.callout).foregroundStyle(.red).multilineTextAlignment(.center)
              .accessibilityIdentifier("locked-problem")
          } else if busy {
            ProgressView()
          } else {
            Text(" ").font(.callout).accessibilityHidden(true)
          }
        }
        .frame(minHeight: 24)
        .padding(.horizontal, 24)
        keys
        if step == .enter { others }
      }
      .frame(maxWidth: 420)
      .frame(maxWidth: .infinity)
      .padding(.bottom, 24)
    }
    .focusable()
    .focused($isFocused)
    .focusEffectDisabled()
    .onAppear { isFocused = true }
    .onKeyPress(phases: .down) { press in
      if let digit = Int(press.characters), press.characters.count == 1 {
        model.digit(digit)
        return .handled
      }
      if press.key == .delete {
        model.erase()
        return .handled
      }
      return .ignored
    }
    .onChange(of: problem) { _, now in
      if let now { UIAccessibility.post(notification: .announcement, argument: tr(FeatureLocked.text(now))) }
    }
  }

  private var dots: some View {
    HStack(spacing: 16) {
      ForEach(0..<PinCode.length, id: \.self) { n in
        Circle()
          .strokeBorder(Color.primary.opacity(0.5), lineWidth: 1.5)
          .background(Circle().fill(n < digits ? Color.primary : .clear))
          .frame(width: 14, height: 14)
      }
    }
    .environment(\.layoutDirection, .leftToRight)
    .accessibilityElement()
    .accessibilityLabel(tr(S.pin_code_digits_entered, ["count": .number(digits), "total": .number(PinCode.length)]))
    .accessibilityIdentifier("locked-dots")
  }

  /// As a phone's keypad: left to right in every language.
  private var keys: some View {
    let side: CGFloat = size.isAccessibilitySize ? 88 : 72
    let rows = [[1, 2, 3], [4, 5, 6], [7, 8, 9]]
    return VStack(spacing: 14) {
      ForEach(rows, id: \.self) { row in
        HStack(spacing: 22) { ForEach(row, id: \.self) { key($0, side) } }
      }
      HStack(spacing: 22) {
        Color.clear.frame(width: side, height: side)
        key(0, side)
        Button { model.erase() } label: {
          Image(systemName: "delete.left").font(.title2).frame(width: side, height: side)
        }
        .buttonStyle(.plain)
        .disabled(busy || digits == 0)
        .accessibilityLabel(tr(S.delete))
        .accessibilityIdentifier("locked-erase")
      }
    }
    .environment(\.layoutDirection, .leftToRight)
    .disabled(busy)
  }

  private func key(_ digit: Int, _ side: CGFloat) -> some View {
    Button { model.digit(digit) } label: {
      Text(digit.formatted()).font(.title.weight(.medium)).monospacedDigit()
        .frame(width: side, height: side)
        .background(Circle().fill(Color(.secondarySystemBackground)))
    }
    .buttonStyle(.plain)
    .accessibilityIdentifier("locked-key-\(digit)")
  }

  @ViewBuilder private var others: some View {
    if model.biometrics != .none {
      Button(tr(S.use_biometric), systemImage: "faceid") { model.useBiometrics() }
        .button(.secondary)
        .disabled(busy)
        .accessibilityIdentifier("locked-biometrics")
    }
    // Without a password only an administrator resets it.
    if model.facts?.hasPassword == true {
      Button(tr(S.forgot_pin_code_question)) { model.resetPin() }.button(.secondary).disabled(busy).accessibilityIdentifier("locked-forgot")
    } else {
      Text(tr(S.reset_pin_code_description)).font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
        .padding(.horizontal, 32)
    }
  }
}

private struct ResetForm: View {
  let model: LockedModel
  let problem: PinProblem?
  let busy: Bool
  /// In no saved state: it is a password.
  @State private var password = ""
  @Environment(\.strings) private var tr

  var body: some View {
    Form {
      Section {
        SecureField(tr(S.password), text: $password)
          .textContentType(.password)
          .submitLabel(.done)
          .onSubmit { model.reset(password: password) }
          .disabled(busy)
          .accessibilityIdentifier("locked-password")
      } header: {
        Text(tr(S.reset_pin_code))
      } footer: {
        VStack(alignment: .leading, spacing: 6) {
          Text(tr(S.reset_pin_code_with_password))
          if let problem { Text(tr(text(problem))).foregroundStyle(.red) }
        }
      }
      Section {
        Button {
          model.reset(password: password)
        } label: {
          HStack {
            Text(tr(S.reset_pin_code))
            if busy { Spacer(); ProgressView() }
          }
        }
        .disabled(password.isEmpty || busy)
        .accessibilityIdentifier("locked-do-reset")
      }
    }
    .pageColor()
    .onDisappear { password = "" }
  }
}
#endif
