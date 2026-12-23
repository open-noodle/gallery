import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:http/http.dart' as http;
import 'package:immich_mobile/domain/models/user.model.dart';
import 'package:immich_mobile/domain/services/user.service.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.providers.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.repository.dart';
import 'package:immich_mobile/providers/infrastructure/people.provider.dart';
import 'package:immich_mobile/providers/shared_space.provider.dart';
import 'package:immich_mobile/providers/user.provider.dart';
import 'package:immich_mobile/services/api.service.dart';
import 'package:mocktail/mocktail.dart';
import 'package:openapi/api.dart' as api;

import '../../fixtures/user.stub.dart';

class _MockApiService extends Mock implements ApiService {}

class _MockUserService extends Mock implements UserService {}

class _MockRepository extends Mock implements SuperAdministrationRepository {}

class _StubClient extends http.BaseClient {
  _StubClient(this.handler);

  final Future<http.StreamedResponse> Function(http.BaseRequest request) handler;

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) => handler(request);
}

class _StubCurrentUser extends CurrentUserProvider {
  _StubCurrentUser(super.service, UserDto? user) {
    state = user;
  }
}

const _spaces = [
  SuperAdministrationSpace(id: 'garden', name: 'Garden club', ownerName: 'Bob', memberCount: 2, isMember: false),
  SuperAdministrationSpace(id: 'family', name: 'Family', ownerName: 'Alice', memberCount: 3, isMember: true),
];

