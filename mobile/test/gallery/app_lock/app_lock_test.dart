import 'package:drift/drift.dart' as drift;
import 'package:drift/native.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/gallery/app_lock/app_lock.provider.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';
import 'package:immich_mobile/services/local_auth.service.dart';

import 'fake_local_auth.dart';

// App lock (specs/2026-11-30-app-lock-design.md).
//
//   Given app lock off            Then the app starts unlocked and never asks, whatever the lifecycle does
//   Given app lock on             Then the app starts locked
//   Given a 60 s timeout          When the app returns after 59 s  Then it stays unlocked and does not ask
//                                 When it returns after 60 s       Then it locks and asks
//   Given the default timeout     When the app returns at once     Then it locks and asks
//   When the prompt fails, is cancelled or throws                  Then the lock stays and the next unlock asks again
//   While the prompt shows        When unlock is asked again       Then there is no second prompt
//                                 When the app leaves and returns  Then a successful prompt leaves it unlocked
//   When app lock is turned off while locked                       Then the lock lifts without a prompt
//   The switch and the timeout are kept in fork store ids 90011 and 90012; an unknown timeout reads as immediately

void main() {
  late Drift db;
  late FakeLocalAuth auth;
  late DateTime now;

  setUpAll(() async {
    TestWidgetsFlutterBinding.ensureInitialized();
    drift.driftRuntimeOptions.dontWarnAboutMultipleDatabases = true;
    db = Drift(drift.DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(db), listenUpdates: false);
  });

  setUp(() async {
    await Store.clear();
    auth = FakeLocalAuth();
    now = DateTime(2026, 11, 30, 12);
  });

  tearDownAll(() async => db.close());

  ProviderContainer container() {
    final container = ProviderContainer(
      overrides: [localAuthServiceProvider.overrideWithValue(auth), appLockClockProvider.overrideWithValue(() => now)],
    );
    addTearDown(container.dispose);
    return container;
  }

  Future<void> turnOn({int timeout = 0}) async {
    await Store.put(StoreKey.appLockEnabled, true);
    await Store.put(StoreKey.appLockTimeout, timeout);
  }

  /// Unlocks a container that starts locked, answering its prompt.
  Future<void> unlockFirst(ProviderContainer c) async {
    final unlocking = c.read(appLockProvider.notifier).unlock();
    auth.answer(true);
    expect(await unlocking, isTrue);
  }

  test('off: starts unlocked and never asks', () async {
    final c = container();
    expect(c.read(appLockProvider).locked, isFalse);

    c.read(appLockProvider.notifier).onBackground();
    now = now.add(const Duration(hours: 1));
    await c.read(appLockProvider.notifier).onForeground();

    expect(c.read(appLockProvider).locked, isFalse);
    expect(auth.prompts, 0);
  });

  test('on: starts locked', () async {
    await turnOn();
    expect(container().read(appLockProvider).locked, isTrue);
  });

  test('locks on return once the timeout has passed, not before', () async {
    await turnOn(timeout: 60);
    final c = container();
    await unlockFirst(c);
    final lock = c.read(appLockProvider.notifier);

    lock.onBackground();
    now = now.add(const Duration(seconds: 59));
    await lock.onForeground();
    expect(c.read(appLockProvider).locked, isFalse);
    expect(auth.prompts, 1);

    lock.onBackground();
    now = now.add(const Duration(seconds: 60));
    final returning = lock.onForeground();
    expect(c.read(appLockProvider).locked, isTrue);
    expect(auth.prompts, 2);

    auth.answer(true);
    await returning;
    expect(c.read(appLockProvider).locked, isFalse);
  });

  test('the default timeout locks on every return', () async {
    await turnOn();
    final c = container();
    await unlockFirst(c);

    c.read(appLockProvider.notifier).onBackground();
    final returning = c.read(appLockProvider.notifier).onForeground();

    expect(c.read(appLockProvider).locked, isTrue);
    expect(auth.prompts, 2);
    auth.answer(true);
    await returning;
  });

  test('a failed or cancelled prompt keeps the lock, and the next unlock asks again', () async {
    await turnOn();
    final c = container();
    final lock = c.read(appLockProvider.notifier);

    final first = lock.unlock();
    auth.answer(false);
    expect(await first, isFalse);
    expect(c.read(appLockProvider).locked, isTrue);
    expect(c.read(appLockProvider).authenticating, isFalse);

    final second = lock.unlock();
    expect(auth.prompts, 2);
    auth.answer(true);
    expect(await second, isTrue);
    expect(c.read(appLockProvider).locked, isFalse);
  });

  test('a prompt that throws keeps the lock', () async {
    await turnOn();
    auth.error = Exception('no hardware');
    final c = container();

    expect(await c.read(appLockProvider.notifier).unlock(), isFalse);
    expect(c.read(appLockProvider).locked, isTrue);
    expect(c.read(appLockProvider).authenticating, isFalse);
  });

  test('one prompt at a time, and the prompt leaving the app does not lock it again', () async {
    await turnOn();
    final c = container();
    final lock = c.read(appLockProvider.notifier);

    final unlocking = lock.unlock();
    expect(await lock.unlock(), isFalse);

    // The device credential screen sends the app to the background and back while it shows.
    lock.onBackground();
    now = now.add(const Duration(seconds: 5));
    await lock.onForeground();
    expect(auth.prompts, 1);

    auth.answer(true);
    expect(await unlocking, isTrue);
    await lock.onForeground();
    expect(c.read(appLockProvider).locked, isFalse);
    expect(auth.prompts, 1);
  });

  test('turning it off lifts the lock without a prompt', () async {
    await turnOn();
    final c = container();
    expect(c.read(appLockProvider).locked, isTrue);

    c.read(appLockSettingsProvider.notifier).setEnabled(false);
    c.read(appLockProvider.notifier).release();

    expect(c.read(appLockProvider).locked, isFalse);
    await c.read(appLockProvider.notifier).onForeground();
    expect(c.read(appLockProvider).locked, isFalse);
    expect(auth.prompts, 0);
  });

  test('keeps the switch and the timeout in fork store ids', () async {
    expect(container().read(appLockSettingsProvider), (enabled: false, timeout: 0));

    final settings = container().read(appLockSettingsProvider.notifier);
    settings.setEnabled(true);
    settings.setTimeout(300);
    await Future<void>.delayed(Duration.zero);

    expect(StoreKey.appLockEnabled.id, 90011);
    expect(StoreKey.appLockTimeout.id, 90012);
    expect(Store.tryGet(StoreKey.appLockEnabled), isTrue);
    expect(Store.tryGet(StoreKey.appLockTimeout), 300);
    expect(container().read(appLockSettingsProvider), (enabled: true, timeout: 300));
  });

  test('reads an unknown stored timeout as immediately', () async {
    await Store.put(StoreKey.appLockTimeout, 42);
    expect(container().read(appLockSettingsProvider).timeout, 0);
  });
}
