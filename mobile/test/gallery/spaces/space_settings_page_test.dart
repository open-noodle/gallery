import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/domain/models/user.model.dart';
import 'package:immich_mobile/domain/services/user.service.dart';
import 'package:immich_mobile/domain/utils/background_sync.dart';
import 'package:immich_mobile/gallery/spaces/space_settings.page.dart';
import 'package:immich_mobile/providers/background_sync.provider.dart';
import 'package:immich_mobile/providers/user.provider.dart';
import 'package:immich_mobile/repositories/shared_space_api.repository.dart';
import 'package:mocktail/mocktail.dart';
import 'package:openapi/api.dart';

import '../../widget_tester_extensions.dart';

// The member's own switches in a space's Settings (specs/2026-12-05-shared-favorites-design.md, "Mobile").

class _MockSharedSpaceApiRepository extends Mock implements SharedSpaceApiRepository {}

class _MockBackgroundSyncManager extends Mock implements BackgroundSyncManager {}

class _MockUserService extends Mock implements UserService {}

/// The signed-in user, `me`, as the member list names them.
class _Me extends CurrentUserProvider {
  _Me(super.service) {
    state = UserDto(id: 'me', email: 'me@example.com', name: 'Me', profileChangedAt: DateTime(2024));
  }
}

const _spaceId = 'space-1';

SharedSpaceMemberResponseDto _member({
  bool showInTimeline = true,
  bool sharePersonMetadata = true,
  Optional<bool?> shareFavorites = const Optional.present(false),
}) => SharedSpaceMemberResponseDto(
  userId: 'me',
  name: 'Me',
  email: 'me@example.com',
  role: SharedSpaceRole.viewer,
  joinedAt: '2024-01-01T00:00:00Z',
  showInTimeline: showInTimeline,
  sharePersonMetadata: sharePersonMetadata,
  shareFavorites: shareFavorites,
);

/// `ImmichToast` schedules a 3s timer outside the frame scheduler: pump past it so teardown finds none pending.
Future<void> _settleToast(WidgetTester tester) async {
  await tester.pumpAndSettle();
  await tester.pump(const Duration(seconds: 4));
  await tester.pumpAndSettle();
}

bool _isOn(WidgetTester tester, String key) => tester
    .widget<SwitchListTile>(find.descendant(of: find.byKey(Key(key)), matching: find.byType(SwitchListTile)))
    .value;

