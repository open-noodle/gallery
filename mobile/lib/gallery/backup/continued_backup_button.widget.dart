import 'dart:async';

import 'package:flutter/material.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/extensions/build_context_extensions.dart';
import 'package:immich_mobile/gallery/backup/continued_backup.provider.dart';
import 'package:immich_mobile/generated/translations.g.dart';
import 'package:immich_mobile/platform/continued_backup_api.g.dart';
import 'package:immich_mobile/providers/infrastructure/settings.provider.dart';
import 'package:immich_mobile/widgets/common/immich_toast.dart';

/// Shown on the Backup page where iOS supports it and backup is switched on.
class ContinuedBackupButton extends ConsumerWidget {
  const ContinuedBackupButton({super.key});

  Future<void> _start(BuildContext context, WidgetRef ref) async {
    final t = context.t;
    final message = switch (await ref.read(continuedBackupProvider.notifier).start()) {
      ContinuedBackupStartResult.started => null,
      ContinuedBackupStartResult.noWifi => t.continued_backup_no_wifi,
      ContinuedBackupStartResult.unsupported || ContinuedBackupStartResult.refused => t.continued_backup_refused,
    };
    if (message != null && context.mounted) {
      ImmichToast.show(context: context, msg: message, toastType: ToastType.error);
    }
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final supported = ref.watch(continuedBackupSupportedProvider).value ?? false;
    final backupEnabled = ref.watch(appConfigProvider.select((config) => config.backup.enabled));
    if (!supported || !backupEnabled) {
      return const SizedBox.shrink();
    }

    final status = ref.watch(continuedBackupProvider);
    final isIdle = status == ContinuedBackupStatus.idle;

    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          OutlinedButton.icon(
            onPressed: switch (status) {
              ContinuedBackupStatus.idle => () => unawaited(_start(context, ref)),
              ContinuedBackupStatus.starting => null,
              ContinuedBackupStatus.running => ref.read(continuedBackupProvider.notifier).stop,
            },
            icon: Icon(isIdle ? Icons.wifi_rounded : Icons.stop_rounded),
            label: Text(isIdle ? context.t.continued_backup_button : context.t.continued_backup_stop),
          ),
          const SizedBox(height: 6),
          Text(context.t.continued_backup_description, style: context.textTheme.bodySmall, textAlign: TextAlign.center),
        ],
      ),
    );
  }
}
