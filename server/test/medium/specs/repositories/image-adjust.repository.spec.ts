import { Kysely } from 'kysely';
import { beforeAll, describe, expect, it } from 'vitest';
import { AssetEditAction } from 'src/dtos/editing.dto.js';
import { AssetFileType } from 'src/enum.js';
import { NEUTRAL_IMAGE_ADJUST } from 'src/gallery/dtos/image-adjust.dto.js';
import { ImageAdjustRepository } from 'src/gallery/repositories/image-adjust.repository.js';
import { straightenItem } from 'src/gallery/utils/straighten.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const adjust = { ...NEUTRAL_IMAGE_ADJUST, exposure: 20, contrast: -10, invert: true, shadows: 30, vignette: -5 };

const setup = async () => {
  const { ctx } = newMediumService(BaseService, { database: defaultDatabase, real: [], mock: [LoggingRepository] });
  const { user } = await ctx.newUser();
  const { asset } = await ctx.newAsset({ ownerId: user.id });
  return { ctx, asset, sut: ctx.get(ImageAdjustRepository) };
};

const isEdited = async (id: string) => {
  const asset = await defaultDatabase
    .selectFrom('asset')
    .select('isEdited')
    .where('id', '=', id)
    .executeTakeFirstOrThrow();
  return asset.isEdited;
};

const addCrop = (assetId: string) =>
  defaultDatabase
    .insertInto('asset_edit')
    .values({ assetId, action: 'crop' as any, parameters: { x: 0, y: 0, width: 10, height: 10 } as any, sequence: 0 })
    .execute();

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const readEdits = async (ctx: Awaited<ReturnType<typeof setup>>['ctx'], id: string) => {
  const asset = await ctx.get(AssetRepository).getById(id, { edits: true });
  return asset?.edits;
};

