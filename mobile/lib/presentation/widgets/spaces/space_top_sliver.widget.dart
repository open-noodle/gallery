import 'package:flutter/material.dart';
import 'package:immich_mobile/presentation/widgets/spaces/space_albums_shelf.widget.dart';
import 'package:immich_mobile/widgets/spaces/sync_status_banner.dart';

/// Combined top sliver: sync banner stacked above the Albums shelf.
///
/// Used as the single `topSliverWidget` passed to [Timeline] on
/// [SpaceDetailPage], replacing the bare [SyncStatusBannerSliver].
///
/// D2 decision (spec §2): [Timeline] accepts ONE [topSliverWidget]. Rather
/// than changing Timeline's API (which would also change scrubber-offset
/// math), we compose both header sections here.
class SpaceTopSliver extends StatelessWidget {
  const SpaceTopSliver({
    super.key,
    required this.spaceId,
    required this.canEdit,
    required this.onLinkTap,
    required this.onAlbumTap,
    this.onSeeAll,
  });

  final String spaceId;
  final bool canEdit;
  final VoidCallback onLinkTap;
  final void Function(String albumId) onAlbumTap;

  /// Invoked when the user taps "See all ▸" in the shelf header. The caller
  /// pushes [SpaceAlbumsRoute]. If null, the tap is a no-op.
  final VoidCallback? onSeeAll;

  @override
  Widget build(BuildContext context) {
    return SliverToBoxAdapter(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const SyncStatusBanner(),
          SpaceAlbumsShelf(
            spaceId: spaceId,
            canEdit: canEdit,
            onLinkTap: onLinkTap,
            onAlbumTap: onAlbumTap,
            onSeeAll: onSeeAll,
          ),
        ],
      ),
    );
  }
}
