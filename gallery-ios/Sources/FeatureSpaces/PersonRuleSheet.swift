#if canImport(UIKit)
import CoreAPI
import CoreModel
import CoreREST
import GalleryStrings
import SwiftUI
import UIDesign

struct PersonRuleSheet: View {
  let model: SpacePageModel
  let calls: SpacePersonRuleCalls
  @Environment(\.strings) private var tr
  @Environment(\.dismiss) private var dismiss
  @State private var rule: SpacePersonRule?
  @State private var picked: SpacePersonProfile?
  @State private var editing = false
  @State private var includeExisting = false
  @State private var action: Action?
  @State private var busy = false
  @State private var failure: StringKey?

  private enum Action { case save, resume, delete }
  private var allowed: Bool { model.status.context.hasPersonAutoAdd && model.access(.addPhotos) == .allowed }
  private var recognition: Bool { model.status.context.hasFacialRecognition }

  var body: some View {
    NavigationStack {
      List {
        if let failure {
          Section {
            Text(tr(failure)).foregroundStyle(.secondary)
            Button(tr(S.retry)) { Task { await load() } }
          }
        } else if let rule {
          if !recognition { Text(tr(S.space_auto_add_disabled)).foregroundStyle(.secondary) }
          if rule.state == .needsSelection { Text(tr(S.space_auto_add_missing)) }
          if recognition && (editing || rule.profile == nil) {
            setup(rule)
          }
          if let revision = rule.revision, !editing { manage(rule, revision) }
        } else {
          ProgressView().frame(maxWidth: .infinity)
        }
      }
      .disabled(busy || !allowed)
      .navigationTitle(tr(S.space_auto_add))
      .navigationBarTitleDisplayMode(.inline)
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(tr(editing ? S.cancel : S.done)) {
            if editing { reset() } else { dismiss() }
          }.disabled(busy)
        }
        if busy { ToolbarItem(placement: .primaryAction) { ProgressView() } }
      }
      .alert(
        tr(action == .delete ? S.space_auto_add_delete : S.space_auto_add_automatic),
        isPresented: Binding(get: { action != nil }, set: { if !$0 { action = nil } }), presenting: action
      ) { choice in
        Button(tr(S.cancel), role: .cancel) {}
        Button(tr(S.confirm), role: choice == .delete ? .destructive : nil) { confirm(choice) }
      } message: { choice in
        Text(tr(choice == .delete ? S.space_auto_add_pause_hint : S.space_auto_add_warning, ["name": .text(model.space?.name ?? "")]))
      }
    }
    .interactiveDismissDisabled(busy)
    .task { await load() }
    .onChange(of: allowed) { if !allowed { dismiss() } }
    .onChange(of: recognition) { reset() }
    .onChange(of: model.status.isSyncing) {
      if !model.status.isSyncing, (rule?.existingRemaining ?? 0) > 0, !busy, action == nil {
        Task { await load() }
      }
    }
  }

  @ViewBuilder private func setup(_ rule: SpacePersonRule) -> some View {
    if let picked {
      Section {
        Button {
          self.picked = nil
          includeExisting = false
        } label: {
          HStack {
            RulePerson(profile: picked, ports: model.ports)
            Spacer()
            Text(tr(S.change))
          }
        }
      }
      Section(tr(S.space_auto_add_hint)) {
        if rule.supportsIncludeExisting {
          option(false, S.space_auto_add_new, S.space_auto_add_new_hint)
          option(true, S.space_auto_add_all, S.space_auto_add_all_hint)
        } else {
          Text(tr(S.space_auto_add_new_hint))
        }
      }
      Section {
        Button(tr(rule.state == .active ? S.save : S.enable)) { action = .save }
          .frame(maxWidth: .infinity)
          .buttonStyle(.borderedProminent)
      }
    } else {
      RulePeople(space: model.id, calls: calls, ports: model.ports) { person in
        includeExisting = false
        picked = person
      }
    }
  }

  private func option(_ all: Bool, _ title: StringKey, _ hint: StringKey) -> some View {
    Button { includeExisting = all } label: {
      HStack {
        Image(systemName: includeExisting == all ? "checkmark.circle.fill" : "circle")
        VStack(alignment: .leading, spacing: 4) {
          Text(tr(title)).foregroundStyle(.primary)
          Text(tr(hint)).font(.subheadline).foregroundStyle(.secondary)
        }
      }
    }
    .accessibilityAddTraits(includeExisting == all ? .isSelected : [])
  }

  @ViewBuilder private func manage(_ rule: SpacePersonRule, _ revision: RemoteId) -> some View {
    if let person = rule.profile {
      Section {
        RulePerson(profile: person, ports: model.ports)
        Text(tr(rule.state == .paused ? S.paused : S.enabled))
        if rule.mode == .review { Text(tr(S.space_auto_add_review)) }
        if rule.existingRemaining > 0 {
          Text(tr(S.space_auto_add_remaining, ["count": .number(rule.existingRemaining)]))
          Button(tr(S.refresh)) { Task { await load() } }
        } else if recognition {
          Button(tr(S.edit)) { editing = true; picked = person }
        }
      }
    }
    Section {
      if rule.state == .active {
        Button(tr(S.pause)) { change { try await calls.pause(model.id, revision: revision) } }
      } else if rule.state == .paused, recognition, rule.profile != nil {
        Button(tr(S.resume)) {
          if rule.mode == .automatic { action = .resume } else { confirm(.resume) }
        }
      }
      Button(tr(S.space_auto_add_delete), role: .destructive) { action = .delete }
    } footer: {
      Text(tr(S.space_auto_add_pause_hint))
    }
  }

  private func confirm(_ choice: Action) {
    guard let rule, allowed, recognition || choice == .delete else { return }
    switch choice {
    case .save:
      guard let person = picked else { return }
      let all = includeExisting
      change { try await calls.save(model.id, rule: rule, person: person.personGroupId, includeExisting: all) }
    case .resume:
      change { try await calls.resume(model.id, rule: rule) }
    case .delete:
      guard let revision = rule.revision else { return }
      change { try await calls.delete(model.id, revision: revision) }
    }
  }

  private func reset() {
    editing = false
    picked = nil
    includeExisting = false
    action = nil
  }

  private func change(_ perform: @escaping @MainActor () async throws -> SpacePersonRule) {
    guard !busy, allowed else { return }
    busy = true
    Task {
      defer { busy = false }
      do {
        rule = try await perform()
        reset()
        Task { await model.ports.sync() }
      } catch {
        failed(error)
      }
    }
  }

  private func load() async {
    guard !busy, allowed else { return }
    busy = true
    defer { busy = false }
    do {
      rule = try await calls.get(model.id)
      failure = nil
      reset()
    } catch {
      failed(error)
    }
  }

  private func failed(_ error: Error) {
    reset()
    rule = nil
    if case AppError.validation = error { failure = S.space_auto_add_stale }
    else { failure = S.scaffold_body_error_occurred }
  }
}
#endif
