import { Kysely, sql } from 'kysely';
import { beforeAll, describe, expect, it } from 'vitest';
import { DB } from 'src/schema/index.js';
import * as addStickers from 'src/schema/migrations-gallery/1802700000000-AddUserStickers.js';
import * as addMarkup from 'src/schema/migrations-gallery/1802500000000-AddAssetMarkup.js';
import * as addPortrait from 'src/schema/migrations-gallery/1802200000000-AddImageAdjustPortrait.js';
import * as addStraighten from 'src/schema/migrations-gallery/1802150000000-AddImageAdjustStraighten.js';
import * as addLooks from 'src/schema/migrations-gallery/1801800000000-AddImageAdjustLooks.js';
import * as addImageAdjust from 'src/schema/migrations-gallery/1799000000000-AddAssetImageAdjustTable.js';
import { SyncTestContext } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

// Replays the upgrade from a pre-release build of the Adjust tool, which stored the adjustment as an `adjust`
// asset_edit action, and the downgrade, on this file's own database copy.
let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
  // Newest first, as a real downgrade runs them.
  await addStickers.down(db);
  await addMarkup.down(db);
  await addPortrait.down(db);
  await addStraighten.down(db);
  await addLooks.down(db);
});

const assetRows = async (ids: string[]) => {
  const { rows } = await sql<{ id: string; isEdited: boolean; thumbhash: Buffer | null }>`
    SELECT id, "isEdited", thumbhash FROM asset WHERE id = ANY(${ids}::uuid[])
  `.execute(db);
  return Object.fromEntries(rows.map((row) => [row.id, row]));
};

const insertEdit = (assetId: string, action: string, parameters: object, sequence = 0) =>
  db
    .insertInto('asset_edit')
    .values({ assetId, action: action as any, parameters: parameters as any, sequence })
    .execute();

describe('1799000000000-AddAssetImageAdjustTable', () => {
  it('moves pre-release adjust edits into asset_image_adjust and keeps the assets edited', async () => {
    const ctx = new SyncTestContext(db);
    await addImageAdjust.down(db);

    const { user } = await ctx.newUser();
    const { asset: adjustedOnly } = await ctx.newAsset({ ownerId: user.id });
    const { asset: croppedAndAdjusted } = await ctx.newAsset({ ownerId: user.id });
    const { asset: cropped } = await ctx.newAsset({ ownerId: user.id });
    await insertEdit(adjustedOnly.id, 'adjust', { exposure: 20, invert: true });
    await insertEdit(croppedAndAdjusted.id, 'crop', { x: 0, y: 0, width: 10, height: 10 });
    await insertEdit(croppedAndAdjusted.id, 'adjust', { saturation: -50 }, 1);
    await insertEdit(cropped.id, 'crop', { x: 0, y: 0, width: 10, height: 10 });

    await addImageAdjust.up(db);

    const { rows } = await sql<{ assetId: string; exposure: number; contrast: number; saturation: number; invert: boolean }>`
      SELECT * FROM asset_image_adjust
    `.execute(db);
    expect(rows).toEqual(
      expect.arrayContaining([
        { assetId: adjustedOnly.id, exposure: 20, contrast: 0, saturation: 0, invert: true },
        { assetId: croppedAndAdjusted.id, exposure: 0, contrast: 0, saturation: -50, invert: false },
      ]),
    );
    expect(rows).toHaveLength(2);

    const { rows: edits } = await sql<{ assetId: string; action: string }>`
      SELECT "assetId", action FROM asset_edit WHERE "assetId" = ANY(${[adjustedOnly.id, croppedAndAdjusted.id, cropped.id]}::uuid[])
    `.execute(db);
    expect(edits).toEqual(
      expect.arrayContaining([
        { assetId: croppedAndAdjusted.id, action: 'crop' },
        { assetId: cropped.id, action: 'crop' },
      ]),
    );
    expect(edits).toHaveLength(2);

    const after = await assetRows([adjustedOnly.id, croppedAndAdjusted.id, cropped.id]);
    expect(after[adjustedOnly.id].isEdited).toBe(true);
    expect(after[croppedAndAdjusted.id].isEdited).toBe(true);
    expect(after[cropped.id].isEdited).toBe(true);
  });

  it('drops the adjusted files on downgrade so they regenerate without the adjustment', async () => {
    const ctx = new SyncTestContext(db);
    const { user } = await ctx.newUser();
    const { asset: adjustedOnly } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('hash') });
    const { asset: croppedAndAdjusted } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('hash') });
    await insertEdit(croppedAndAdjusted.id, 'crop', { x: 0, y: 0, width: 10, height: 10 });
    await sql`INSERT INTO asset_image_adjust ("assetId", exposure) VALUES (${adjustedOnly.id}, 10), (${croppedAndAdjusted.id}, 10)`.execute(
      db,
    );
    await sql`UPDATE asset SET "isEdited" = true WHERE id = ${adjustedOnly.id}`.execute(db);
    for (const assetId of [adjustedOnly.id, croppedAndAdjusted.id]) {
      await sql`INSERT INTO asset_file ("assetId", type, path, "isEdited") VALUES (${assetId}, 'preview', ${`/edited/${assetId}.jpg`}, true)`.execute(
        db,
      );
    }

    await addImageAdjust.down(db);

    const after = await assetRows([adjustedOnly.id, croppedAndAdjusted.id]);
    expect(after[adjustedOnly.id]).toMatchObject({ isEdited: false, thumbhash: null });
    expect(after[croppedAndAdjusted.id]).toMatchObject({ isEdited: true, thumbhash: null });
    const { rows: files } = await sql`
      SELECT 1 FROM asset_file WHERE "isEdited" AND "assetId" = ANY(${[adjustedOnly.id, croppedAndAdjusted.id]}::uuid[])
    `.execute(db);
    expect(files).toEqual([]);
    const { rows: table } = await sql<{ name: string | null }>`SELECT to_regclass('asset_image_adjust') AS name`.execute(db);
    expect(table[0].name).toBeNull();

    await addImageAdjust.up(db);
  });
});

