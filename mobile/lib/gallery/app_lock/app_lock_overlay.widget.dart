import 'dart:async';

import 'package:flutter/material.dart';
import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/extensions/build_context_extensions.dart';
import 'package:immich_mobile/gallery/app_lock/app_lock.provider.dart';
import 'package:immich_mobile/generated/translations.g.dart';

/// Covers the app with the lock screen while it is locked (specs/2026-11-30-app-lock-design.md). The app stays
/// mounted underneath, so the page and its state are there again after an unlock.
class AppLockOverlay extends ConsumerStatefulWidget {
  final Widget child;

  const AppLockOverlay({super.key, required this.child});

  @override
  ConsumerState<AppLockOverlay> createState() => _AppLockOverlayState();
}

class _AppLockOverlayState extends ConsumerState<AppLockOverlay> {
  late final AppLifecycleListener _lifecycle;

  @override
  void initState() {
    super.initState();
    _lifecycle = AppLifecycleListener(
      onPause: () => ref.read(appLockProvider.notifier).onBackground(),
      onResume: () => unawaited(ref.read(appLockProvider.notifier).onForeground()),
    );
    // A cold start with app lock on starts locked; ask straight away rather than waiting for a tap.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted && ref.read(appLockProvider).locked) {
        unawaited(ref.read(appLockProvider.notifier).unlock());
      }
    });
  }

  @override
  void dispose() {
    _lifecycle.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final locked = ref.watch(appLockProvider.select((state) => state.locked));
    return Stack(children: [widget.child, if (locked) const _AppLockScreen()]);
  }
}

class _AppLockScreen extends ConsumerWidget {
  const _AppLockScreen();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    return Scaffold(
      key: const Key('app-lock-screen'),
      backgroundColor: context.colorScheme.surface,
      body: SafeArea(
        child: Center(
          child: Padding(
            padding: const EdgeInsets.symmetric(horizontal: 32),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(Icons.lock_outline_rounded, size: 64, color: context.colorScheme.primary),
                const SizedBox(height: 24),
                Text(context.t.app_lock_locked, style: context.textTheme.headlineSmall, textAlign: TextAlign.center),
                const SizedBox(height: 32),
                FilledButton.icon(
                  onPressed: () => unawaited(ref.read(appLockProvider.notifier).unlock()),
                  icon: const Icon(Icons.fingerprint_rounded),
                  label: Text(context.t.app_lock_unlock),
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
