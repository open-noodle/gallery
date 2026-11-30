import 'dart:async';

import 'package:immich_mobile/models/auth/biometric_status.model.dart';
import 'package:immich_mobile/services/local_auth.service.dart';

/// The device check, answered by the test: each prompt waits until [answer] is called.
class FakeLocalAuth implements LocalAuthService {
  /// Whether the device has a fingerprint, face or screen lock to check with.
  bool canAuthenticate = true;

  /// Thrown by the next prompts instead of showing them.
  Object? error;

  int prompts = 0;
  final reasons = <String?>[];
  Completer<bool>? _pending;

  @override
  Future<BiometricStatus> getStatus() async =>
      BiometricStatus(availableBiometrics: const [], canAuthenticate: canAuthenticate);

  @override
  Future<bool> authenticate([String? message]) {
    prompts++;
    reasons.add(message);
    final error = this.error;
    if (error != null) {
      return Future.error(error);
    }
    _pending = Completer<bool>();
    return _pending!.future;
  }

  /// Answers the prompt that is showing.
  void answer(bool success) {
    final pending = _pending;
    _pending = null;
    if (pending == null) {
      throw StateError('no prompt is showing');
    }
    pending.complete(success);
  }
}
