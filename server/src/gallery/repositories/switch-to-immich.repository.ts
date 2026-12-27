import { Injectable } from '@nestjs/common';
import { Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { getRecordedMigrations } from 'src/gallery/utils/database-compatibility.js';
import { DB } from 'src/schema/index.js';

export type GalleryDataCounts = {
  assets: number;
  spaces: number;
  userGroups: number;
  pets: number;
  videoTrims: number;
  imageAdjustments: number;
  privatePhotos: number;
};

@Injectable()
export class SwitchToImmichRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  /**
  Connections to this database that were open before this one. A running server always holds some, for its locks. Call
  it first: later connections of this process's own pool would be newer than the one asking, so they never count.
  */
  async countOtherConnections(): Promise<number> {
    const { rows } = await sql<{ count: number }>`
      SELECT count(*)::int AS "count"
        FROM pg_stat_activity
       WHERE datname = current_database()
         AND backend_type = 'client backend'
         AND backend_start < (SELECT backend_start FROM pg_stat_activity WHERE pid = pg_backend_pid())
    `.execute(this.db);
    return rows[0].count;
  }

  getRecordedMigrations() {
    return getRecordedMigrations(this.db);
  }

  /** Files in S3: their path is an object key, not an absolute path. The same rule as step 0 of the revert script. */
  async countS3Files(): Promise<number> {
    const { rows } = await sql<{ count: number }>`
      SELECT ((SELECT count(*) FROM "asset" WHERE "originalPath" NOT LIKE '/%')
            + (SELECT count(*) FROM "asset_file" WHERE "path" NOT LIKE '/%')
            + (SELECT count(*) FROM "person" WHERE "thumbnailPath" <> '' AND "thumbnailPath" NOT LIKE '/%')
            + (SELECT count(*) FROM "user" WHERE "profileImagePath" <> '' AND "profileImagePath" NOT LIKE '/%'))::int
        AS "count"
    `.execute(this.db);
    return rows[0].count;
  }

  async countGalleryData(): Promise<GalleryDataCounts> {
    const { rows } = await sql<GalleryDataCounts>`
      SELECT (SELECT count(*) FROM "asset" WHERE "deletedAt" IS NULL)::int AS "assets",
             (SELECT count(*) FROM "shared_space")::int AS "spaces",
             (SELECT count(*) FROM "user_group")::int AS "userGroups",
             (SELECT count(*) FROM "person_pet")::int AS "pets",
             (SELECT count(*) FROM "asset_video_trim")::int AS "videoTrims",
             (SELECT count(*) FROM "asset_image_adjust")::int AS "imageAdjustments",
             (SELECT count(*) FROM "asset_private" JOIN "asset" ON "asset"."id" = "asset_private"."assetId"
               WHERE "asset"."visibility" <> 'hidden')::int AS "privatePhotos"
    `.execute(this.db);
    return rows[0];
  }
}