void main() {
  late _MockSharedSpaceApiRepository repository;
  late _MockBackgroundSyncManager sync;

  setUp(() {
    repository = _MockSharedSpaceApiRepository();
    sync = _MockBackgroundSyncManager();
    when(() => sync.syncRemote()).thenAnswer((_) async => true);
  });

  Future<void> pump(WidgetTester tester, SharedSpaceMemberResponseDto member) => tester.pumpConsumerWidget(
    Scaffold(
      body: SpaceMemberSettings(spaceId: _spaceId, member: member),
    ),
    overrides: [
      sharedSpaceApiRepositoryProvider.overrideWithValue(repository),
      backgroundSyncProvider.overrideWithValue(sync),
    ],
  );

  testWidgets("shows the three switches with the member's values", (tester) async {
    await pump(tester, _member(showInTimeline: false, shareFavorites: const Optional.present(true)));

    expect(find.text('Your preferences'), findsOneWidget);
    expect(_isOn(tester, 'space-settings-timeline'), isFalse);
    expect(_isOn(tester, 'space-settings-person-metadata'), isTrue);
    expect(_isOn(tester, 'space-settings-favorites'), isTrue);
    expect(find.text('Share my favorites'), findsOneWidget);
  });

  testWidgets('hides Share my favorites when the server has no such setting (an older server)', (tester) async {
    await pump(tester, _member(shareFavorites: const Optional.absent()));

    expect(find.byKey(const Key('space-settings-favorites')), findsNothing);
    expect(find.byKey(const Key('space-settings-person-metadata')), findsOneWidget);
  });

  testWidgets('Share my favorites saves only that preference, for this space', (tester) async {
    when(
      () => repository.updateMemberPreferences(_spaceId, shareFavorites: true),
    ).thenAnswer((_) async => _member(shareFavorites: const Optional.present(true)));
    await pump(tester, _member());

    await tester.tap(find.byKey(const Key('space-settings-favorites')));
    await tester.pumpAndSettle();

    verify(() => repository.updateMemberPreferences(_spaceId, shareFavorites: true)).called(1);
    verifyNoMoreInteractions(repository);
    expect(_isOn(tester, 'space-settings-favorites'), isTrue);
  });

  testWidgets('Share person names saves only that preference', (tester) async {
    when(
      () => repository.updateMemberPreferences(_spaceId, sharePersonMetadata: false),
    ).thenAnswer((_) async => _member(sharePersonMetadata: false));
    await pump(tester, _member());

    await tester.tap(find.byKey(const Key('space-settings-person-metadata')));
    await tester.pumpAndSettle();

    verify(() => repository.updateMemberPreferences(_spaceId, sharePersonMetadata: false)).called(1);
    expect(_isOn(tester, 'space-settings-person-metadata'), isFalse);
  });

  testWidgets('the timeline switch saves it and pulls the change into the local timeline', (tester) async {
    when(
      () => repository.updateMemberTimeline(_spaceId, showInTimeline: false),
    ).thenAnswer((_) async => _member(showInTimeline: false));
    await pump(tester, _member());

    await tester.tap(find.byKey(const Key('space-settings-timeline')));
    await _settleToast(tester);

    verify(() => repository.updateMemberTimeline(_spaceId, showInTimeline: false)).called(1);
    verify(() => sync.syncRemote()).called(1);
    expect(_isOn(tester, 'space-settings-timeline'), isFalse);
  });

  testWidgets('the whole page: a save keeps the switches on screen, and they wait for it', (tester) async {
    final users = _MockUserService();
    when(() => users.tryGetMyUser()).thenReturn(null);
    when(() => users.watchMyUser()).thenAnswer((_) => const Stream<UserDto?>.empty());
    // The member comes the way the app reads it: the space's member list, then the signed-in user's row.
    when(() => repository.getMembers(_spaceId)).thenAnswer((_) async => [_member()]);
    final pending = Completer<SharedSpaceMemberResponseDto>();
    when(() => repository.updateMemberPreferences(_spaceId, shareFavorites: true)).thenAnswer((_) => pending.future);
    await tester.pumpConsumerWidget(
      const SpaceSettingsPage(spaceId: _spaceId),
      overrides: [
        currentUserProvider.overrideWith((ref) => _Me(users)),
        sharedSpaceApiRepositoryProvider.overrideWithValue(repository),
        backgroundSyncProvider.overrideWithValue(sync),
      ],
    );
    expect(find.byKey(const Key('space-member-settings')), findsOneWidget);

    await tester.tap(find.byKey(const Key('space-settings-favorites')));
    await tester.pump();
    // While it saves, another switch does nothing.
    await tester.tap(find.byKey(const Key('space-settings-person-metadata')));
    await tester.pump();
    expect(_isOn(tester, 'space-settings-person-metadata'), isTrue);

    pending.complete(_member(shareFavorites: const Optional.present(true)));
    await tester.pumpAndSettle();

    expect(find.byType(CircularProgressIndicator), findsNothing);
    expect(_isOn(tester, 'space-settings-favorites'), isTrue);
    verify(() => repository.getMembers(_spaceId)).called(1);
    verify(() => repository.updateMemberPreferences(_spaceId, shareFavorites: true)).called(1);
    verifyNoMoreInteractions(repository);
  });

  testWidgets('a failed change puts the switch back and says so', (tester) async {
    when(() => repository.updateMemberPreferences(_spaceId, shareFavorites: true)).thenThrow(ApiException(500, 'boom'));
    await pump(tester, _member());

    await tester.tap(find.byKey(const Key('space-settings-favorites')));
    await tester.pump();

    expect(_isOn(tester, 'space-settings-favorites'), isFalse);
    expect(find.text('Unable to update favorites sharing'), findsOneWidget);
    await _settleToast(tester);
  });
}