describe('1801800000000-AddImageAdjustLooks', () => {
  it('keeps the older values through an upgrade and a downgrade, and redraws only what had newer ones', async () => {
    const ctx = new SyncTestContext(db);
    const { user } = await ctx.newUser();
    const newPhoto = async () => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('hash') });
      await sql`UPDATE asset SET "isEdited" = true WHERE id = ${asset.id}`.execute(db);
      await sql`INSERT INTO asset_file ("assetId", type, path, "isEdited") VALUES (${asset.id}, 'preview', ${`/edited/${asset.id}.jpg`}, true)`.execute(
        db,
      );
      return asset.id;
    };
    const [older, both, look] = [await newPhoto(), await newPhoto(), await newPhoto()];
    await sql`INSERT INTO asset_image_adjust ("assetId", exposure) VALUES (${older}, 10), (${both}, 20)`.execute(db);

    await addLooks.up(db);

    const { rows: upgraded } = await sql`SELECT * FROM asset_image_adjust WHERE "assetId" = ${older}`.execute(db);
    expect(upgraded).toEqual([
      expect.objectContaining({ exposure: 10, highlights: 0, shadows: 0, warmth: 0, tint: 0, vibrance: 0, fade: 0 }),
    ]);
    await sql`UPDATE asset_image_adjust SET warmth = 30 WHERE "assetId" = ${both}`.execute(db);
    await sql`INSERT INTO asset_image_adjust ("assetId", fade) VALUES (${look}, 40)`.execute(db);

    await addLooks.down(db);

    const { rows } = await sql<{ assetId: string; exposure: number }>`
      SELECT "assetId", exposure FROM asset_image_adjust WHERE "assetId" = ANY(${[older, both, look]}::uuid[])
    `.execute(db);
    expect(rows).toHaveLength(2);
    expect(rows).toEqual(
      expect.arrayContaining([
        { assetId: older, exposure: 10 },
        { assetId: both, exposure: 20 },
      ]),
    );
    const after = await assetRows([older, both, look]);
    expect(after[older]).toMatchObject({ isEdited: true, thumbhash: Buffer.from('hash') });
    expect(after[both]).toMatchObject({ isEdited: true, thumbhash: null });
    expect(after[look]).toMatchObject({ isEdited: false, thumbhash: null });
    const { rows: files } = await sql<{ assetId: string }>`
      SELECT "assetId" FROM asset_file WHERE "isEdited" AND "assetId" = ANY(${[older, both, look]}::uuid[])
    `.execute(db);
    expect(files).toEqual([{ assetId: older }]);

    await addLooks.up(db);
  });
});