void main() {
  group('SuperAdministrationRepository', () {
    late api.ApiClient apiClient;
    late SuperAdministrationRepository sut;
    late List<Uri> requested;

    void reply(int status, String body) {
      apiClient.client = _StubClient((request) async {
        requested.add(request.url);
        final bytes = utf8.encode(body);
        return http.StreamedResponse(
          Stream.value(bytes),
          status,
          contentLength: bytes.length,
          headers: {'content-type': 'application/json'},
        );
      });
    }

    setUp(() {
      requested = [];
      apiClient = api.ApiClient(basePath: 'https://gallery.test/api');
      final apiService = _MockApiService();
      when(() => apiService.apiClient).thenReturn(apiClient);
      sut = SuperAdministrationRepository(apiService);
    });

    test('reads the role from the status endpoint', () async {
      reply(200, jsonEncode({'available': true, 'configured': true}));

      expect(await sut.isSuperAdministrator(), isTrue);
      expect(requested.single.path, '/api/gallery/super-administration/status');
    });

    test('fails closed on an older server, a non-administrator and a garbled answer', () async {
      reply(404, '{"message":"Cannot GET"}');
      expect(await sut.isSuperAdministrator(), isFalse);
      expect(await sut.spaces(), isEmpty);

      reply(403, '{"message":"Forbidden"}');
      expect(await sut.isSuperAdministrator(), isFalse);
      expect(await sut.spaces(), isEmpty);

      reply(200, 'not json');
      expect(await sut.isSuperAdministrator(), isFalse);
      expect(await sut.spaces(), isEmpty);

      reply(200, jsonEncode({'available': false, 'configured': true}));
      expect(await sut.isSuperAdministrator(), isFalse);
    });

    test('lists every Space with its owner, member count and the caller\'s membership', () async {
      reply(
        200,
        jsonEncode([
          {'id': 'garden', 'name': 'Garden club', 'ownerName': 'Bob', 'memberCount': '2', 'isMember': false},
          {'id': 'family', 'name': 'Family', 'ownerName': null, 'memberCount': 3, 'isMember': true},
          {'name': 'no id, skipped'},
        ]),
      );

      final spaces = await sut.spaces();

      expect(requested.single.path, '/api/gallery/super-administration/spaces');
      expect(
        [for (final s in spaces) (s.id, s.name, s.ownerName, s.memberCount, s.isMember)],
        [('garden', 'Garden club', 'Bob', 2, false), ('family', 'Family', null, 3, true)],
      );
    });
  });

  group('providers', () {
    late _MockRepository repository;

    ProviderContainer container({required UserDto? user, bool serverSupportsSpaces = true}) {
      final userService = _MockUserService();
      when(() => userService.tryGetMyUser()).thenReturn(user);
      when(() => userService.watchMyUser()).thenAnswer((_) => const Stream.empty());
      final c = ProviderContainer(
        overrides: [
          currentUserProvider.overrideWith((ref) => _StubCurrentUser(userService, user)),
          serverSupportsSpacesProvider.overrideWithValue(serverSupportsSpaces),
          superAdministrationRepositoryProvider.overrideWithValue(repository),
        ],
      );
      addTearDown(c.dispose);
      return c;
    }

    setUp(() {
      repository = _MockRepository();
      when(() => repository.isSuperAdministrator()).thenAnswer((_) async => true);
      when(() => repository.spaces()).thenAnswer((_) async => _spaces);
    });

    test('a user who is not an administrator never asks and holds no role', () async {
      final c = container(user: UserStub.user1);

      expect(await c.read(superAdministratorProvider.future), isFalse);
      expect(await c.read(superAdministrationSpacesProvider.future), isEmpty);
      verifyNever(() => repository.isSuperAdministrator());
      verifyNever(() => repository.spaces());
    });

    test('a server without Spaces (stock Immich) is never asked', () async {
      final c = container(user: UserStub.admin, serverSupportsSpaces: false);

      expect(await c.read(superAdministratorProvider.future), isFalse);
      verifyNever(() => repository.isSuperAdministrator());
    });

    test('an administrator without the role gets no Spaces list', () async {
      when(() => repository.isSuperAdministrator()).thenAnswer((_) async => false);
      final c = container(user: UserStub.admin);

      expect(await c.read(superAdministratorProvider.future), isFalse);
      expect(await c.read(superAdministrationSpacesProvider.future), isEmpty);
      verifyNever(() => repository.spaces());
    });

    test('a super-administrator reads only their non-member Spaces from the server', () async {
      final c = container(user: UserStub.admin);

      expect(await c.read(superAdministratorProvider.future), isTrue);
      await c.read(superAdministrationSpacesProvider.future);

      expect(c.read(superAdministrationOtherSpacesProvider).map((s) => s.id), ['garden']);
      expect(c.read(spaceReadFromServerProvider('garden')), isTrue);
      expect(c.read(spaceReadFromServerProvider('family')), isFalse);
      expect(c.read(spaceReadFromServerProvider('unknown')), isFalse);
    });
  });

  group('spaceLinkPublisherProvider', () {
    // A share link from a Space needs a real Owner or Editor membership, like the web app's canPublishLinks.
    for (final (readFromServer, editable, expected) in [
      (false, true, true),
      (false, false, false),
      (true, true, false),
      (true, false, false),
    ]) {
      test('not a member $readFromServer, own role can edit $editable', () async {
        final c = ProviderContainer(
          overrides: [
            spaceReadFromServerProvider.overrideWith((ref, spaceId) => readFromServer),
            driftSpaceEditableProvider.overrideWith((ref, spaceId) async => editable),
          ],
        );
        addTearDown(c.dispose);
        await c.read(driftSpaceEditableProvider('garden').future);

        expect(c.read(spaceLinkPublisherProvider('garden')), expected);
      });
    }
  });

  group('spaceAuthority', () {
    // Same table as the web app's spaceAuthority (web/src/lib/gallery/super-administration/space-authority.ts).
    final table = <(api.SharedSpaceRole?, bool), ({api.SharedSpaceRole? role, bool managing})>{
      (null, false): (role: null, managing: false),
      (api.SharedSpaceRole.viewer, false): (role: api.SharedSpaceRole.viewer, managing: false),
      (api.SharedSpaceRole.editor, false): (role: api.SharedSpaceRole.editor, managing: false),
      (api.SharedSpaceRole.owner, false): (role: api.SharedSpaceRole.owner, managing: false),
      (null, true): (role: api.SharedSpaceRole.owner, managing: true),
      (api.SharedSpaceRole.viewer, true): (role: api.SharedSpaceRole.owner, managing: true),
      (api.SharedSpaceRole.editor, true): (role: api.SharedSpaceRole.owner, managing: true),
      (api.SharedSpaceRole.owner, true): (role: api.SharedSpaceRole.owner, managing: false),
    };

    for (final MapEntry(key: (memberRole, superAdministrator), value: expected) in table.entries) {
      test('member role $memberRole, super-administrator $superAdministrator', () {
        expect(spaceAuthority(memberRole, superAdministrator: superAdministrator), expected);
      });
    }
  });
}
