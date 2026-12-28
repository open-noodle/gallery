import { Injectable } from '@nestjs/common';
import { Kysely, Transaction, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { DummyValue, GenerateSql } from 'src/decorators.js';
import { AssetFileType } from 'src/enum.js';
import { NEUTRAL_IMAGE_ADJUST, hasPortrait, type ImageAdjust } from 'src/gallery/dtos/image-adjust.dto.js';
import type { Markup, MarkupMark, MarkupPictures } from 'src/gallery/dtos/markup.dto.js';
import type { RenderedAdjust } from 'src/gallery/utils/image-adjust.js';
import { DB } from 'src/schema/index.js';
import { anyUuid, asUuid } from 'src/utils/database.js';

const jsonb = <T>(value: T) => sql<T>`${JSON.stringify(value)}::text::jsonb`;

/** Everything that makes an asset an edited one. */
const EDITS = ['asset_edit', 'asset_image_adjust', 'asset_markup', 'asset_video_trim'] as const;

const COLUMNS = Object.keys(NEUTRAL_IMAGE_ADJUST) as (keyof ImageAdjust)[];

@Injectable()
export class ImageAdjustRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  @GenerateSql({ params: [DummyValue.UUID] })
  get(assetId: string): Promise<ImageAdjust | undefined> {
    return this.db
      .selectFrom('asset_image_adjust')
      .select(COLUMNS)
      .where('assetId', '=', asUuid(assetId))
      .executeTakeFirst();
  }

  /** Stores the adjustment and marks the asset edited: its adjusted thumbnails are the edited ones. */
  @GenerateSql({ params: [DummyValue.UUID, { ...NEUTRAL_IMAGE_ADJUST, exposure: 10 }] })
  async upsert(assetId: string, adjust: ImageAdjust): Promise<void> {
    await this.db.transaction().execute(async (tx) => {
      await tx
        .insertInto('asset_image_adjust')
        .values({ assetId, ...adjust })
        .onConflict((oc) => oc.column('assetId').doUpdateSet(adjust))
        .execute();
      await tx
        .updateTable('asset')
        .set({ isEdited: true })
        .where('id', '=', asUuid(assetId))
        .where('isEdited', '=', false)
        .execute();
    });
  }

  /**
  What the edit job renders into an image's edited outputs, keeping the image marked edited while it has an adjustment
  or something drawn on it (see `markEdited`). A portrait blur or light comes with the depth map it is drawn by.
  */
  async getForRender(assetId: string): Promise<RenderedAdjust | undefined> {
    const [adjust, markup] = await Promise.all([this.get(assetId), this.getMarkup(assetId)]);
    if (!adjust && !markup) {
      return;
    }
    await this.markEdited(assetId);
    return {
      ...NEUTRAL_IMAGE_ADJUST,
      ...adjust,
      ...(adjust && hasPortrait(adjust) && { depthMap: await this.getDepthMap(assetId) }),
      ...(markup && { markup }),
    };
  }

  /** What is drawn on the photo, with the client's pictures of it. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getMarkup(assetId: string): Promise<Markup | undefined> {
    return this.db
      .selectFrom('asset_markup')
      .select(['marks', 'highlight', 'ink'])
      .where('assetId', '=', asUuid(assetId))
      .executeTakeFirst();
  }

  /** The drawing as an editor changes it, without the pictures of it. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getMarks(assetId: string): Promise<{ marks: MarkupMark[]; pictures: MarkupPictures }> {
    const row = await this.db
      .selectFrom('asset_markup')
      .select(['marks', 'pictures'])
      .where('assetId', '=', asUuid(assetId))
      .executeTakeFirst();
    return { marks: row?.marks ?? [], pictures: row?.pictures ?? {} };
  }

  /** Stores the drawing and marks the asset edited. */
  @GenerateSql({ params: [DummyValue.UUID, { marks: [], highlight: null, ink: DummyValue.BUFFER }, {}] })
  async upsertMarkup(assetId: string, { marks, highlight, ink }: Markup, pictures: MarkupPictures = {}): Promise<void> {
    // As text first: the driver encodes a jsonb parameter itself, and marks encoded twice come back as one string.
    const values = {
      marks: jsonb(marks),
      pictures: Object.keys(pictures).length > 0 ? jsonb(pictures) : null,
      highlight,
      ink,
    };
    await this.db.transaction().execute(async (tx) => {
      await tx
        .insertInto('asset_markup')
        .values({ assetId, ...values })
        .onConflict((oc) => oc.column('assetId').doUpdateSet(values))
        .execute();
      await tx
        .updateTable('asset')
        .set({ isEdited: true })
        .where('id', '=', asUuid(assetId))
        .where('isEdited', '=', false)
        .execute();
    });
  }

  /** Removes the drawing; returns whether there was one. */
  @GenerateSql({ params: [DummyValue.UUID] })
  deleteMarkup(assetId: string): Promise<boolean> {
    return this.deleteFrom('asset_markup', assetId);
  }

  /** The stickers someone uploaded, the newest first. */
  @GenerateSql({ params: [DummyValue.UUID] })
  getStickers(ownerId: string): Promise<{ id: string; createdAt: Date }[]> {
    return this.db
      .selectFrom('user_sticker')
      .select(['id', 'createdAt'])
      .where('ownerId', '=', asUuid(ownerId))
      .orderBy('createdAt', 'desc')
      .orderBy('id')
      .execute();
  }

  /** Those of `ids` that belong to `ownerId`. */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  getStickerPictures(ownerId: string, ids: string[]): Promise<{ id: string; picture: Buffer }[]> {
    return this.db
      .selectFrom('user_sticker')
      .select(['id', 'picture'])
      .where('ownerId', '=', asUuid(ownerId))
      .where('id', '=', anyUuid(ids))
      .execute();
  }

  /** The same picture again is the sticker that is there already, now the newest. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.BUFFER, DummyValue.BUFFER] })
  addSticker(ownerId: string, picture: Buffer, checksum: Buffer): Promise<{ id: string; createdAt: Date }> {
    return this.db
      .insertInto('user_sticker')
      .values({ ownerId, picture, checksum })
      .onConflict((oc) => oc.columns(['ownerId', 'checksum']).doUpdateSet({ createdAt: sql`now()` }))
      .returning(['id', 'createdAt'])
      .executeTakeFirstOrThrow();
  }

  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID] })
  async deleteSticker(ownerId: string, id: string): Promise<void> {
    await this.db
      .deleteFrom('user_sticker')
      .where('ownerId', '=', asUuid(ownerId))
      .where('id', '=', asUuid(id))
      .execute();
  }

  /** The depth map of the photo as it was taken, a PNG. The Spatial Scene map is of the edited photo instead. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getDepthMap(assetId: string): Promise<Buffer | undefined> {
    const row = await this.db
      .selectFrom('asset_image_depth')
      .select('depth')
      .where('assetId', '=', asUuid(assetId))
      .executeTakeFirst();
    return row?.depth;
  }

  /** Keeps the first map: a saved blur must not change when the model does. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.BUFFER] })
  async addDepthMap(assetId: string, depth: Buffer): Promise<void> {
    await this.db
      .insertInto('asset_image_depth')
      .values({ assetId, depth })
      .onConflict((oc) => oc.column('assetId').doNothing())
      .execute();
  }

  /** The preview of the photo without its edits. */
  @GenerateSql({ params: [DummyValue.UUID] })
  async getOriginalPreview(assetId: string): Promise<string | undefined> {
    const row = await this.db
      .selectFrom('asset_file')
      .select('path')
      .where('assetId', '=', asUuid(assetId))
      .where('type', '=', sql.lit(AssetFileType.Preview))
      .where('isEdited', '=', false)
      .executeTakeFirst();
    return row?.path;
  }

  /**
  Sets isEdited back on an adjusted asset. Removing its last crop/rotate/mirror clears the flag through Immich's
  asset_edit_delete trigger, which knows neither the adjustment nor the drawing. Writes nothing when the flag is already set.
  */
  @GenerateSql({ params: [DummyValue.UUID] })
  async markEdited(assetId: string): Promise<void> {
    await this.db
      .updateTable('asset')
      .set({ isEdited: true })
      .where('id', '=', asUuid(assetId))
      .where('isEdited', '=', false)
      .execute();
  }

  /** Removes the adjustment; returns whether there was one. */
  @GenerateSql({ params: [DummyValue.UUID] })
  delete(assetId: string): Promise<boolean> {
    return this.deleteFrom('asset_image_adjust', assetId);
  }

  /**
  The asset stays edited while asset_edit (crop, rotate, mirror), an adjustment, a drawing or a video trim still applies
  to it.
  */
  private deleteFrom(table: 'asset_image_adjust' | 'asset_markup', assetId: string): Promise<boolean> {
    return this.db.transaction().execute(async (tx: Transaction<DB>) => {
      const deleted = await tx
        .deleteFrom(table)
        .where('assetId', '=', asUuid(assetId))
        .returning('assetId')
        .executeTakeFirst();
      if (!deleted) {
        return false;
      }

      await tx
        .updateTable('asset')
        .set({ isEdited: false })
        .where('id', '=', asUuid(assetId))
        .where('isEdited', '=', true)
        .where((eb) =>
          eb.not(
            eb.or(
              EDITS.map((edits) =>
                eb.exists(
                  eb.selectFrom(edits).select(`${edits}.assetId`).whereRef(`${edits}.assetId`, '=', 'asset.id'),
                ),
              ),
            ),
          ),
        )
        .execute();
      return true;
    });
  }
}