describe('1802150000000-AddImageAdjustStraighten', () => {
  it('drops the angle on a downgrade, keeps the rest, and redraws only what was straightened', async () => {
    await addStraighten.up(db);
    const ctx = new SyncTestContext(db);
    const { user } = await ctx.newUser();
    const newPhoto = async () => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('hash') });
      await sql`UPDATE asset SET "isEdited" = true WHERE id = ${asset.id}`.execute(db);
      await sql`INSERT INTO asset_file ("assetId", type, path, "isEdited") VALUES (${asset.id}, 'preview', ${`/edited/${asset.id}.jpg`}, true)`.execute(
        db,
      );
      return asset.id;
    };
    const [warm, both, turned, cropped] = [await newPhoto(), await newPhoto(), await newPhoto(), await newPhoto()];
    const ids = [warm, both, turned, cropped];
    await sql`INSERT INTO asset_image_adjust ("assetId", warmth, straighten)
      VALUES (${warm}, 10, 0), (${both}, 20, 3.5), (${turned}, 0, -2), (${cropped}, 0, 4)`.execute(db);
    await insertEdit(cropped, 'crop', { x: 0, y: 0, width: 10, height: 10 });

    await addStraighten.down(db);

    const { rows } = await sql<{ assetId: string; warmth: number }>`
      SELECT "assetId", warmth FROM asset_image_adjust WHERE "assetId" = ANY(${ids}::uuid[]) ORDER BY warmth
    `.execute(db);
    expect(rows).toEqual([
      { assetId: warm, warmth: 10 },
      { assetId: both, warmth: 20 },
    ]);
    const after = await assetRows(ids);
    expect(after[warm]).toMatchObject({ isEdited: true, thumbhash: Buffer.from('hash') });
    expect(after[both]).toMatchObject({ isEdited: true, thumbhash: null });
    expect(after[turned]).toMatchObject({ isEdited: false, thumbhash: null });
    expect(after[cropped]).toMatchObject({ isEdited: true, thumbhash: null });
    const { rows: files } = await sql<{ assetId: string }>`
      SELECT "assetId" FROM asset_file WHERE "isEdited" AND "assetId" = ANY(${ids}::uuid[])
    `.execute(db);
    expect(files).toEqual([{ assetId: warm }]);

    await addStraighten.up(db);
  });
});

describe('1802200000000-AddImageAdjustPortrait', () => {
  it('drops blurs and lights on a downgrade, keeps the rest, and redraws only what had one', async () => {
    await addPortrait.up(db);
    const ctx = new SyncTestContext(db);
    const { user } = await ctx.newUser();
    const newPhoto = async () => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('hash') });
      await sql`UPDATE asset SET "isEdited" = true WHERE id = ${asset.id}`.execute(db);
      await sql`INSERT INTO asset_file ("assetId", type, path, "isEdited") VALUES (${asset.id}, 'preview', ${`/edited/${asset.id}.jpg`}, true)`.execute(
        db,
      );
      return asset.id;
    };
    const [warm, both, blurred, cropped, unlit] = [
      await newPhoto(),
      await newPhoto(),
      await newPhoto(),
      await newPhoto(),
      await newPhoto(),
    ];
    const ids = [warm, both, blurred, cropped, unlit];
    await sql`INSERT INTO asset_image_adjust ("assetId", warmth, blur, light, "lightStrength")
      VALUES (${warm}, 10, 0, 'natural', 0), (${both}, 20, 0, 'studio', 60), (${blurred}, 0, 50, 'natural', 0),
             (${cropped}, 0, 50, 'natural', 0), (${unlit}, 30, 0, 'studio', 0)`.execute(db);
    await sql`INSERT INTO asset_image_depth ("assetId", depth) VALUES (${both}, ${Buffer.from('map')})`.execute(db);
    await insertEdit(cropped, 'crop', { x: 0, y: 0, width: 10, height: 10 });

    await addPortrait.down(db);

    const { rows } = await sql<{ assetId: string; warmth: number }>`
      SELECT "assetId", warmth FROM asset_image_adjust WHERE "assetId" = ANY(${ids}::uuid[]) ORDER BY warmth
    `.execute(db);
    expect(rows).toEqual([
      { assetId: warm, warmth: 10 },
      { assetId: both, warmth: 20 },
      { assetId: unlit, warmth: 30 },
    ]);
    const after = await assetRows(ids);
    expect(after[warm]).toMatchObject({ isEdited: true, thumbhash: Buffer.from('hash') });
    expect(after[unlit]).toMatchObject({ isEdited: true, thumbhash: Buffer.from('hash') });
    expect(after[both]).toMatchObject({ isEdited: true, thumbhash: null });
    expect(after[blurred]).toMatchObject({ isEdited: false, thumbhash: null });
    expect(after[cropped]).toMatchObject({ isEdited: true, thumbhash: null });
    const { rows: files } = await sql<{ assetId: string }>`
      SELECT "assetId" FROM asset_file WHERE "isEdited" AND "assetId" = ANY(${ids}::uuid[])
    `.execute(db);
    expect(files.map(({ assetId }) => assetId).toSorted()).toEqual([warm, unlit].toSorted());
    const { rows: table } = await sql<{ name: string | null }>`SELECT to_regclass('asset_image_depth') AS name`.execute(db);
    expect(table[0].name).toBeNull();

    await addPortrait.up(db);
  });
});

