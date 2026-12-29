import CoreAPI
import Foundation
import GalleryStrings

/// Moments as people say them, in the app's language.
struct Moments {
  let tr: Strings
  var calendar = Calendar.current

  private var locale: Locale { tr.locale.locale }
  private func date(_ millis: Int64) -> Date { Date(timeIntervalSince1970: Double(millis) / 1000) }

  /// "just now", "4 minutes ago", "Tuesday 21:40", "3 November".
  func past(_ at: Int64, _ now: Int64) -> String {
    let minutes = (now - at) / 60_000
    // A clock that was set back.
    if minutes < 1 { return tr(S.backup_time_just_now) }
    if minutes < 60 {
      let formatter = RelativeDateTimeFormatter()
      formatter.locale = locale
      formatter.unitsStyle = .full
      return formatter.localizedString(fromTimeInterval: -Double(minutes) * 60)
    }
    if now - at >= 6 * GallerySeconds.day { return self.day(at, now) }
    if calendar.isDate(date(at), inSameDayAs: date(now)) { return time(at) }
    return date(at).formatted(style.weekday(.wide).hour().minute())
  }

  func time(_ at: Int64) -> String { date(at).formatted(style.hour().minute()) }

  func day(_ at: Int64, _ now: Int64) -> String {
    let style = style.day().month(.wide)
    return date(at).formatted(now - at < 300 * GallerySeconds.day ? style : style.year())
  }

  func dayAndTime(_ at: Int64) -> String { date(at).formatted(style.day().month(.abbreviated).year().hour().minute()) }

  /// "Tuesday" within the last days, else the date.
  func weekday(_ at: Int64, _ now: Int64) -> String {
    now - at < 6 * GallerySeconds.day ? date(at).formatted(style.weekday(.wide)) : day(at, now)
  }

  private var style: Date.FormatStyle { Date.FormatStyle(locale: locale, calendar: calendar, timeZone: calendar.timeZone) }
}

private enum GallerySeconds { static let day: Int64 = 86_400_000 }

extension Strings {
  func count(_ key: StringKey, _ count: Int) -> String { self(key, ["count": .number(count)]) }

  /// The one sentence.
  func sentence(_ said: Said, _ now: Int64) -> String {
    let moments = Moments(tr: self), since = said.since ?? now
    switch said.kind {
    case .loading: return ""
    case .signedOut, .sessionEnded, .noPhotoAccess: return self(S.backup_say_nothing)
    case .notSetUp: return self(S.backup_say_device_never)
    case .off: return self(S.backup_say_off)
    case .localNetwork: return count(S.backup_say_permission, said.count)
    case .nothingChosen: return self(S.backup_say_no_album)
    case .deviceFull: return self(S.backup_say_device_full)
    case .newNetwork: return self(S.backup_say_new_network)
    case .away: return self(S.backup_say_away)
    case .awayWaiting: return count(S.backup_say_away_waiting, said.count)
    case .awaySince: return self(S.backup_say_away_since, ["day": .text(moments.weekday(since, now))])
    case .awayDone: return self(S.backup_say_away_done, ["time": .text(moments.past(since, now))])
    case .wrongServer: return self(S.connect_other_server)
    case .cannotRead: return self(S.backup_say_cannot_read)
    case .checking: return self(S.backup_say_checking)
    case .looking: return self(S.backup_say_device_looking)
    case .indexFailed: return self(S.backup_say_device_unread)
    case .serverTrouble: return self(S.backup_say_trouble)
    case .quotaFull: return count(S.backup_say_quota, said.count)
    case .wiFi, .partWiFi: return count(S.backup_say_wifi, said.count)
    case .stale: return self(S.backup_say_stale, ["days": .number(Int((now - since) / day))])
    case .uploading, .handed: return count(S.backup_say_uploading, said.count)
    case .preparing: return count(S.backup_say_preparing, said.count)
    case .queued: return count(S.backup_say_queued, said.count)
    case .unread: return count(S.backup_say_unread, said.count)
    case .inCloud: return count(S.backup_say_in_cloud, said.count)
    case .confirming: return count(S.backup_say_confirming, said.count)
    case .failed: return count(S.backup_say_failed, said.count)
    case .noMotion: return count(S.backup_say_attention, said.count)
    case .trashed: return count(S.backup_say_some, said.safe)
    case .empty: return self(S.backup_say_empty)
    case .onlyPicked:
      return count(said.kept + said.keptOff + said.shared > 0 ? S.backup_say_some_picked : S.backup_say_only_picked, said.count)
    case .some: return count(S.backup_say_some, said.count)
    case .kept: return count(S.backup_say_kept, said.count)
    case .done: return count(S.backup_say_done, said.count)
    }
  }

