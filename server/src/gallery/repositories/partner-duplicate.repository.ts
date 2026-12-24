import { Injectable } from '@nestjs/common';
import { Kysely } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetStatus, AssetType, AssetVisibility } from 'src/enum.js';
import { DB } from 'src/schema/index.js';
import { asUuid } from 'src/utils/database.js';

@Injectable()
export class PartnerDuplicateRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /**
  The assets among `checksums` that a partner shares into this user's timeline. Never a partner's archived, locked,
  hidden or trashed asset, nor the video of a Live Photo: an upload linking to that video would be refused.
  */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.BUFFER]] })
  getByChecksums(userId: string, checksums: Buffer[]) {
    if (checksums.length === 0) {
      return Promise.resolve([]);
    }

    return this.db
      .selectFrom('asset')
      .innerJoin('partner', (join) =>
        join
          .onRef('partner.sharedById', '=', 'asset.ownerId')
          .on('partner.sharedWithId', '=', asUuid(userId))
          .on('partner.inTimeline', '=', true),
      )
      .innerJoin('user', (join) => join.onRef('user.id', '=', 'partner.sharedById').on('user.deletedAt', 'is', null))
      .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .select(['asset.id', 'asset.checksum'])
      .where('asset.checksum', 'in', checksums)
      .where('asset.visibility', '=', AssetVisibility.Timeline)
      .where('asset.status', '=', AssetStatus.Active)
      .where('asset.deletedAt', 'is', null)
      .where((eb) => eb.or([eb('asset.type', '!=', AssetType.Video), eb('asset_exif.livePhotoCID', 'is', null)]))
      .orderBy('asset.createdAt')
      .orderBy('asset.id')
      .execute();
  }
}
