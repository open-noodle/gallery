import { Injectable } from '@nestjs/common';
import { Insertable, Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { join } from 'node:path';
import { AssetFileType } from 'src/enum.js';
import { toS3Key } from 'src/gallery/utils/s3-key.js';
import { DB } from 'src/schema/index.js';
import { StorageMigrationLogTable } from 'src/schema/tables/storage-migration-log.table.js';
import { anyUuid, escapeLikePattern } from 'src/utils/database.js';

export type StorageMigrationDirection = 'toS3' | 'toDisk';

export interface StorageMigrationFileCounts {
  originals: number;
  thumbnails: number;
  previews: number;
  fullsize: number;
  sidecars: number;
  encodedVideos: number;
  personThumbnails: number;
  profileImages: number;
}

@Injectable()
export class StorageMigrationRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  // --- Streaming queries ---

  streamOriginals(direction: StorageMigrationDirection, includeExternalLibraries = false) {
    return (
      this.db
        .selectFrom('asset')
        .select(['id', 'originalPath'])
        // an external library's files stay where the library has them unless the admin asked for them; a migration to
        // disk always sees the ones on S3, to put them back
        .$if(direction === 'toS3', (qb) => qb.where('originalPath', 'like', '/%'))
        .$if(direction === 'toS3' && !includeExternalLibraries, (qb) => qb.where('isExternal', '=', false))
        .$if(direction === 'toDisk', (qb) => qb.where('originalPath', 'not like', '/%'))
        .stream()
    );
  }

  streamAssetFiles(direction: StorageMigrationDirection, fileTypes: AssetFileType[], includeExternalLibraries = false) {
    return (
      this.db
        .selectFrom('asset_file')
        .innerJoin('asset', 'asset.id', 'asset_file.assetId')
        .select(['asset_file.id', 'asset_file.assetId', 'asset_file.path', 'asset_file.type'])
        .where('asset_file.type', 'in', fileTypes)
        .$if(direction === 'toS3', (qb) => qb.where('asset_file.path', 'like', '/%'))
        // the sidecar of an external asset sits in the library's folder
        .$if(direction === 'toS3' && !includeExternalLibraries, (qb) =>
          qb.where((eb) =>
            eb.not(eb.and([eb('asset_file.type', '=', AssetFileType.Sidecar), eb('asset.isExternal', '=', true)])),
          ),
        )
        .$if(direction === 'toDisk', (qb) => qb.where('asset_file.path', 'not like', '/%'))
        .stream()
    );
  }

  streamEncodedVideos(direction: StorageMigrationDirection) {
    return this.db
      .selectFrom('asset_file')
      .innerJoin('asset', 'asset.id', 'asset_file.assetId')
      .select(['asset_file.id', 'asset_file.assetId', 'asset_file.path', 'asset_file.type'])
      .where('asset_file.type', '=', AssetFileType.EncodedVideo)
      .$if(direction === 'toS3', (qb) => qb.where('asset_file.path', 'like', '/%'))
      .$if(direction === 'toDisk', (qb) => qb.where('asset_file.path', 'not like', '/%'))
      .stream();
  }

  /** Spatial Scene depth maps (specs/2026-10-29-spatial-scene-design.md): derived from the preview, so they move with it. */
  streamDepthMaps(direction: StorageMigrationDirection) {
    return this.db
      .selectFrom('asset_spatial_scene')
      .select(['assetId', 'path'])
      .$if(direction === 'toS3', (qb) => qb.where('path', 'like', '/%'))
      .$if(direction === 'toDisk', (qb) => qb.where('path', 'not like', '/%'))
      .stream();
  }

  /** Data Saver video copies (specs/2026-11-01-data-saver-video-design.md): they move with the encoded videos. */
  streamDataSaverVideos(direction: StorageMigrationDirection) {
    return this.db
      .selectFrom('asset_data_saver_video')
      .select((eb) => ['assetId', eb.ref('path').$castTo<string>().as('path')])
      .where('path', 'is not', null)
      .$if(direction === 'toS3', (qb) => qb.where('path', 'like', '/%'))
      .$if(direction === 'toDisk', (qb) => qb.where('path', 'not like', '/%'))
      .stream();
  }

  /**
  Best frames of video faces (specs/2026-10-31-video-face-frames-design.md): the source person thumbnails are cut
  from, so they move with them.
  */
  streamVideoFaceFrames(direction: StorageMigrationDirection) {
    return this.db
      .selectFrom('asset_face_video_frame')
      .select(['faceId', 'path'])
      .$if(direction === 'toS3', (qb) => qb.where('path', 'like', '/%'))
      .$if(direction === 'toDisk', (qb) => qb.where('path', 'not like', '/%'))
      .stream();
  }

  streamPersonThumbnails(direction: StorageMigrationDirection) {
    return this.db
      .selectFrom('person')
      .select(['personGroupId', 'thumbnailPath'])
      .where('thumbnailPath', '!=', '')
      .$if(direction === 'toS3', (qb) => qb.where('thumbnailPath', 'like', '/%'))
      .$if(direction === 'toDisk', (qb) => qb.where('thumbnailPath', 'not like', '/%'))
      .stream();
  }

  streamProfileImages(direction: StorageMigrationDirection) {
    return this.db
      .selectFrom('user')
      .select(['id', 'profileImagePath'])
      .where('profileImagePath', '!=', '')
      .$if(direction === 'toS3', (qb) => qb.where('profileImagePath', 'like', '/%'))
      .$if(direction === 'toDisk', (qb) => qb.where('profileImagePath', 'not like', '/%'))
      .stream();
  }

  /**
  Assets created in this period, or since before it if `ids` names them, that have a file on disk which belongs in S3: any
  file of an upload, or a file Gallery made from a library's photo. A library's own files stay with it: its originals,
  their sidecars, and the videos taken out of its motion photos, which have its `libraryId` without being external.
  `photoId` is set for the video of a live photo.

  Without those in the trash, unless `withDeleted` is set. In random order, because the caller stops after some errors in
  a row: files that fail every night must not always come first.
  */
  getUploadsOnDisk({
    since,
    before,
    ids = [],
    withDeleted = false,
  }: {
    since: Date;
    before: Date;
    ids?: string[];
    withDeleted?: boolean;
  }): Promise<{ id: string; photoId: string | null }[]> {
    return this.db
      .selectFrom('asset')
      .select((eb) => [
        'asset.id',
        eb
          .selectFrom('asset as photo')
          .select('photo.id')
          .whereRef('photo.livePhotoVideoId', '=', 'asset.id')
          .limit(1)
          .as('photoId'),
      ])
      .where((eb) => eb.or([eb('asset.createdAt', '>=', since), eb('asset.id', '=', anyUuid(ids))]))
      .where('asset.createdAt', '<', before)
      .$if(!withDeleted, (qb) => qb.where('asset.deletedAt', 'is', null))
      .where((eb) =>
        eb.or([
          eb.and([eb('asset.libraryId', 'is', null), eb('asset.originalPath', 'like', '/%')]),
          eb.exists(
            eb
              .selectFrom('asset_file')
              .select('asset_file.id')
              .whereRef('asset_file.assetId', '=', 'asset.id')
              .where('asset_file.path', 'like', '/%')
              .where((eb) =>
                eb.or([eb('asset.libraryId', 'is', null), eb('asset_file.type', '!=', AssetFileType.Sidecar)]),
              ),
          ),
        ]),
      )
      .orderBy(sql`random()`)
      .execute();
  }

  /**
  Whether any asset, trashed or not, has its original or another file at `path`, on disk or as a key. Neither column has
  an index that helps here, so this is not for every file of a migration.
  */
  async isPathInUse(path: string): Promise<boolean> {
    const { found } = await this.db
      .selectNoFrom((eb) =>
        eb
          .or([
            eb.exists(eb.selectFrom('asset').select('asset.id').where('asset.originalPath', '=', path)),
            eb.exists(eb.selectFrom('asset_file').select('asset_file.id').where('asset_file.path', '=', path)),
          ])
          .as('found'),
      )
      .executeTakeFirstOrThrow();

    return !!found;
  }

  /** whether any asset, trashed or not, has its original stored as an S3 key */
  async hasS3Originals(): Promise<boolean> {
    const row = await this.db
      .selectFrom('asset')
      .select('asset.id')
      .where('asset.originalPath', 'not like', '/%')
      .limit(1)
      .executeTakeFirst();
    return !!row;
  }

  /** whether an asset not owned by ownerId has its original, or a file of its own (a sidecar), under the key prefix */
  async hasOtherOwnerFilesUnderPrefix(prefix: string, ownerId: string): Promise<boolean> {
    // a storage label may contain the LIKE wildcards _ and %, which must match only themselves
    const likePrefix = `${escapeLikePattern(prefix)}%`;
    const pattern = sql<string>`${likePrefix} escape '\\'`;
    const { found } = await this.db
      .selectNoFrom((eb) =>
        eb
          .or([
            eb.exists(
              eb
                .selectFrom('asset')
                .select('asset.id')
                .where('asset.ownerId', '!=', ownerId)
                .where('asset.originalPath', 'like', pattern),
            ),
            eb.exists(
              eb
                .selectFrom('asset_file')
                .innerJoin('asset', 'asset.id', 'asset_file.assetId')
                .select('asset_file.id')
                .where('asset.ownerId', '!=', ownerId)
                .where('asset_file.path', 'like', pattern),
            ),
          ])
          .as('found'),
      )
      .executeTakeFirstOrThrow();

    return !!found;
  }

  // --- Estimate queries ---

  async getOriginalsSizeEstimate(
    direction: StorageMigrationDirection,
    includeExternalLibraries = false,
  ): Promise<number> {
    const result = await this.db
      .selectFrom('asset')
      .innerJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
      .select((eb) => eb.fn.coalesce(eb.fn.sum<number>('asset_exif.fileSizeInByte'), eb.lit(0)).as('totalSize'))
      .$if(direction === 'toS3', (qb) => qb.where('asset.originalPath', 'like', '/%'))
      .$if(direction === 'toS3' && !includeExternalLibraries, (qb) => qb.where('asset.isExternal', '=', false))
      .$if(direction === 'toDisk', (qb) => qb.where('asset.originalPath', 'not like', '/%'))
      .executeTakeFirstOrThrow();

    return result.totalSize;
  }

  async getFileCounts(
    direction: StorageMigrationDirection,
    includeExternalLibraries = false,
  ): Promise<StorageMigrationFileCounts> {
    const pathFilter = direction === 'toS3' ? 'like' : ('not like' as const);
    const pathPattern = '/%';

    const [originals, assetFiles, depthMaps, encodedVideos, personThumbnails, videoFaceFrames, profileImages] =
      await Promise.all([
        this.db
          .selectFrom('asset')
          .select((eb) => eb.fn.countAll<number>().as('count'))
          .where('originalPath', pathFilter, pathPattern)
          .$if(direction === 'toS3' && !includeExternalLibraries, (qb) => qb.where('isExternal', '=', false))
          .executeTakeFirstOrThrow(),

        this.db
          .selectFrom('asset_file')
          .innerJoin('asset', 'asset.id', 'asset_file.assetId')
          .select((eb) => [
            eb.fn.countAll<number>().filterWhere('asset_file.type', '=', AssetFileType.Thumbnail).as('thumbnails'),
            eb.fn.countAll<number>().filterWhere('asset_file.type', '=', AssetFileType.Preview).as('previews'),
            eb.fn.countAll<number>().filterWhere('asset_file.type', '=', AssetFileType.FullSize).as('fullsize'),
            eb.fn
              .countAll<number>()
              .filterWhere((fb) =>
                fb.and([
                  fb('asset_file.type', '=', AssetFileType.Sidecar),
                  // the sidecar of an external asset moves to S3 only with its library
                  ...(direction === 'toS3' && !includeExternalLibraries ? [fb('asset.isExternal', '=', false)] : []),
                ]),
              )
              .as('sidecars'),
          ])
          .where('asset_file.path', pathFilter, pathPattern)
          .executeTakeFirstOrThrow(),

        this.db
          .selectFrom('asset_spatial_scene')
          .select((eb) => eb.fn.countAll<number>().as('count'))
          .where('path', pathFilter, pathPattern)
          .executeTakeFirstOrThrow(),

        this.db
          .selectFrom('asset_file')
          .select((eb) => eb.fn.countAll<number>().as('count'))
          .where('type', '=', AssetFileType.EncodedVideo)
          .where('path', pathFilter, pathPattern)
          .executeTakeFirstOrThrow(),

        this.db
          .selectFrom('person')
          .select((eb) => eb.fn.countAll<number>().as('count'))
          .where('thumbnailPath', '!=', '')
          .where('thumbnailPath', pathFilter, pathPattern)
          .executeTakeFirstOrThrow(),

        this.db
          .selectFrom('asset_face_video_frame')
          .select((eb) => eb.fn.countAll<number>().as('count'))
          .where('path', pathFilter, pathPattern)
          .executeTakeFirstOrThrow(),

        this.db
          .selectFrom('user')
          .select((eb) => eb.fn.countAll<number>().as('count'))
          .where('profileImagePath', '!=', '')
          .where('profileImagePath', pathFilter, pathPattern)
          .executeTakeFirstOrThrow(),
      ]);
    // Data Saver copies move with the encoded videos they sit beside
    const dataSaverVideos = await this.db
      .selectFrom('asset_data_saver_video')
      .select((eb) => eb.fn.countAll<number>().as('count'))
      .where('path', pathFilter, pathPattern)
      .executeTakeFirstOrThrow();

    return {
      originals: originals.count,
      thumbnails: assetFiles.thumbnails,
      // depth maps move with the previews they were made from
      previews: assetFiles.previews + depthMaps.count,
      fullsize: assetFiles.fullsize,
      sidecars: assetFiles.sidecars,
      encodedVideos: encodedVideos.count + dataSaverVideos.count,
      // video face frames move with the person thumbnails cut from them
      personThumbnails: personThumbnails.count + videoFaceFrames.count,
      profileImages: profileImages.count,
    };
  }

  /**
  The library of an external asset, or of the external asset a file belongs to; none for any other entity. `deletedAt`
  is set once the library was deleted: its photos then wait for their own deletion, which leaves their files in place.
  */
  async getExternalLibrary(
    entityType: string,
    entityId: string,
  ): Promise<{ importPaths: string[]; deletedAt: Date | null } | undefined> {
    if (entityType !== 'asset' && entityType !== 'assetFile') {
      return;
    }
    const row = await this.db
      .selectFrom('asset')
      .leftJoin('library', 'library.id', 'asset.libraryId')
      .select(['library.importPaths', 'library.deletedAt'])
      .where('asset.isExternal', '=', true)
      .$if(entityType === 'asset', (qb) => qb.where('asset.id', '=', entityId))
      .$if(entityType === 'assetFile', (qb) =>
        qb.where('asset.id', '=', (eb) =>
          eb.selectFrom('asset_file').select('asset_file.assetId').where('asset_file.id', '=', entityId),
        ),
      )
      .executeTakeFirst();
    return row && { importPaths: row.importPaths ?? [], deletedAt: row.deletedAt };
  }

  /**
  Whether a photo of any external library has `path` (on disk, or its key on S3) as its original or its sidecar. Several
  can: two libraries on one folder, or a RAW and its JPEG with one sidecar. Both lookups go through the index on
  `(libraryId, originalPath)`; `asset_file.path` has none.
  */
  async isLibraryFileInUse(path: string): Promise<boolean> {
    const original = await this.db
      .selectFrom('library')
      .innerJoin('asset', 'asset.libraryId', 'library.id')
      .select('asset.id')
      .where('asset.originalPath', '=', path)
      .limit(1)
      .executeTakeFirst();
    if (original) {
      return true;
    }
    if (!path.toLowerCase().endsWith('.xmp')) {
      return false;
    }

    // A sidecar is `<original>.xmp` or `<original without its extension>.xmp`, so the originals it can belong to start
    // with its own path less `.xmp`. An original may have moved while its sidecar has not, so both forms are looked up.
    const stem = path.slice(0, -'.xmp'.length);
    const stems = stem.startsWith('/') ? [stem, stem.slice(1)] : [stem, `/${stem}`];
    const lastCharacter = String.fromCodePoint(0x10_ff_ff);
    for (const from of stems) {
      const sidecar = await this.db
        .selectFrom('library')
        .innerJoin('asset', 'asset.libraryId', 'library.id')
        .innerJoin('asset_file', 'asset_file.assetId', 'asset.id')
        .select('asset_file.id')
        .where('asset.originalPath', '>=', from)
        .where('asset.originalPath', '<', `${from}${lastCharacter}`)
        .where('asset_file.type', '=', AssetFileType.Sidecar)
        .where('asset_file.path', '=', path)
        .limit(1)
        .executeTakeFirst();
      if (sidecar) {
        return true;
      }
    }
    return false;
  }

  /**
  Whether another uploaded photo or video, trashed or not, has the name `path` (on disk, or its key on S3). `exceptId`
  is the asset or the sidecar whose own name does not count. A sidecar lies beside its original, so its name is also in
  use when that of its original is.

  It goes through the index on `(libraryId, originalPath)`, so unlike isPathInUse it can be asked for every file of a
  migration. But it does not find a sidecar that stayed behind when its original was renamed.
  */
  async isNameInUse(path: string, exceptId: string, mediaLocation: string): Promise<boolean> {
    const uploads = this.db.selectFrom('asset').select('asset.id').where('asset.libraryId', 'is', null).limit(1);
    if (!path.endsWith('.xmp')) {
      const asset = await uploads
        .where('asset.originalPath', '=', path)
        .where('asset.id', '!=', exceptId)
        .executeTakeFirst();
      return !!asset;
    }

    // one of the two may have moved between the disk and S3 while the other has not
    const original = path.slice(0, -'.xmp'.length);
    const key = toS3Key(original, mediaLocation) ?? original;
    const asset = await uploads
      .leftJoin('asset_file', (on) =>
        on
          .onRef('asset_file.assetId', '=', 'asset.id')
          .on('asset_file.type', '=', AssetFileType.Sidecar)
          .on('asset_file.path', '=', path),
      )
      .where('asset.originalPath', 'in', [key, join(mediaLocation, key)])
      .where((eb) => eb.or([eb('asset.originalPath', '=', original), eb('asset_file.id', 'is not', null)]))
      .where('asset.id', 'is distinct from', (eb) =>
        eb.selectFrom('asset_file as own').select('own.assetId').where('own.id', '=', exceptId),
      )
      .executeTakeFirst();
    return !!asset;
  }

  // --- Optimistic update methods ---

  async updateAssetOriginalPath(assetId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('asset')
      .set({ originalPath: newPath })
      .where('id', '=', assetId)
      .where('originalPath', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  async updateAssetEncodedVideoPath(assetId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('asset_file')
      .set({ path: newPath })
      .where('assetId', '=', assetId)
      .where('type', '=', AssetFileType.EncodedVideo)
      .where('path', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  async updateAssetFilePath(fileId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('asset_file')
      .set({ path: newPath })
      .where('id', '=', fileId)
      .where('path', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  async updateDepthMapPath(assetId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('asset_spatial_scene')
      .set({ path: newPath })
      .where('assetId', '=', assetId)
      .where('path', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  async updateDataSaverVideoPath(assetId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('asset_data_saver_video')
      .set({ path: newPath })
      .where('assetId', '=', assetId)
      .where('path', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  async updateVideoFaceFramePath(faceId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('asset_face_video_frame')
      .set({ path: newPath })
      .where('faceId', '=', faceId)
      .where('path', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  async updatePersonThumbnailPath(personId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('person')
      .set({ thumbnailPath: newPath })
      .where('personGroupId', '=', personId)
      .where('thumbnailPath', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  async updateUserProfileImagePath(userId: string, oldPath: string, newPath: string): Promise<boolean> {
    const result = await this.db
      .updateTable('user')
      .set({ profileImagePath: newPath })
      .where('id', '=', userId)
      .where('profileImagePath', '=', oldPath)
      .executeTakeFirst();

    return Number(result.numUpdatedRows) > 0;
  }

  // --- Migration log CRUD ---

  async createLogEntry(entry: Insertable<StorageMigrationLogTable>) {
    return this.db.insertInto('storage_migration_log').values(entry).returningAll().executeTakeFirstOrThrow();
  }

  async getLogEntriesByBatch(batchId: string) {
    return this.db.selectFrom('storage_migration_log').selectAll().where('batchId', '=', batchId).execute();
  }

  async deleteLogEntriesByBatch(batchId: string) {
    return this.db.deleteFrom('storage_migration_log').where('batchId', '=', batchId).execute();
  }
}
