// Exporter for gallery-android/fixtures/actions/viewer-eligibility.json: the full truth table of
// ActionButtonType.shouldShow (lib/utils/action_button.utils.dart), the pure function that decides which buttons the asset
// viewer menu offers. Every combination of the inputs it reads is enumerated; nothing is sampled.
import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/constants/enums.dart';
import 'package:immich_mobile/domain/models/album/album.model.dart';
import 'package:immich_mobile/domain/models/asset/base_asset.model.dart';
import 'package:immich_mobile/domain/services/timeline.service.dart';
import 'package:immich_mobile/utils/action_button.utils.dart';

import '../fixture_support.dart';

RemoteAsset _remote({String? localId}) => RemoteAsset(
  id: 'remote',
  name: 'remote',
  ownerId: 'owner',
  checksum: 'c',
  type: AssetType.image,
  createdAt: DateTime.utc(2026),
  updatedAt: DateTime.utc(2026),
  localId: localId,
  isEdited: false,
);

LocalAsset _local({String? remoteId}) => LocalAsset(
  id: 'local',
  remoteId: remoteId,
  name: 'local',
  type: AssetType.image,
  createdAt: DateTime.utc(2026),
  updatedAt: DateTime.utc(2026),
  playbackStyle: AssetPlaybackStyle.image,
  isEdited: false,
);

RemoteAlbum _album({required bool activity, required bool shared}) => RemoteAlbum(
  id: 'album',
  name: 'Album',
  ownerId: 'owner',
  description: '',
  createdAt: DateTime.utc(2026),
  updatedAt: DateTime.utc(2026),
  isActivityEnabled: activity,
  order: AlbumAssetOrder.desc,
  assetCount: 0,
  ownerName: 'owner',
  isShared: shared,
  isPinned: false,
);

void main() {
  test('the committed viewer eligibility table equals what ActionButtonType.shouldShow returns', () {
    final assets = <String, BaseAsset>{
      'remote_only': _remote(),
      'remote_with_device_copy': _remote(localId: 'local'),
      'device_with_server_copy': _local(remoteId: 'remote'),
      'device_only': _local(),
    };
    final albums = <String, RemoteAlbum?>{
      'none': null,
      'plain': _album(activity: false, shared: false),
      'shared_without_activity': _album(activity: false, shared: true),
      'activity_not_shared': _album(activity: true, shared: false),
      'shared_with_activity': _album(activity: true, shared: true),
    };
    // Origins differ only in whether they are one of the six viewInTimeline and restore rules name, plus "any other".
    const origins = [
      TimelineOrigin.main,
      TimelineOrigin.deepLink,
      TimelineOrigin.trash,
      TimelineOrigin.lockedFolder,
      TimelineOrigin.archive,
      TimelineOrigin.localAlbum,
      TimelineOrigin.remoteAlbum,
    ];
    const types = ActionButtonType.values;
    final masks = <int>[];
    final bools = [false, true];
    for (final asset in assets.entries) {
      for (final isOwner in bools) {
        for (final isArchived in bools) {
          for (final isInLockedView in bools) {
            for (final isStacked in bools) {
              for (final album in albums.entries) {
                for (final troubleshooting in bools) {
                  for (final isCasting in bools) {
                    for (final origin in origins) {
                      for (final selectedCount in [1, 2]) {
                        final context = ActionButtonContext(
                          asset: asset.value,
                          isOwner: isOwner,
                          isArchived: isArchived,
                          isStacked: isStacked,
                          isInLockedView: isInLockedView,
                          currentAlbum: album.value,
                          advancedTroubleshooting: troubleshooting,
                          source: ActionSource.viewer,
                          isCasting: isCasting,
                          timelineOrigin: origin,
                          selectedCount: selectedCount,
                        );
                        var mask = 0;
                        for (var i = 0; i < types.length; i++) {
                          if (types[i].shouldShow(context)) {
                            mask |= 1 << i;
                          }
                        }
                        masks.add(mask);
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }

    // A table that cannot fail proves nothing: every button must be shown in some row and hidden in another, except the ones
    // the code shows unconditionally.
    const alwaysShown = {
      ActionButtonType.openInfo,
      ActionButtonType.share,
      ActionButtonType.delete,
      ActionButtonType.slideshow,
    };
    for (var i = 0; i < types.length; i++) {
      final shown = masks.where((m) => m & (1 << i) != 0).length;
      if (alwaysShown.contains(types[i])) {
        expect(shown, masks.length, reason: '${types[i].name} is documented as always shown');
      } else {
        expect(shown, allOf(greaterThan(0), lessThan(masks.length)), reason: '${types[i].name} has only one outcome');
      }
    }

    expectFixture('actions/viewer-eligibility.json', {
      'format': fixtureFormat,
      'suite': 'viewer-eligibility',
      'source': 'mobile/lib/utils/action_button.utils.dart',
      'notes':
          'ActionButtonType.shouldShow over every combination of its inputs. `source` is not an input of shouldShow, so it is not a '
          'column. each mask has bit i set when buttons[i] is shown. Origins other than the seven listed behave like remoteAlbum.',
      'buttons': types.map((t) => t.name).toList(),
      'alwaysShown': alwaysShown.map((t) => t.name).toList(),
      // Row i of `masks` is the combination whose digits are the mixed-radix representation of i over `inputs`, the first input being
      // the most significant: `for asset: for isOwner: ... for selectedCount: masks.add(...)`.
      'inputs': [
        {'name': 'asset', 'values': assets.keys.toList()},
        {'name': 'isOwner', 'values': bools},
        {'name': 'isArchived', 'values': bools},
        {'name': 'isInLockedView', 'values': bools},
        {'name': 'isStacked', 'values': bools},
        {'name': 'album', 'values': albums.keys.toList()},
        {'name': 'advancedTroubleshooting', 'values': bools},
        {'name': 'isCasting', 'values': bools},
        {'name': 'timelineOrigin', 'values': origins.map((o) => o.name).toList()},
        {
          'name': 'selectedCount',
          'values': [1, 2],
        },
      ],
      'assets': {
        'remote_only': 'RemoteAsset without a device copy',
        'remote_with_device_copy': 'RemoteAsset with a local id (merged)',
        'device_with_server_copy': 'LocalAsset with a remote id (merged)',
        'device_only': 'LocalAsset without a remote id',
      },
      'masks': masks,
    });
  });
}
