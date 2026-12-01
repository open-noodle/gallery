import 'dart:async';

import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/services/local_auth.service.dart';
import 'package:logging/logging.dart';

// App lock (specs/2026-11-30-app-lock-design.md): the app asks for the device's own check (fingerprint, face or
// screen lock) when it starts and when it comes back from the background.

/// The choices for how long the app may stay in the background before it locks again, in seconds.
const appLockTimeouts = [0, 30, 60, 300, 900];

typedef AppLockSettingsState = ({bool enabled, int timeout});

/// The user's app lock switch and timeout. Off by default; the timeout defaults to locking on every return.
final appLockSettingsProvider = NotifierProvider<AppLockSettings, AppLockSettingsState>(AppLockSettings.new);

class AppLockSettings extends Notifier<AppLockSettingsState> {
  @override
  AppLockSettingsState build() {
    final timeout = Store.tryGet(StoreKey.appLockTimeout) ?? 0;
    return (
      enabled: Store.tryGet(StoreKey.appLockEnabled) ?? false,
      timeout: appLockTimeouts.contains(timeout) ? timeout : 0,
    );
  }

  void setEnabled(bool enabled) {
    state = (enabled: enabled, timeout: state.timeout);
    unawaited(Store.put(StoreKey.appLockEnabled, enabled));
  }

  void setTimeout(int seconds) {
    state = (enabled: state.enabled, timeout: seconds);
    unawaited(Store.put(StoreKey.appLockTimeout, seconds));
  }
}

/// The time source the lock measures the background time with. Tests replace it.
final appLockClockProvider = Provider<DateTime Function()>((_) => DateTime.now);

class AppLockState {
  /// The lock screen covers the app.
  final bool locked;

  /// The system prompt is showing. The app leaves the foreground while it does, which must not count as leaving it.
  final bool authenticating;

  const AppLockState({required this.locked, this.authenticating = false});
}

final appLockProvider = NotifierProvider<AppLockNotifier, AppLockState>(AppLockNotifier.new);

class AppLockNotifier extends Notifier<AppLockState> {
  static final _log = Logger('AppLock');

  DateTime? _backgroundedAt;

  @override
  AppLockState build() => AppLockState(locked: ref.read(appLockSettingsProvider).enabled);

  /// The app went to the background.
  void onBackground() {
    if (!ref.read(appLockSettingsProvider).enabled || state.authenticating) {
      return;
    }
    _backgroundedAt ??= ref.read(appLockClockProvider)();
  }

  /// The app came back to the foreground: lock it if it was away for the timeout or longer, and ask to unlock.
  Future<void> onForeground() async {
    final backgroundedAt = _backgroundedAt;
    _backgroundedAt = null;
    final settings = ref.read(appLockSettingsProvider);
    if (!settings.enabled) {
      release();
      return;
    }
    if (backgroundedAt != null &&
        ref.read(appLockClockProvider)().difference(backgroundedAt).inSeconds >= settings.timeout) {
      state = AppLockState(locked: true, authenticating: state.authenticating);
    }
    if (state.locked) {
      await unlock();
    }
  }

  /// Shows the system prompt and lifts the lock if it succeeds. Returns whether the app is unlocked.
  Future<bool> unlock() async {
    if (!state.locked) {
      return true;
    }
    if (state.authenticating) {
      return false;
    }
    state = const AppLockState(locked: true, authenticating: true);
    var unlocked = false;
    try {
      unlocked = await ref.read(localAuthServiceProvider).authenticate();
    } catch (error, stack) {
      _log.warning('Authentication failed', error, stack);
    }
    state = AppLockState(locked: !unlocked);
    return unlocked;
  }

  /// Lifts the lock without a prompt, when the user turns app lock off.
  void release() {
    _backgroundedAt = null;
    state = const AppLockState(locked: false);
  }
}
