import 'dart:async';

import 'package:auto_route/auto_route.dart';
import 'package:flutter/material.dart';
import 'package:flutter_hooks/flutter_hooks.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/generated/translations.g.dart';
import 'package:immich_mobile/providers/background_sync.provider.dart';
import 'package:immich_mobile/providers/shared_space.provider.dart';
import 'package:immich_mobile/repositories/shared_space_api.repository.dart';
import 'package:immich_mobile/widgets/common/immich_toast.dart';
import 'package:immich_ui/immich_ui.dart';
import 'package:openapi/api.dart';

// A space's Settings (specs/2026-12-05-shared-favorites-design.md, "Mobile"): the signed-in member's own switches, the
// web's "Your preferences". Each affects only them, so every member sees the page.

@RoutePage()
class SpaceSettingsPage extends ConsumerWidget {
  final String spaceId;

  const SpaceSettingsPage({super.key, required this.spaceId});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final member = ref.watch(currentSpaceMemberProvider(spaceId));
    return Scaffold(
      appBar: AppBar(title: Text(context.t.settings)),
      body: switch (member) {
        AsyncData(:final value?) => SpaceMemberSettings(spaceId: spaceId, member: value),
        AsyncError(:final error) => Center(child: Text(context.t.spaces_space_load_failed(error: error.toString()))),
        AsyncData() => Center(child: Text(context.t.spaces_space_load_failed(error: context.t.unknown))),
        _ => const Center(child: CircularProgressIndicator()),
      },
    );
  }
}

/// The three switches. Each saves at once and is put back when the change fails; the switches hold the state from then
/// on (the space page refetches the member before it opens this page). One change at a time: the switches wait while a
/// save is in flight. Share my favorites shows only when the server sends the member's `shareFavorites`: an older server
/// has no such setting.
class SpaceMemberSettings extends HookConsumerWidget {
  final String spaceId;
  final SharedSpaceMemberResponseDto member;

  const SpaceMemberSettings({super.key, required this.spaceId, required this.member});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final sharesFavorites = member.shareFavorites.orElse(null);
    final showInTimeline = useState(member.showInTimeline);
    final sharePersonMetadata = useState(member.sharePersonMetadata);
    final shareFavorites = useState(sharesFavorites ?? false);
    final saving = useState(false);
    final repository = ref.read(sharedSpaceApiRepositoryProvider);

    /// Whether the change was saved.
    Future<bool> save(bool value, ValueNotifier<bool> state, Future<void> Function() write, String failed) async {
      saving.value = true;
      try {
        await write();
        return true;
      } catch (_) {
        if (context.mounted) {
          state.value = !value;
          ImmichToast.show(context: context, msg: failed, toastType: ToastType.error);
        }
        return false;
      } finally {
        if (context.mounted) {
          saving.value = false;
        }
      }
    }

    Future<void> setShowInTimeline(bool value) async {
      final saved = await save(
        value,
        showInTimeline,
        () => repository.updateMemberTimeline(spaceId, showInTimeline: value),
        context.t.space_album_timeline_update_failed,
      );
      if (!saved || !context.mounted) {
        return;
      }
      ImmichToast.show(
        context: context,
        msg: value ? context.t.spaces_added_to_timeline : context.t.spaces_removed_from_timeline,
        toastType: ToastType.success,
      );
      // The main timeline reads the member row from local Drift: pull it now rather than at the next sync.
      try {
        await ref.read(backgroundSyncProvider).syncRemote();
      } catch (_) {
        // The change is saved; the next sync brings it.
      }
    }

    return ListView(
      key: const Key('space-member-settings'),
      padding: const EdgeInsets.symmetric(vertical: 16),
      children: [
        SettingsSubTitle(title: context.t.spaces_your_preferences),
        Padding(
          padding: const EdgeInsets.fromLTRB(20, 4, 20, 8),
          child: Text(
            context.t.spaces_your_preferences_description,
            style: Theme.of(context).textTheme.bodyMedium?.copyWith(color: Theme.of(context).colorScheme.outline),
          ),
        ),
        SettingsSwitchListTile(
          key: const Key('space-settings-timeline'),
          valueNotifier: showInTimeline,
          enabled: !saving.value,
          title: context.t.spaces_show_on_timeline,
          subtitle: context.t.spaces_show_on_timeline_description,
          onChanged: (value) => unawaited(setShowInTimeline(value)),
        ),
        SettingsSwitchListTile(
          key: const Key('space-settings-person-metadata'),
          valueNotifier: sharePersonMetadata,
          enabled: !saving.value,
          title: context.t.spaces_share_person_metadata,
          subtitle: context.t.spaces_share_person_metadata_description,
          onChanged: (value) => unawaited(
            save(
              value,
              sharePersonMetadata,
              () => repository.updateMemberPreferences(spaceId, sharePersonMetadata: value),
              context.t.errors.unable_to_update_person_metadata_sharing,
            ),
          ),
        ),
        if (sharesFavorites != null)
          SettingsSwitchListTile(
            key: const Key('space-settings-favorites'),
            valueNotifier: shareFavorites,
            enabled: !saving.value,
            title: context.t.spaces_share_favorites,
            subtitle: context.t.spaces_share_favorites_description,
            onChanged: (value) => unawaited(
              save(
                value,
                shareFavorites,
                () => repository.updateMemberPreferences(spaceId, shareFavorites: value),
                context.t.errors.unable_to_update_favorites_sharing,
              ),
            ),
          ),
      ],
    );
  }
}
