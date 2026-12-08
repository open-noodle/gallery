import 'package:drift/drift.dart' as drift;
import 'package:drift/native.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/data/db/main/database.dart';
import 'package:immich_mobile/domain/models/store.model.dart';
import 'package:immich_mobile/domain/services/store.service.dart';
import 'package:immich_mobile/entities/store.entity.dart';
import 'package:immich_mobile/gallery/app_lock/app_lock.provider.dart';
import 'package:immich_mobile/gallery/app_lock/app_lock_overlay.widget.dart';
import 'package:immich_mobile/gallery/app_lock/app_lock_setting.dart';
import 'package:immich_mobile/infrastructure/repositories/store.repository.dart';
import 'package:immich_mobile/services/local_auth.service.dart';

import '../../widget_tester_extensions.dart';
import 'fake_local_auth.dart';

// App lock's screens (specs/2026-11-30-app-lock-design.md).
//
//   Overlay   Given app lock on   Then it starts covered, the app mounted underneath, and asks without a tap
//                                 When the prompt succeeds         Then the app shows again
//                                 When it fails                    Then the Unlock button asks again
//                                 When the app leaves and returns  Then it is covered again and asks
//   Setting   When it is turned on              Then it asks first, and shows the timeout once confirmed
//             When the prompt is refused        Then it stays off
//             Given no screen lock on the device  Then it stays off and says why, without a prompt
//             When it is turned off while locked  Then the lock lifts without a prompt
//             The timeout menu offers immediately, 30 seconds, 1, 5 and 15 minutes and keeps the choice