  /// One line of why. Nil where the sentence says it all.
  func detail(_ said: Said, _ now: Int64, carriesOn: Bool) -> String? {
    let moments = Moments(tr: self)
    switch said.kind {
    case .loading, .looking: return nil
    case .signedOut: return self(S.backup_detail_signed_out)
    case .sessionEnded: return self(S.backup_detail_session_ended)
    case .noPhotoAccess: return self(S.backup_detail_device_no_access)
    case .notSetUp: return self(S.backup_detail_device_never)
    case .off:
      if said.count > 0 { return count(S.backup_detail_off_waiting, said.count) }
      return self(said.isKnown && said.safe > 0 ? S.backup_detail_off_done : S.backup_detail_device_never)
    case .localNetwork: return self(S.backup_detail_local_network)
    case .nothingChosen: return self(S.backup_detail_no_album)
    case .deviceFull: return self(S.backup_detail_phone_full)
    case .newNetwork: return self(S.backup_detail_new_network)
    case .away, .awayWaiting:
      return said.since.map { self(S.backup_detail_away_contact, ["time": .text(moments.past($0, now))]) } ?? self(S.backup_detail_away)
    case .awaySince: return count(S.backup_detail_waiting, said.count) + " " + self(S.backup_detail_away)
    case .awayDone: return self(S.backup_detail_away_done)
    case .wrongServer: return self(S.backup_detail_wrong_server)
    case .cannotRead: return self(S.backup_detail_cannot_read)
    case .checking: return self(S.backup_detail_checking)
    case .indexFailed: return self(S.backup_detail_index_failed)
    case .serverTrouble: return count(S.backup_detail_waiting, said.count) + " " + self(S.backup_detail_retry)
    case .quotaFull: return self(S.backup_detail_quota)
    case .wiFi: return self(S.backup_detail_wifi)
    case .partWiFi: return self(S.backup_detail_part_wifi)
    case .stale:
      guard let cause = said.cause else { return nil }
      var why = said
      why.kind = cause
      return sentence(why, now)
    case .uploading: return self(carriesOn ? S.backup_detail_continues : S.backup_detail_keep_open)
    case .handed: return self(S.backup_detail_handed)
    case .preparing: return self(S.backup_detail_preparing)
    case .queued: return self(S.backup_detail_queued)
    case .unread: return self(S.backup_detail_unread)
    case .inCloud: return self(S.backup_detail_in_cloud)
    case .confirming: return self(S.backup_detail_confirming)
    case .failed, .noMotion: return count(S.backup_detail_safe, said.safe)
    case .trashed: return count(S.backup_detail_in_trash, said.count)
    case .empty: return said.shared > 0 ? count(S.backup_detail_shared, said.shared) : self(S.backup_detail_empty)
    case .onlyPicked: return self(S.backup_detail_only_picked)
    case .kept: return self(S.backup_lead_kept)
    case .some:
      let kept = said.kept > 0 ? count(S.backup_detail_kept, said.kept) : nil
      let off = said.keptOff > 0 ? count(S.backup_detail_kept_off, said.keptOff) : nil
      let shared = said.shared > 0 ? count(S.backup_detail_shared, said.shared) : nil
      return [kept, off, shared].compactMap(\.self).joined(separator: " ")
    case .done: return said.since.map { self(S.backup_detail_checked, ["time": .text(moments.past($0, now))]) }
    }
  }

  func label(_ remedy: Remedy) -> String {
    switch remedy {
    case .turnOn: self(S.backup_turn_on)
    case .chooseAlbums: self(S.backup_choose)
    case .options: self(S.backup_options)
    case .seeFailed: self(S.backup_see_why)
    case .seeTrash: self(S.backup_look)
    case .tryNow: self(S.backup_try_now)
    case .backUpNow: self(S.backup_now)
    }
  }

