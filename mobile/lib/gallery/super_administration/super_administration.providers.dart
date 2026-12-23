import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.repository.dart';
import 'package:immich_mobile/providers/infrastructure/people.provider.dart';
import 'package:immich_mobile/providers/shared_space.provider.dart';
import 'package:immich_mobile/providers/user.provider.dart';
import 'package:openapi/api.dart';

/// Whether the signed-in account holds the super-administrator role. Only administrators can hold it, so nobody else
/// asks; a stock Immich server (no Spaces), an older Gallery server (404) or any failure reads as false.
final superAdministratorProvider = FutureProvider<bool>((ref) async {
  final isAdmin = ref.watch(currentUserProvider.select((user) => user?.isAdmin ?? false));
  if (!isAdmin || !ref.watch(serverSupportsSpacesProvider)) {
    return false;
  }
  return ref.watch(superAdministrationRepositoryProvider).isSuperAdministrator();
});

/// Every Space on the server, for a super-administrator; empty for everyone else.
final superAdministrationSpacesProvider = FutureProvider<List<SuperAdministrationSpace>>((ref) async {
  if (!await ref.watch(superAdministratorProvider.future)) {
    return const [];
  }
  return ref.watch(superAdministrationRepositoryProvider).spaces();
});

/// The Spaces a super-administrator manages without being a member. The phone syncs only the Spaces its account is a
/// member of, so these are read from the server (photos, linked albums, folders, people's photos) instead of the
/// local database.
final superAdministrationOtherSpacesProvider = Provider<List<SuperAdministrationSpace>>(
  (ref) => [
    for (final space in ref.watch(superAdministrationSpacesProvider).valueOrNull ?? const <SuperAdministrationSpace>[])
      if (!space.isMember) space,
  ],
);

/// Whether [spaceId] is one the signed-in super-administrator is not a member of, so its contents come from the
/// server. False until the list is known, and for every member.
final spaceReadFromServerProvider = Provider.family<bool, String>(
  (ref, spaceId) => ref.watch(superAdministrationOtherSpacesProvider).any((space) => space.id == spaceId),
);

/// Whether the viewer may publish a share link from [spaceId], for a page they can already edit. The server asks for a
/// real Owner or Editor membership, which super-administration does not stand in for. Open until the role is known.
final spaceLinkPublisherProvider = Provider.family<bool, String>(
  (ref, spaceId) =>
      !ref.watch(spaceReadFromServerProvider(spaceId)) &&
      (ref.watch(driftSpaceEditableProvider(spaceId)).valueOrNull ?? true),
);

/// The authority the viewer has in a Space, mirroring the web app's `spaceAuthority`: a super-administrator acts as
/// the Space's owner without being one (`managing`), and every other account has its member role.
typedef SpaceAuthority = ({SharedSpaceRole? role, bool managing});

SpaceAuthority spaceAuthority(SharedSpaceRole? memberRole, {required bool superAdministrator}) {
  final managing = superAdministrator && memberRole != SharedSpaceRole.owner;
  return (role: managing ? SharedSpaceRole.owner : memberRole, managing: managing);
}