void main() {
  late Drift db;
  late FakeLocalAuth auth;
  final lockScreen = find.byKey(const Key('app-lock-screen'));

  setUpAll(() async {
    TestWidgetsFlutterBinding.ensureInitialized();
    drift.driftRuntimeOptions.dontWarnAboutMultipleDatabases = true;
    db = Drift(drift.DatabaseConnection(NativeDatabase.memory(), closeStreamsSynchronously: true));
    await StoreService.init(storeRepository: StoreRepository(db), listenUpdates: false);
  });

  setUp(() async {
    await Store.clear();
    auth = FakeLocalAuth();
  });

  tearDownAll(() async => db.close());

  List<Override> overrides() => [localAuthServiceProvider.overrideWithValue(auth)];

  Future<void> turnOn() => Store.put(StoreKey.appLockEnabled, true);

  Future<void> pumpOverlay(WidgetTester tester) =>
      tester.pumpConsumerWidget(const AppLockOverlay(child: Text('the app')), overrides: overrides());

  Future<void> pumpSetting(WidgetTester tester) =>
      tester.pumpConsumerWidget(const Scaffold(body: AppLockSetting()), overrides: overrides());

  bool switchValue(WidgetTester tester) => tester.widget<SwitchListTile>(find.byType(SwitchListTile)).value;

  ProviderContainer containerOf(WidgetTester tester, Finder finder) =>
      ProviderScope.containerOf(tester.element(finder));

  void lifecycle(WidgetTester tester, List<AppLifecycleState> states) {
    for (final state in states) {
      tester.binding.handleAppLifecycleStateChanged(state);
    }
  }

  testWidgets('starts covered with the app mounted underneath, asks on its own, and uncovers on success', (
    tester,
  ) async {
    await turnOn();
    await pumpOverlay(tester);

    expect(lockScreen, findsOneWidget);
    expect(find.text('Gallery is locked'), findsOneWidget);
    expect(find.text('the app'), findsOneWidget);
    expect(auth.prompts, 1);

    auth.answer(true);
    await tester.pumpAndSettle();
    expect(lockScreen, findsNothing);
    expect(find.text('the app'), findsOneWidget);
  });

  testWidgets('a failed prompt leaves the lock screen, and its button asks again', (tester) async {
    await turnOn();
    await pumpOverlay(tester);
    auth.answer(false);
    await tester.pumpAndSettle();
    expect(lockScreen, findsOneWidget);

    await tester.tap(find.text('Unlock'));
    await tester.pumpAndSettle();
    expect(auth.prompts, 2);
    auth.answer(true);
    await tester.pumpAndSettle();
    expect(lockScreen, findsNothing);
  });

  testWidgets('covers the app again when it comes back from the background', (tester) async {
    await turnOn();
    await pumpOverlay(tester);
    auth.answer(true);
    await tester.pumpAndSettle();

    lifecycle(tester, [AppLifecycleState.inactive, AppLifecycleState.hidden, AppLifecycleState.paused]);
    lifecycle(tester, [AppLifecycleState.hidden, AppLifecycleState.inactive, AppLifecycleState.resumed]);
    await tester.pumpAndSettle();

    expect(lockScreen, findsOneWidget);
    expect(auth.prompts, 2);
    auth.answer(true);
    await tester.pumpAndSettle();
    expect(lockScreen, findsNothing);
  });

  testWidgets('off: the app is never covered and nothing asks', (tester) async {
    await pumpOverlay(tester);
    lifecycle(tester, [AppLifecycleState.inactive, AppLifecycleState.hidden, AppLifecycleState.paused]);
    lifecycle(tester, [AppLifecycleState.hidden, AppLifecycleState.inactive, AppLifecycleState.resumed]);
    await tester.pumpAndSettle();

    expect(lockScreen, findsNothing);
    expect(auth.prompts, 0);
  });

  testWidgets('turning it on asks first, then keeps it and shows the timeout', (tester) async {
    await pumpSetting(tester);
    expect(find.text('Lock after'), findsNothing);

    await tester.tap(find.byType(SwitchListTile));
    await tester.pumpAndSettle();
    expect(auth.reasons, ["Confirm it's you to turn on app lock"]);

    auth.answer(true);
    await tester.pumpAndSettle();
    expect(Store.tryGet(StoreKey.appLockEnabled), isTrue);
    expect(switchValue(tester), isTrue);
    expect(find.text('Lock after'), findsOneWidget);
    expect(find.text('Immediately'), findsWidgets);
  });

  testWidgets('a refused prompt leaves it off', (tester) async {
    await pumpSetting(tester);
    await tester.tap(find.byType(SwitchListTile));
    await tester.pumpAndSettle();

    auth.answer(false);
    await tester.pumpAndSettle();
    expect(Store.tryGet(StoreKey.appLockEnabled), isNot(isTrue));
    expect(switchValue(tester), isFalse);
    expect(find.text('Lock after'), findsNothing);
  });

  testWidgets('a device without a screen lock cannot turn it on, and is told why', (tester) async {
    auth.canAuthenticate = false;
    await pumpSetting(tester);
    await tester.tap(find.byType(SwitchListTile));
    await tester.pumpAndSettle();

    expect(auth.prompts, 0);
    expect(switchValue(tester), isFalse);
    expect(find.text('Set up a screen lock on this device to use app lock'), findsOneWidget);
  });

  testWidgets('turning it off lifts the lock without a prompt', (tester) async {
    await turnOn();
    await pumpSetting(tester);
    final container = containerOf(tester, find.byType(AppLockSetting));
    expect(container.read(appLockProvider).locked, isTrue);
    expect(switchValue(tester), isTrue);

    await tester.tap(find.byType(SwitchListTile));
    await tester.pumpAndSettle();
    expect(Store.tryGet(StoreKey.appLockEnabled), isFalse);
    expect(container.read(appLockProvider).locked, isFalse);
    expect(auth.prompts, 0);
  });

  testWidgets('the timeout menu offers its choices and keeps the one picked', (tester) async {
    await turnOn();
    await pumpSetting(tester);

    await tester.tap(find.byKey(const Key('app-lock-timeout')));
    await tester.pumpAndSettle();
    for (final label in ['Immediately', '30 seconds', '1 minute', '5 minutes', '15 minutes']) {
      expect(find.text(label), findsWidgets);
    }

    await tester.tap(find.text('5 minutes').last);
    await tester.pumpAndSettle();
    expect(Store.tryGet(StoreKey.appLockTimeout), 300);
    expect(containerOf(tester, find.byType(AppLockSetting)).read(appLockSettingsProvider).timeout, 300);
  });
}