describe(ImageAdjustRepository.name, () => {
  it('stores the adjustment and marks the asset edited, without writing asset_edit', async () => {
    const { asset, sut } = await setup();

    await sut.upsert(asset.id, adjust);

    await expect(sut.get(asset.id)).resolves.toEqual(adjust);
    await expect(isEdited(asset.id)).resolves.toBe(true);
    const edits = await defaultDatabase.selectFrom('asset_edit').where('assetId', '=', asset.id).selectAll().execute();
    expect(edits).toEqual([]);
  });

  it('replaces an earlier adjustment', async () => {
    const { asset, sut } = await setup();
    await sut.upsert(asset.id, adjust);

    const later = { ...NEUTRAL_IMAGE_ADJUST, saturation: -100, warmth: 12 };
    await sut.upsert(asset.id, later);

    await expect(sut.get(asset.id)).resolves.toEqual(later);
  });

  it('clears isEdited when the adjustment was the only edit', async () => {
    const { asset, sut } = await setup();
    await sut.upsert(asset.id, adjust);

    await expect(sut.delete(asset.id)).resolves.toBe(true);

    await expect(sut.get(asset.id)).resolves.toBeUndefined();
    await expect(isEdited(asset.id)).resolves.toBe(false);
    await expect(sut.delete(asset.id)).resolves.toBe(false);
  });

  it('keeps isEdited when a crop still applies', async () => {
    const { asset, sut } = await setup();
    await addCrop(asset.id);
    await sut.upsert(asset.id, adjust);

    await sut.delete(asset.id);

    await expect(isEdited(asset.id)).resolves.toBe(true);
  });

  it('sets isEdited back after Immich clears it with the last crop', async () => {
    const { asset, sut } = await setup();
    await addCrop(asset.id);
    await sut.upsert(asset.id, adjust);
    // asset_edit_delete clears the flag: it does not know about the adjustment.
    await defaultDatabase.deleteFrom('asset_edit').where('assetId', '=', asset.id).execute();
    await expect(isEdited(asset.id)).resolves.toBe(false);

    await sut.markEdited(asset.id);

    await expect(isEdited(asset.id)).resolves.toBe(true);
  });

  it('reads the adjustment for rendering and marks the asset edited again', async () => {
    const { asset, sut } = await setup();
    await addCrop(asset.id);
    await sut.upsert(asset.id, adjust);
    await defaultDatabase.deleteFrom('asset_edit').where('assetId', '=', asset.id).execute();

    await expect(sut.getForRender(asset.id)).resolves.toEqual(adjust);

    await expect(isEdited(asset.id)).resolves.toBe(true);
  });

  it('leaves an unadjusted asset alone when reading for rendering', async () => {
    const { asset, sut } = await setup();

    await expect(sut.getForRender(asset.id)).resolves.toBeUndefined();

    await expect(isEdited(asset.id)).resolves.toBe(false);
  });

  it('cascades with the asset', async () => {
    const { ctx, asset, sut } = await setup();
    await sut.upsert(asset.id, adjust);
    await sut.addDepthMap(asset.id, Buffer.from('map'));

    await ctx.database.deleteFrom('asset').where('id', '=', asset.id).execute();

    await expect(sut.get(asset.id)).resolves.toBeUndefined();
    await expect(sut.getDepthMap(asset.id)).resolves.toBeUndefined();
  });

  describe('a drawing', () => {
    const markup = {
      marks: [
        { kind: 'text' as const, color: '#ff0000', width: 70, opacity: 100, points: [0.5, 0.5], text: 'It\'s "us"' },
      ],
      highlight: null,
      ink: Buffer.from('a picture'),
    };

    it('is stored beside the adjustment, replaced and rendered with it', async () => {
      const { asset, sut } = await setup();
      await expect(sut.getMarks(asset.id)).resolves.toEqual({ marks: [], pictures: {} });

      await sut.upsertMarkup(asset.id, { ...markup, highlight: Buffer.from('another'), marks: [] });
      await sut.upsertMarkup(asset.id, markup);

      await expect(sut.getMarks(asset.id)).resolves.toEqual({ marks: markup.marks, pictures: {} });
      await expect(isEdited(asset.id)).resolves.toBe(true);
      await expect(sut.get(asset.id)).resolves.toBeUndefined();
      await expect(sut.getForRender(asset.id)).resolves.toEqual({ ...NEUTRAL_IMAGE_ADJUST, markup });

      await sut.upsert(asset.id, adjust);
      await expect(sut.getForRender(asset.id)).resolves.toEqual({ ...adjust, markup });
    });

    it('keeps the photo edited until the last edit of any kind is gone', async () => {
      const { asset, sut } = await setup();
      await sut.upsert(asset.id, adjust);
      await sut.upsertMarkup(asset.id, markup);

      await expect(sut.delete(asset.id)).resolves.toBe(true);
      await expect(isEdited(asset.id)).resolves.toBe(true);

      await sut.upsert(asset.id, adjust);
      await expect(sut.deleteMarkup(asset.id)).resolves.toBe(true);
      await expect(isEdited(asset.id)).resolves.toBe(true);

      await sut.delete(asset.id);
      await expect(isEdited(asset.id)).resolves.toBe(false);
      await expect(sut.deleteMarkup(asset.id)).resolves.toBe(false);
    });

    it('marks the photo edited again after its last crop is removed', async () => {
      const { asset, sut } = await setup();
      await addCrop(asset.id);
      await sut.upsertMarkup(asset.id, markup);
      await defaultDatabase.deleteFrom('asset_edit').where('assetId', '=', asset.id).execute();
      await expect(isEdited(asset.id)).resolves.toBe(false);

      await sut.getForRender(asset.id);

      await expect(isEdited(asset.id)).resolves.toBe(true);
    });

    it('keeps the uploaded stickers that are on the photo, until they are taken off', async () => {
      const { asset, sut } = await setup();

      await sut.upsertMarkup(asset.id, markup, { one: 'b25l' });
      await expect(sut.getMarks(asset.id)).resolves.toEqual({ marks: markup.marks, pictures: { one: 'b25l' } });

      await sut.upsertMarkup(asset.id, markup, {});
      await expect(sut.getMarks(asset.id)).resolves.toEqual({ marks: markup.marks, pictures: {} });
    });

    it('goes with the asset', async () => {
      const { ctx, asset, sut } = await setup();
      await sut.upsertMarkup(asset.id, markup);

      await ctx.database.deleteFrom('asset').where('id', '=', asset.id).execute();

      await expect(sut.getMarkup(asset.id)).resolves.toBeUndefined();
    });
  });

  describe('a portrait', () => {
    const portrait = {
      ...NEUTRAL_IMAGE_ADJUST,
      blur: 62,
      backdrop: -20,
      focus: 81,
      light: 'stageMono' as const,
      lightStrength: 70,
      lightX: 0.42,
      lightY: 0.3,
      lightSize: 0.2,
    };

    it('comes with its depth map for rendering, and another adjustment without', async () => {
      const { asset, sut } = await setup();
      await sut.upsert(asset.id, portrait);
      await sut.addDepthMap(asset.id, Buffer.from('map'));

      await expect(sut.get(asset.id)).resolves.toEqual(portrait);
      await expect(sut.getForRender(asset.id)).resolves.toEqual({ ...portrait, depthMap: Buffer.from('map') });

      await sut.upsert(asset.id, adjust);
      await expect(sut.getForRender(asset.id)).resolves.toEqual(adjust);
    });

    it('keeps the first depth map, also after the adjustment is removed', async () => {
      const { asset, sut } = await setup();
      await expect(sut.getDepthMap(asset.id)).resolves.toBeUndefined();
      await sut.upsert(asset.id, portrait);

      await sut.addDepthMap(asset.id, Buffer.from('first'));
      await sut.addDepthMap(asset.id, Buffer.from('second'));
      await sut.delete(asset.id);

      await expect(sut.getDepthMap(asset.id)).resolves.toEqual(Buffer.from('first'));
    });

    it('is measured on the preview without the edits', async () => {
      const { ctx, asset, sut } = await setup();
      await expect(sut.getOriginalPreview(asset.id)).resolves.toBeUndefined();
      const file = { assetId: asset.id, type: AssetFileType.Preview };
      await ctx.newAssetFile({ ...file, path: '/edited.jpeg', isEdited: true });
      await expect(sut.getOriginalPreview(asset.id)).resolves.toBeUndefined();
      await ctx.newAssetFile({ ...file, path: '/preview.jpeg', isEdited: false });

      await expect(sut.getOriginalPreview(asset.id)).resolves.toBe('/preview.jpeg');
    });
  });

  describe('straightening', () => {
    const straightened = { ...NEUTRAL_IMAGE_ADJUST, straighten: -3.5 };
    const crop = { action: AssetEditAction.Crop, parameters: { x: 1, y: 2, width: 30, height: 40 } } as const;
    const rotate = { action: AssetEditAction.Rotate, parameters: { angle: 90 } } as const;

    it('comes before the edits in their order, for what the server draws and measures', async () => {
      const { ctx, asset, sut } = await setup();
      await ctx.get(AssetEditRepository).replaceAll(asset.id, [crop, rotate]);
      await expect(readEdits(ctx, asset.id)).resolves.toEqual([crop, rotate]);

      await sut.upsert(asset.id, straightened);
      await expect(readEdits(ctx, asset.id)).resolves.toEqual([straightenItem(-3.5), crop, rotate]);

      await sut.delete(asset.id);
      await expect(readEdits(ctx, asset.id)).resolves.toEqual([crop, rotate]);
    });

    it('stands alone on a photo with no other edit, and an adjustment without it adds nothing', async () => {
      const { ctx, asset, sut } = await setup();
      await sut.upsert(asset.id, adjust);
      await expect(readEdits(ctx, asset.id)).resolves.toEqual([]);

      await sut.upsert(asset.id, { ...adjust, straighten: 45 });
      await expect(readEdits(ctx, asset.id)).resolves.toEqual([straightenItem(45)]);
    });

    it('never reaches what clients are told about the edits', async () => {
      const { ctx, asset, sut } = await setup();
      await ctx.get(AssetEditRepository).replaceAll(asset.id, [crop]);
      await sut.upsert(asset.id, straightened);

      const edits = await ctx.get(AssetEditRepository).getAll(asset.id);
      expect(edits).toEqual([expect.objectContaining(crop)]);
      expect(edits).toHaveLength(1);
    });
  });
});
