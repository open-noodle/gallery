import { sql, type Kysely } from 'kysely';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { SharedSpaceRole } from 'src/enum.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import type { DB } from 'src/schema/index.js';
import { down, up } from 'src/schema/migrations-gallery/1800300000000-AddSpacePersonAutoAdd.js';
import { BaseService } from 'src/services/base.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let db: Kysely<DB>;

beforeAll(async () => {
  db = await getKyselyDB();
});

afterAll(async () => {
  await db.destroy();
});

const createRule = async (database: Kysely<DB> = db) => {
  const { ctx } = newMediumService(BaseService, { database, real: [], mock: [LoggingRepository] });
  const { user } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: user.id });
  const { person } = await ctx.newPerson({ ownerId: user.id });
  const key = { spaceId: space.id, userId: user.id };
  const { member } = await ctx.newSharedSpaceMember({ ...key, role: SharedSpaceRole.Editor });
  const { personGroupId } = person;
  const revision = newUuid();
  await database
    .insertInto('space_person_rule')
    .values({
      ...key,
      memberCreateId: member.createId,
      personGroupId,
      revision,
      mode: 'automatic',
      state: 'active',
      enabledAt: new Date(),
    })
    .execute();
  const read = () =>
    database.selectFrom('space_person_rule').selectAll().where('spaceId', '=', space.id).executeTakeFirst();
  return { ctx, key, revision, personGroupId, read };
};

describe('Space person rule lifecycle', () => {
  it('only revokes a rule when the member loses write access and never resumes it on promotion', async () => {
    const { key, revision, read } = await createRule();
    const changeRole = (role: SharedSpaceRole) =>
      db.updateTable('shared_space_member').set({ role }).where('spaceId', '=', key.spaceId).execute();
    await changeRole(SharedSpaceRole.Owner);
    expect(await read()).toMatchObject({ state: 'active', revision });
    await changeRole(SharedSpaceRole.Viewer);
    await changeRole(SharedSpaceRole.Editor);
    expect(await read()).toMatchObject({ state: 'paused', revision: expect.not.stringMatching(revision) });
    await db.deleteFrom('shared_space_member').where('spaceId', '=', key.spaceId).execute();
    expect(await read()).toBeUndefined();
  });

  it.each(['hide', 'delete', 'pet'])('invalidates the selected profile on %s', async (action) => {
    const { personGroupId, revision, read } = await createRule();
    switch (action) {
      case 'hide': {
        await db.updateTable('person').set({ isHidden: true }).where('personGroupId', '=', personGroupId).execute();
        await db.updateTable('person').set({ isHidden: false }).where('personGroupId', '=', personGroupId).execute();
        break;
      }
      case 'delete': {
        await db.deleteFrom('person').where('personGroupId', '=', personGroupId).execute();
        break;
      }
      case 'pet': {
        await db.insertInto('person_pet').values({ personGroupId }).execute();
        break;
      }
    }
    expect(await read()).toMatchObject({
      state: 'needsSelection',
      personGroupId: null,
      revision: expect.not.stringMatching(revision),
    });
  });

  it('restores a paused rule and decisions but never old delivery permissions or departed memberships', async () => {
    const { ctx, key, revision, read, personGroupId } = await createRule();
    const { key: departed } = await createRule();
    const { key: vanished, personGroupId: removed } = await createRule();
    const { asset } = await ctx.newAsset({ ownerId: key.userId });
    const { asset: deleted } = await ctx.newAsset({ ownerId: key.userId });
    const { asset: published } = await ctx.newAsset({ ownerId: key.userId });
    await ctx.newSharedSpaceAsset({ spaceId: key.spaceId, assetId: published.id, addedById: key.userId });
    const event = { ...key, revision, assetId: asset.id, faceId: newUuid(), faceUpdateId: newUuid() };
    await db
      .insertInto('space_person_decision')
      .values([
        { ...key, assetId: asset.id, revision, status: 'rejected' },
        { ...key, assetId: deleted.id, revision, status: 'covered' },
        { ...key, assetId: published.id, revision, status: 'published' },
      ])
      .execute();
    await db
      .insertInto('space_person_outbox')
      .values({ ...event, kind: 'evaluate' })
      .execute();
    await db.transaction().execute(async (trx) => {
      await down(trx);
      await trx.deleteFrom('person').where('personGroupId', '=', removed).execute();
      await trx.deleteFrom('asset').where('id', '=', deleted.id).execute();
      await trx.deleteFrom('shared_space_member').where('spaceId', '=', departed.spaceId).execute();
      await trx
        .insertInto('shared_space_member')
        .values({ ...departed, role: SharedSpaceRole.Editor })
        .execute();
      await up(trx);
      await down(trx);
      await up(trx);
      const archive = await sql<{
        absent: boolean;
      }>`SELECT to_regnamespace('gallery_person_auto_add_archive_v1') IS NULL AS absent`.execute(trx);
      expect(archive.rows[0].absent).toBe(true);
    });
    expect(await read()).toMatchObject({
      personGroupId,
      state: 'paused',
      revision: expect.not.stringMatching(revision),
    });
    expect(
      await db.selectFrom('space_person_rule').select('state').where('spaceId', '=', departed.spaceId).execute(),
    ).toEqual([]);
    expect(
      await db
        .selectFrom('space_person_rule')
        .select(['state', 'personGroupId'])
        .where('spaceId', '=', vanished.spaceId)
        .executeTakeFirst(),
    ).toEqual({ state: 'needsSelection', personGroupId: null });
    expect(await db.selectFrom('space_person_outbox').selectAll().execute()).toEqual([]);
    expect(
      await db
        .selectFrom('space_person_decision')
        .select(['assetId', 'status', 'revision'])
        .where('spaceId', '=', key.spaceId)
        .orderBy('status')
        .execute(),
    ).toEqual([
      { assetId: published.id, status: 'published', revision },
      { assetId: asset.id, status: 'rejected', revision },
    ]);
    expect(
      await db.selectFrom('shared_space_asset').select('assetId').where('spaceId', '=', key.spaceId).execute(),
    ).toEqual([{ assetId: published.id }]);
  });

  it('prevents a downgrade from discarding a committed Space face-matching delivery', async () => {
    const { ctx, key, read, revision } = await createRule();
    const { asset } = await ctx.newAsset({ ownerId: key.userId });
    const { id } = await db
      .insertInto('space_person_outbox')
      .values({ ...key, kind: 'matchSpace', assetId: asset.id, createId: newUuid() })
      .returning('id')
      .executeTakeFirstOrThrow();
    await expect(db.transaction().execute((trx) => down(trx))).rejects.toThrow(
      'Drain pending Space face-matching deliveries',
    );
    expect(await read()).toMatchObject({ state: 'active', revision });
    expect(await db.deleteFrom('space_person_outbox').where('id', '=', id).returning('id').execute()).toEqual([{ id }]);
  });

  it('rolls back an inconsistent archive without losing the live rule', async () => {
    const { read, revision } = await createRule();
    await expect(
      db.transaction().execute(async (trx) => {
        await down(trx);
        await sql`UPDATE gallery_person_auto_add_archive_v1.manifest SET rules = -1`.execute(trx);
        await up(trx);
      }),
    ).rejects.toThrow('Invalid Space person auto-add archive');
    expect(await read()).toMatchObject({ state: 'active', revision });
  });
});

