import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_hooks/flutter_hooks.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/gallery/app_lock/app_lock.provider.dart';
import 'package:immich_mobile/generated/translations.g.dart';
import 'package:immich_mobile/services/local_auth.service.dart';
import 'package:immich_ui/immich_ui.dart';

/// The app lock section in the preference settings (specs/2026-11-30-app-lock-design.md).
class AppLockSetting extends HookConsumerWidget {
  const AppLockSetting({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settings = ref.watch(appLockSettingsProvider);
    final enabled = useValueNotifier(settings.enabled);
    // The tile only reads the notifier; listen so the switch shows a refused change going back off.
    useValueListenable(enabled);

    Future<void> onChanged(bool enable) async {
      final notifier = ref.read(appLockSettingsProvider.notifier);
      if (!enable) {
        notifier.setEnabled(false);
        ref.read(appLockProvider.notifier).release();
        return;
      }

      // Turning it on takes one successful check, so a device without a screen lock cannot lock itself out.
      final reason = context.t.app_lock_turn_on_reason;
      final unavailable = context.t.app_lock_unavailable;
      final messenger = ScaffoldMessenger.of(context);
      final localAuth = ref.read(localAuthServiceProvider);
      if (!(await localAuth.getStatus()).canAuthenticate) {
        enabled.value = false;
        messenger.showSnackBar(SnackBar(content: Text(unavailable)));
        return;
      }
      if (!await localAuth.authenticate(reason)) {
        enabled.value = false;
        return;
      }
      notifier.setEnabled(true);
    }

    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        SettingGroupTitle(title: context.t.app_lock, icon: Icons.lock_outline_rounded),
        SettingsSwitchListTile(
          valueNotifier: enabled,
          title: context.t.app_lock,
          subtitle: context.t.app_lock_description,
          onChanged: (value) => unawaited(onChanged(value)),
        ),
        if (settings.enabled)
          ListTile(
            title: Text(context.t.app_lock_after),
            trailing: DropdownButton<int>(
              key: const Key('app-lock-timeout'),
              value: settings.timeout,
              underline: const SizedBox.shrink(),
              items: [
                for (final seconds in appLockTimeouts)
                  DropdownMenuItem(value: seconds, child: Text(appLockTimeoutLabel(context, seconds))),
              ],
              onChanged: (seconds) {
                if (seconds != null) {
                  ref.read(appLockSettingsProvider.notifier).setTimeout(seconds);
                }
              },
            ),
          ),
      ],
    );
  }
}

String appLockTimeoutLabel(BuildContext context, int seconds) {
  if (seconds == 0) {
    return context.t.app_lock_immediately;
  }
  if (seconds < 60) {
    return context.t.app_lock_seconds(count: seconds);
  }
  return context.t.app_lock_minutes(count: seconds ~/ 60);
}
