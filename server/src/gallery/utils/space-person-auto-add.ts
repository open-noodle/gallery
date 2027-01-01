import type { ExpressionBuilder } from 'kysely';
import { AssetStatus, AssetType, AssetVisibility } from 'src/enum.js';
import type { DB } from 'src/schema/index.js';

export const isSpacePersonAutoAddEnabled = (): boolean => process.env.GALLERY_SPACE_PERSON_AUTO_ADD === 'true';

export function eligibleSpacePhoto(eb: ExpressionBuilder<DB, 'asset'>, userId: string) {
  return eb.and([
    eb('asset.ownerId', '=', userId),
    eb('asset.type', '=', AssetType.Image),
    eb('asset.visibility', '=', AssetVisibility.Timeline),
    eb('asset.status', '=', AssetStatus.Active),
    eb('asset.deletedAt', 'is', null),
    eb('asset.isOffline', '=', false),
    eb('asset.isExternal', '=', false),
    eb('asset.libraryId', 'is', null),
    eb('asset.stackId', 'is', null),
    eb.or([
      eb('asset.livePhotoVideoId', 'is', null),
      eb.exists(
        eb
          .selectFrom('asset as motion')
          .select('motion.id')
          .whereRef('motion.id', '=', 'asset.livePhotoVideoId')
          .where('motion.ownerId', '=', userId)
          .where('motion.type', '=', AssetType.Video)
          .where('motion.status', '=', AssetStatus.Active)
          .where('motion.deletedAt', 'is', null)
          .where('motion.isOffline', '=', false)
          .where('motion.libraryId', 'is', null)
          .where('motion.isExternal', '=', false)
          .where('motion.visibility', 'in', [AssetVisibility.Hidden, AssetVisibility.Timeline]),
      ),
    ]),
  ]);
}