describe.each([true, false])('return to stock Immich with archive=%s', (archive) => {
  it.each([true, false])('removes all auto-add data with convert_spaces=%s', async (convert) => {
    const isolated = await getKyselyDB();
    try {
      const { ctx, key, revision } = await createRule(isolated);
      const { asset } = await ctx.newAsset({ ownerId: key.userId });
      const { asset: privatePhoto } = await ctx.newAsset({ ownerId: key.userId });
      await ctx.newSharedSpaceAsset({ spaceId: key.spaceId, assetId: asset.id, addedById: key.userId });
      await isolated
        .insertInto('space_person_decision')
        .values([
          { ...key, revision, assetId: asset.id, status: 'published' },
          { ...key, revision, assetId: privatePhoto.id, status: 'pending', faceId: newUuid(), faceUpdateId: newUuid() },
        ])
        .execute();
      if (archive) {
        await isolated.transaction().execute((trx) => down(trx));
      }
      const script = readFileSync(join(process.cwd(), '../scripts/revert-to-immich.sql'), 'utf8').replace(
        /^\\set ON_ERROR_STOP on$/m,
        '',
      );
      await isolated.connection().execute(async (connection) => {
        await sql`SET gallery.revert_token = 'i_accept_data_loss'`.execute(connection);
        if (convert) {
          await sql`SET gallery.convert_spaces = 'on'`.execute(connection);
        }
        await sql.raw(script).execute(connection);
      });
      const result = await sql<{ clean: boolean }>`
        SELECT to_regnamespace('gallery_person_auto_add_archive_v1') IS NULL
          AND to_regclass('space_person_rule') IS NULL
          AND to_regclass('space_person_decision') IS NULL
          AND to_regclass('space_person_outbox') IS NULL
          AND NOT EXISTS (SELECT 1 FROM pg_proc WHERE proname LIKE 'space_person_%')
          AND NOT EXISTS (SELECT 1 FROM migration_overrides WHERE name LIKE '%_space_person_%')
          AS clean`.execute(isolated);
      expect(result.rows[0].clean).toBe(true);
      expect(
        await isolated
          .selectFrom('album_asset')
          .select('assetId')
          .where('assetId', 'in', [asset.id, privatePhoto.id])
          .execute(),
      ).toEqual(convert ? [{ assetId: asset.id }] : []);
      expect(await isolated.selectFrom('asset').select('id').where('ownerId', '=', key.userId).execute()).toHaveLength(
        2,
      );
    } finally {
      await isolated.destroy();
    }
  });
});