  /// Title, text and button of a problem's card; no button where nothing can be done here.
  func words(_ problem: Problem, _ s: Situation) -> (title: String, text: String, button: String?) {
    let server = s.link?.address ?? ""
    switch problem {
    case .signedOut: return (self(S.backup_detail_signed_out), self(S.backup_problem_device_signed_out_text), self(S.login))
    case .noPhotos: return (self(S.backup_problem_no_photos), self(S.backup_problem_device_no_photos_text), self(S.backup_allow_photos))
    case .storageFull: return (self(S.backup_say_device_full), self(S.backup_problem_storage_text), self(S.backup_try_now))
    case .localNetwork:
      return (self(S.backup_problem_local_network), self(S.backup_problem_local_network_ios_text), self(S.manage_media_access_settings))
    case .newNetwork:
      return (self(S.backup_say_new_network), self(S.backup_problem_new_network_text, ["server": .text(server)]), self(S.connect_approve_network))
    case .wrongServer: return (self(S.connect_other_server), self(S.backup_problem_wrong_server_text), nil)
    case .server:
      let time = s.status?.checkedAt.map { Moments(tr: self).past($0, s.now) } ?? self(S.backup_time_never)
      let text = self(S.backup_problem_server_text, ["server": .text(server), "time": .text(time)])
      return (self(S.backup_problem_server), text, self(S.backup_try_now))
    case .updateApp: return (self(S.backup_problem_update), self(S.backup_problem_update_text), self(S.backup_get_update))
    case .quota: return (self(S.backup_problem_quota), self(S.backup_problem_quota_text), self(S.backup_see_storage))
    case .onlyPicked:
      // Recents holds every photo once.
      let count = s.albums?.first { $0.kind == .library }?.count ?? s.albums?.map(\.count).max() ?? 0
      return (self.count(S.backup_problem_picked, count), self(S.backup_problem_device_picked_text), self(S.backup_access_choose_more))
    case .heldPart: return (self(S.backup_say_cannot_read), self(S.backup_problem_held_text), self(S.backup_get_update))
    case .index: return (self(S.backup_say_device_unread), self(S.backup_detail_index_failed), self(S.backup_try_now))
    case .backgroundRefresh:
      return (self(S.backup_problem_refresh), self(S.backup_problem_refresh_text), self(S.manage_media_access_settings))
    case .lowPower: return (self(S.backup_problem_low_power), self(S.backup_problem_low_power_text), nil)
    case .notices: return (self(S.backup_problem_notifications), self(S.backup_problem_notifications_text), self(S.backup_allow_notifications))
    }
  }

  /// Why it waits, in a few words.
  func short(_ reason: PhotoReason) -> String {
    switch reason {
    case .next: self(S.backup_why_next)
    case .video: self(S.backup_why_video)
    case .hashing: self(S.backup_why_preparing)
    case .inCloud: self(S.backup_why_in_cloud)
    case .noSpace: self(S.backup_why_space)
    case .unreadable: self(S.backup_why_device_unreadable)
    case .changed: self(S.backup_why_changed)
    case .cloud: self(S.backup_why_cloud)
    case .tooLarge: self(S.backup_why_large)
    case .noRoom: self(S.backup_why_room)
    case .rejected: self(S.backup_why_rejected)
    case .failed: self(S.backup_why_failed)
    }
  }

  /// Of one others share that the user asked for: when it goes.
  func asked(isAway: Bool) -> [String] {
    isAway ? [self(S.backup_say_away), self(S.backup_detail_away)] : [self(S.backup_why_next)]
  }

  /// What it means. The server's own words where it gave any. Nil where nothing is to be said.
  func long(_ reason: PhotoReason) -> String? {
    switch reason {
    case .next, .video, .hashing: nil
    case .inCloud: self(S.backup_detail_in_cloud)
    case .noSpace: self(S.backup_why_space_text)
    case .unreadable: self(S.backup_why_device_unreadable_text)
    case .changed: self(S.backup_why_changed_text)
    case .cloud: self(S.backup_why_cloud_text)
    case .tooLarge: self(S.backup_why_large_text)
    case .noRoom: self(S.backup_detail_quota)
    case let .rejected(message, _): message.map { self(S.backup_why_rejected_message, ["message": .text($0)]) } ?? self(S.backup_why_rejected_text)
    case .failed: self(S.backup_why_failed_text)
    }
  }

  func title(_ group: BackupGroup) -> String {
    switch group {
    case .failed: self(S.backup_group_failed)
    case .waiting: self(S.backup_controller_page_remainder)
    case .inCloud: self(S.backup_group_in_cloud)
    case .confirming: self(S.backup_group_confirming)
    case .kept: self(S.backup_group_kept)
    case .trash: self(S.backup_group_trash)
    case .keptOff: self(S.backup_group_kept_off)
    case .shared: self(S.backup_group_shared)
    case .unsupported: self(S.backup_group_unsupported)
    }
  }