describe('1802500000000-AddAssetMarkup', () => {
  it('drops drawings on a downgrade, keeps every other edit, and redraws only what was drawn on', async () => {
    await addMarkup.up(db);
    const ctx = new SyncTestContext(db);
    const { user } = await ctx.newUser();
    const newPhoto = async () => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('hash') });
      await sql`UPDATE asset SET "isEdited" = true WHERE id = ${asset.id}`.execute(db);
      await sql`INSERT INTO asset_file ("assetId", type, path, "isEdited") VALUES (${asset.id}, 'preview', ${`/edited/${asset.id}.jpg`}, true)`.execute(
        db,
      );
      return asset.id;
    };
    const [warm, both, drawn, cropped] = [await newPhoto(), await newPhoto(), await newPhoto(), await newPhoto()];
    const ids = [warm, both, drawn, cropped];
    await sql`INSERT INTO asset_image_adjust ("assetId", warmth) VALUES (${warm}, 10), (${both}, 20)`.execute(db);
    await insertEdit(cropped, 'crop', { x: 0, y: 0, width: 10, height: 10 });
    await sql`INSERT INTO asset_markup ("assetId", marks) VALUES (${both}, '[]'), (${drawn}, '[]'), (${cropped}, '[]')`.execute(db);

    await addMarkup.down(db);

    const after = await assetRows(ids);
    expect(after[warm]).toMatchObject({ isEdited: true, thumbhash: Buffer.from('hash') });
    expect(after[both]).toMatchObject({ isEdited: true, thumbhash: null });
    expect(after[drawn]).toMatchObject({ isEdited: false, thumbhash: null });
    expect(after[cropped]).toMatchObject({ isEdited: true, thumbhash: null });
    const { rows: files } = await sql<{ assetId: string }>`
      SELECT "assetId" FROM asset_file WHERE "isEdited" AND "assetId" = ANY(${ids}::uuid[])
    `.execute(db);
    expect(files).toEqual([{ assetId: warm }]);
    const { rows: table } = await sql<{ name: string | null }>`SELECT to_regclass('asset_markup') AS name`.execute(db);
    expect(table[0].name).toBeNull();

    await addMarkup.up(db);
  });
});

describe('1802700000000-AddUserStickers', () => {
  it('takes lenses and uploaded stickers out of a drawing on a downgrade, and keeps the rest of it', async () => {
    await addMarkup.up(db);
    await addStickers.up(db);
    const ctx = new SyncTestContext(db);
    const { user } = await ctx.newUser();
    const newPhoto = async (kinds: string[]) => {
      const { asset } = await ctx.newAsset({ ownerId: user.id, thumbhash: Buffer.from('hash') });
      await sql`UPDATE asset SET "isEdited" = true WHERE id = ${asset.id}`.execute(db);
      await sql`INSERT INTO asset_file ("assetId", type, path, "isEdited") VALUES (${asset.id}, 'preview', ${`/edited/${asset.id}.jpg`}, true)`.execute(
        db,
      );
      const marks = JSON.stringify(kinds.map((kind) => ({ kind })));
      await sql`INSERT INTO asset_markup ("assetId", marks, pictures) VALUES (${asset.id}, ${marks}::text::jsonb, '{"a": "YQ=="}')`.execute(
        db,
      );
      return asset.id;
    };
    const pen = await newPhoto(['pen', 'text']);
    const mixed = await newPhoto(['text', 'lens', 'pen', 'picture']);
    const lens = await newPhoto(['lens']);
    const warmLens = await newPhoto(['picture', 'lens']);
    await sql`INSERT INTO asset_image_adjust ("assetId", warmth) VALUES (${warmLens}, 10)`.execute(db);
    const ids = [pen, mixed, lens, warmLens];

    await addStickers.down(db);

    const { rows } = await sql<{ assetId: string; marks: { kind: string }[] }>`
      SELECT "assetId", marks FROM asset_markup WHERE "assetId" = ANY(${ids}::uuid[])
    `.execute(db);
    expect(Object.fromEntries(rows.map(({ assetId, marks }) => [assetId, marks.map(({ kind }) => kind)]))).toEqual({
      [pen]: ['pen', 'text'],
      [mixed]: ['text', 'pen'],
    });
    const after = await assetRows(ids);
    expect(after[pen]).toMatchObject({ isEdited: true, thumbhash: Buffer.from('hash') });
    expect(after[mixed]).toMatchObject({ isEdited: true, thumbhash: Buffer.from('hash') });
    expect(after[lens]).toMatchObject({ isEdited: false, thumbhash: null });
    expect(after[warmLens]).toMatchObject({ isEdited: true, thumbhash: null });
    const { rows: files } = await sql<{ assetId: string }>`
      SELECT "assetId" FROM asset_file WHERE "isEdited" AND "assetId" = ANY(${ids}::uuid[])
    `.execute(db);
    expect(files.map(({ assetId }) => assetId).toSorted()).toEqual([pen, mixed].toSorted());
    const { rows: table } = await sql<{ name: string | null }>`SELECT to_regclass('user_sticker') AS name`.execute(db);
    expect(table[0].name).toBeNull();

    await addStickers.up(db);
  });
});
