import 'package:auto_route/auto_route.dart';
import 'package:flutter/material.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/extensions/build_context_extensions.dart';
import 'package:immich_mobile/gallery/super_administration/super_administration.providers.dart';
import 'package:immich_mobile/generated/translations.g.dart';
import 'package:immich_mobile/providers/shared_space.provider.dart';
import 'package:immich_mobile/routing/router.dart';

/// The app bar button on the Spaces tab that opens [SuperAdministrationSpacesPage]. Renders nothing unless the
/// account holds the super-administrator role, so members, older servers and stock Immich never see it.
class SuperAdministrationSpacesButton extends ConsumerWidget {
  const SuperAdministrationSpacesButton({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    if (!(ref.watch(superAdministratorProvider).valueOrNull ?? false)) {
      return const SizedBox.shrink();
    }
    return IconButton(
      key: const Key('super-administration-spaces-button'),
      icon: const Icon(Icons.admin_panel_settings_outlined),
      tooltip: context.t.super_administration.all_spaces,
      onPressed: () =>
          Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => const SuperAdministrationSpacesPage())),
    );
  }
}

/// Every Space on the server, for a super-administrator: the ones they are a member of and the ones they manage
/// without being one. Opening a Space shows the normal Space page with owner controls (SpaceDetailPage).
class SuperAdministrationSpacesPage extends ConsumerWidget {
  const SuperAdministrationSpacesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final spaces = ref.watch(superAdministrationSpacesProvider);
    return Scaffold(
      appBar: AppBar(title: Text(context.t.super_administration.all_spaces), centerTitle: false),
      body: RefreshIndicator(
        onRefresh: () async {
          ref.invalidate(superAdministrationSpacesProvider);
          await ref.read(superAdministrationSpacesProvider.future);
        },
        child: spaces.when(
          loading: () => const Center(child: CircularProgressIndicator()),
          error: (_, _) => ListView(children: [_Empty(text: context.t.super_administration.no_spaces)]),
          data: (spaces) => ListView.builder(
            itemCount: spaces.length + 1,
            itemBuilder: (context, index) {
              if (index == 0) {
                return Padding(
                  padding: const EdgeInsets.fromLTRB(16, 12, 16, 8),
                  child: Text(
                    spaces.isEmpty
                        ? context.t.super_administration.no_spaces
                        : context.t.super_administration.spaces_description,
                    style: context.textTheme.bodyMedium?.copyWith(color: context.colorScheme.onSurfaceVariant),
                  ),
                );
              }
              final space = spaces[index - 1];
              return ListTile(
                key: Key('super-administration-space-${space.id}'),
                leading: const Icon(Icons.workspaces_outlined),
                title: Text(space.name),
                subtitle: Text(
                  space.isMember
                      ? context.t.super_administration.space_member
                      : context.t.super_administration.space_summary(
                          owner: space.ownerName ?? context.t.unknown,
                          count: space.memberCount,
                        ),
                ),
                trailing: const Icon(Icons.chevron_right),
                onTap: () async {
                  await context.pushRoute(SpaceDetailRoute(spaceId: space.id));
                  ref.invalidate(superAdministrationSpacesProvider);
                  ref.invalidate(sharedSpacesProvider);
                },
              );
            },
          ),
        ),
      ),
    );
  }
}

class _Empty extends StatelessWidget {
  const _Empty({required this.text});

  final String text;

  @override
  Widget build(BuildContext context) => Padding(padding: const EdgeInsets.all(24), child: Text(text));
}