  func sub(_ group: BackupGroup) -> String {
    switch group {
    case .failed: self(S.backup_group_failed_sub)
    case .waiting: self(S.backup_controller_page_remainder_sub)
    case .inCloud: self(S.backup_group_in_cloud_sub)
    case .confirming: self(S.backup_group_confirming_sub)
    case .kept: self(S.backup_group_kept_sub)
    case .trash: self(S.backup_group_trash_sub)
    case .keptOff: self(S.backup_group_kept_off_sub)
    case .shared: self(S.backup_group_shared_sub)
    case .unsupported: self(S.backup_group_outside)
    }
  }

  func lead(_ group: BackupGroup) -> String {
    switch group {
    case .failed: self(S.backup_lead_device_failed)
    case .waiting: self(S.backup_controller_page_remainder_sub)
    case .inCloud: self(S.backup_detail_in_cloud)
    case .confirming: self(S.backup_detail_confirming)
    case .kept: self(S.backup_lead_kept)
    case .trash: self(S.backup_lead_device_trash)
    case .keptOff: self(S.backup_lead_kept_off)
    case .shared: self(S.backup_lead_shared)
    case .unsupported: self(S.backup_lead_unsupported)
    }
  }

  /// Which of the two it is, on its row of the trash group.
  func trashed(_ asset: TrashedAsset) -> String {
    switch asset {
    case .own: self(S.backup_trash_own)
    case .keptInstead: self(S.backup_trash_kept_instead)
    }
  }

  /// The toast after a restore from the server's trash.
  func restored(_ outcome: RestoreOutcome) -> String {
    switch outcome {
    case let .restored(count): self(S.assets_restored_count, ["count": .number(count)])
    case .failed(away: true): self(S.backup_verify_offline)
    case .failed(away: false): self(S.errors_something_went_wrong)
    }
  }

  /// The toast after keeping photos off the server, or letting them go again.
  func chosen(_ outcome: ChoiceOutcome) -> String {
    switch outcome {
    case let .keptOff(count): self.count(S.backup_kept_off_count, count)
    case let .allowed(count): self.count(S.backup_allowed_again_count, count)
    case let .withoutMotion(count): self.count(S.backup_without_motion_count, count)
    case .retried: self(S.backup_trying)

    case .failed: self(S.errors_something_went_wrong)
    }
  }

  func words(_ group: VerifyGroup) -> (title: String, sub: String) {
    switch group {
    case .backedUp: (self(S.backup_album_is_on), self(S.backup_result_safe_sub))
    case .backedUpOtherVideo: (self(S.backup_result_other_video), self(S.backup_result_other_video_sub))
    case .backedUpNotCheckable: (self(S.backup_result_locked), self(S.backup_result_locked_sub))
    case .missing: (self(S.backup_result_missing), self(S.backup_result_missing_sub))
    case .needsAttention: (self(S.backup_group_attention), self(S.backup_group_attention_sub))
    case .inServerTrash: (self(S.backup_group_trash), self(S.backup_group_trash_sub))
    case .keptAsDuplicate: (self(S.backup_group_kept), self(S.backup_group_kept_sub))
    case .shared: (self(S.backup_group_shared), self(S.backup_group_shared_sub))
    case .notHashed: (self(S.backup_why_preparing), self(S.backup_result_unhashed_sub))
    case .unreadable: (self(S.backup_result_unreadable), self(S.backup_why_device_unreadable))
    case .notSupported: (self(S.backup_group_unsupported), self(S.backup_group_outside))
    }
  }

  func name(_ kind: RunKind) -> String {
    switch kind {
    case .left: self(S.backup_run_left)
    case .refresh: self(S.backup_run_refresh)
    case .processing: self(S.backup_run_processing)
    case .continued: self(S.backup_now)
    case .woken: self(S.backup_run_woken)
    }
  }

  func how(_ end: RunEnd?) -> String {
    switch end?.why {
    case nil: self(S.backup_run_going)
    case .done: self(S.backup_run_finished)
    case .blocked: self(S.backup_run_waiting)
    case .expired: self(S.backup_run_expired)
    case .cancelled, .died, .signedOut, .failed: self(S.backup_run_ended)
    }
  }

  /// The toast after deleting from this device what the server deleted: what went, and honestly what stayed.
  public func removed(_ outcome: DeviceDeletionOutcome) -> String {
    if outcome.failed { return self(S.errors_something_went_wrong) }
    if outcome.deleted == 0, outcome.declined || outcome.kept == 0 {
      return self(S.action_copies_stay, ["count": .number(max(outcome.kept, 1))])
    }
    var parts: [String] = []
    if outcome.deleted > 0 { parts.append(count(S.cleanup_deleted_assets, outcome.deleted)) }
    if outcome.kept > 0 { parts.append(count(S.action_copies_kept, outcome.kept)) }
    return parts.joined(separator: ", ")
  }
}
