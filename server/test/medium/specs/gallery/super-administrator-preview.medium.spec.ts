import { ForbiddenException, NotFoundException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { randomBytes, randomUUID } from 'node:crypto';
import { AssetFileType, AssetType, AssetVisibility, JobName, SharedSpaceRole, UserStatus } from 'src/enum.js';
import { SuperAdministratorRepository } from 'src/gallery/repositories/super-administrator.repository.js';
import { SuperAdministratorService } from 'src/gallery/services/super-administrator.service.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

const before = '2020-01-02T03:04:05Z';
const correction = '2024-06-07T08:09:10+02:00';
const query = { search: '', page: 0 };
const key = randomBytes(32).toString('base64url');
let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

afterAll(async () => database?.destroy());
afterEach(() => vi.unstubAllEnvs());

const setup = async () => {
  const { ctx, sut } = newMediumService(SuperAdministratorService, {
    database,
    real: [SuperAdministratorRepository],
    mock: [JobRepository, LoggingRepository, StorageRepository],
  });
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockResolvedValue();
  const { user: actor } = await ctx.newUser({ isAdmin: true });
  const { user: owner } = await ctx.newUser({ isAdmin: false });
  const auth = factory.auth({ user: { id: actor.id, isAdmin: true }, session: {} });
  vi.stubEnv('GALLERY_SUPER_ADMIN_PREVIEW_USER_IDS', actor.id);
  vi.stubEnv('GALLERY_SUPER_ADMIN_PREVIEW_KEY', key);
  return { ctx, sut, jobs, actor, owner, auth };
};

const audit = (actorId: string) =>
  database.selectFrom('super_administrator_audit').selectAll().where('actorId', '=', actorId).orderBy('id').execute();

describe('super-administration preview', () => {
  it('requires assignment, operator key, an active account and the original Gallery session for every operation', async () => {
    const { ctx, sut, jobs, actor, owner, auth } = await setup();
    const { user: ordinary } = await ctx.newUser({ isAdmin: true });
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    await ctx.newExif({ assetId: asset.id, dateTimeOriginal: new Date(before) });
    const { token } = await sut.enter(auth, key);
    const ordinaryAuth = factory.auth({ user: { id: ordinary.id, isAdmin: true }, session: {} });
    const anotherLogin = factory.auth({ user: auth.user, session: {} });
    const apiKey = factory.auth({ user: auth.user, apiKey: {} });
    const sharedLink = factory.auth({ user: auth.user, sharedLink: {} });
    const stockClient = { ...auth, stockClient: true as const };
    const normalUser = factory.auth({ user: { id: owner.id, isAdmin: false }, session: {} });

    await expect(sut.status(auth)).resolves.toEqual({ available: true });
    await expect(sut.status(anotherLogin)).resolves.toEqual({ available: true });
    for (const principal of [ordinaryAuth, apiKey, sharedLink, stockClient, normalUser]) {
      await expect(sut.status(principal)).resolves.toEqual({ available: false });
      await expect(sut.enter(principal, key)).rejects.toBeInstanceOf(ForbiddenException);
    }
    await expect(sut.enter(anotherLogin)).rejects.toBeInstanceOf(ForbiddenException);
    await expect(sut.enter(anotherLogin, randomBytes(32).toString('base64url'))).rejects.toBeInstanceOf(
      ForbiddenException,
    );

    const rejectedRequests = async (principal: typeof auth, context?: string) => {
      await expect(sut.list(principal, context, query)).rejects.toBeInstanceOf(ForbiddenException);
      await expect(sut.thumbnail(principal, context, asset.id)).rejects.toBeInstanceOf(ForbiddenException);
      await expect(
        sut.updateDate(principal, context, asset.id, { dateTimeOriginal: correction }),
      ).rejects.toBeInstanceOf(ForbiddenException);
      await expect(sut.exit(principal, context)).rejects.toBeInstanceOf(ForbiddenException);
    };
    for (const principal of [ordinaryAuth, anotherLogin, apiKey, sharedLink, stockClient, normalUser]) {
      await rejectedRequests(principal, token);
    }
    await rejectedRequests(auth);

    await database.updateTable('user').set({ isAdmin: false }).where('id', '=', actor.id).execute();
    await rejectedRequests(auth, token);
    await expect(sut.enter(auth, key)).rejects.toBeInstanceOf(ForbiddenException);
    await database
      .updateTable('user')
      .set({ isAdmin: true, status: UserStatus.Deleted, deletedAt: new Date() })
      .where('id', '=', actor.id)
      .execute();
    await rejectedRequests(auth, token);
    await expect(sut.enter(auth, key)).rejects.toBeInstanceOf(ForbiddenException);

    const records = await audit(actor.id);
    expect(records.map(({ operation }) => operation)).toEqual(['context.enter']);
    expect(jobs.queue).not.toHaveBeenCalled();
    const exif = await database
      .selectFrom('asset_exif')
      .select('dateTimeOriginal')
      .where('assetId', '=', asset.id)
      .executeTakeFirstOrThrow();
    expect(exif.dateTimeOriginal).toEqual(new Date(before));
  });

  it('enumerates discovery, direct thumbnails and date writes by asset state and audits only successful writes', async () => {
    const { ctx, sut, jobs, actor, owner, auth } = await setup();
    const { user: deletedOwner } = await ctx.newUser({ status: UserStatus.Deleted, deletedAt: new Date() });
    const cases = [
      { label: 'timeline', properties: { visibility: AssetVisibility.Timeline }, allowed: true },
      { label: 'archive', properties: { visibility: AssetVisibility.Archive }, allowed: true },
      { label: 'hidden', properties: { visibility: AssetVisibility.Hidden }, allowed: true },
      { label: 'locked', properties: { visibility: AssetVisibility.Locked }, allowed: false },
      { label: 'trash', properties: { deletedAt: new Date() }, allowed: false },
      { label: 'video', properties: { type: AssetType.Video }, allowed: false },
      { label: 'deleted owner', properties: { ownerId: deletedOwner.id }, allowed: false },
    ];
    const { token } = await sut.enter(auth, key);
    const results = [];
    for (const { label, properties, allowed } of cases) {
      const { asset } = await ctx.newAsset({ ownerId: owner.id, originalFileName: `${label}.jpg`, ...properties });
      await ctx.newExif({ assetId: asset.id, dateTimeOriginal: new Date(before) });
      await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Thumbnail, path: `/tmp/${asset.id}.jpg` });
      const { photos } = await sut.list(auth, token, { ...query, search: asset.id });
      const found = photos.some(({ id }) => id === asset.id);
      expect(found).toBe(allowed);
      if (allowed) {
        await expect(sut.thumbnail(auth, token, asset.id)).resolves.toBeDefined();
        await expect(sut.updateDate(auth, token, asset.id, { dateTimeOriginal: correction })).resolves.toEqual({
          sidecarQueued: true,
        });
        expect(jobs.queue).toHaveBeenCalledWith({ name: JobName.SidecarWrite, data: { id: asset.id } });
      } else {
        await expect(sut.thumbnail(auth, token, asset.id)).rejects.toBeInstanceOf(NotFoundException);
        await expect(sut.updateDate(auth, token, asset.id, { dateTimeOriginal: correction })).rejects.toBeInstanceOf(
          NotFoundException,
        );
        expect(jobs.queue).not.toHaveBeenCalledWith({ name: JobName.SidecarWrite, data: { id: asset.id } });
      }
      const stored = await database
        .selectFrom('asset')
        .innerJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
        .select(['asset.ownerId', 'asset_exif.dateTimeOriginal', 'asset.fileCreatedAt', 'asset.localDateTime'])
        .where('asset.id', '=', asset.id)
        .executeTakeFirstOrThrow();
      expect(stored.ownerId).toBe(asset.ownerId);
      expect(stored.dateTimeOriginal).toEqual(new Date(allowed ? correction : before));
      if (allowed) {
        expect(stored.fileCreatedAt).toEqual(new Date(correction));
        expect(stored.localDateTime).toEqual(new Date('2024-06-07T08:09:10Z'));
        expect(await audit(actor.id)).toContainEqual(
          expect.objectContaining({
            actorId: actor.id,
            ownerId: owner.id,
            assetId: asset.id,
            operation: 'asset.date.update',
          }),
        );
      } else {
        expect(await audit(actor.id)).not.toContainEqual(expect.objectContaining({ assetId: asset.id }));
      }
      results.push(`${label}: ${allowed ? 'read, thumbnail, edit' : 'denied'}`);
    }
    expect(results.join('\n')).toMatchInlineSnapshot(`
      "timeline: read, thumbnail, edit
      archive: read, thumbnail, edit
      hidden: read, thumbnail, edit
      locked: denied
      trash: denied
      video: denied
      deleted owner: denied"
    `);
    await expect(sut.updateDate(auth, token, randomUUID(), { dateTimeOriginal: correction })).rejects.toBeInstanceOf(
      NotFoundException,
    );
    expect(jobs.queue).toHaveBeenCalledTimes(3);
  });

  it('requires both operator settings for every Space role and for an administrator outside the Space', async () => {
    const outcomes: string[] = [];
    for (const role of [...Object.values(SharedSpaceRole), undefined]) {
      const { ctx, sut, jobs, actor, owner, auth } = await setup();
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
      if (role) {
        await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role });
      }
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, dateTimeOriginal: new Date(before) });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
      await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Thumbnail, path: `/tmp/${asset.id}.jpg` });

      // The photo is reachable in the preview with both settings and an active context, for every
      // Space role. Removing either setting revokes access even if the browser still has its token.
      const { token } = await sut.enter(auth, key);
      for (const setting of ['assignment', 'key'] as const) {
        const name =
          setting === 'assignment' ? 'GALLERY_SUPER_ADMIN_PREVIEW_USER_IDS' : 'GALLERY_SUPER_ADMIN_PREVIEW_KEY';
        vi.stubEnv(name, undefined);
        const status = await sut.status(auth);
        expect(status.available).toBe(false);
        await expect(sut.enter(auth, key)).rejects.toBeInstanceOf(ForbiddenException);
        await expect(sut.list(auth, token, { ...query, search: asset.id })).rejects.toBeInstanceOf(ForbiddenException);
        await expect(sut.thumbnail(auth, token, asset.id)).rejects.toBeInstanceOf(ForbiddenException);
        await expect(sut.updateDate(auth, token, asset.id, { dateTimeOriginal: correction })).rejects.toBeInstanceOf(
          ForbiddenException,
        );
        await expect(sut.exit(auth, token)).rejects.toBeInstanceOf(ForbiddenException);
        outcomes.push(`${role ?? 'non-member'} / ${setting} absent: ${status.available ? 'available' : 'denied'}`);
        vi.stubEnv(name, setting === 'assignment' ? actor.id : key);
      }

      const readDate = () =>
        database
          .selectFrom('asset_exif')
          .select('dateTimeOriginal')
          .where('assetId', '=', asset.id)
          .executeTakeFirstOrThrow();
      expect(await readDate()).toEqual({ dateTimeOriginal: new Date(before) });
      expect(await audit(actor.id)).toEqual([expect.objectContaining({ operation: 'context.enter' })]);
      expect(jobs.queue).not.toHaveBeenCalled();

      const status = await sut.status(auth);
      expect(status.available).toBe(true);
      await expect(sut.list(auth, token, { ...query, search: asset.id })).resolves.toMatchObject({
        photos: [expect.objectContaining({ id: asset.id, ownerId: owner.id })],
      });
      await expect(sut.thumbnail(auth, token, asset.id)).resolves.toBeDefined();
      await expect(sut.updateDate(auth, token, asset.id, { dateTimeOriginal: correction })).resolves.toEqual({
        sidecarQueued: true,
      });
      expect(await readDate()).toEqual({ dateTimeOriginal: new Date(correction) });
      await sut.exit(auth, token);
      outcomes.push(`${role ?? 'non-member'} / both configured: ${status.available ? 'available' : 'denied'}`);
    }
    expect(outcomes.toSorted()).toMatchInlineSnapshot(`
      [
        "editor / assignment absent: denied",
        "editor / both configured: available",
        "editor / key absent: denied",
        "non-member / assignment absent: denied",
        "non-member / both configured: available",
        "non-member / key absent: denied",
        "owner / assignment absent: denied",
        "owner / both configured: available",
        "owner / key absent: denied",
        "viewer / assignment absent: denied",
        "viewer / both configured: available",
        "viewer / key absent: denied",
      ]
    `);
  });

  it('revokes contexts on replacement, expiry, key rotation, operator revocation and exit', async () => {
    const { sut, actor, auth } = await setup();
    const old = await sut.enter(auth, key);
    const { token } = await sut.enter(auth, key);
    await expect(sut.list(auth, old.token, query)).rejects.toBeInstanceOf(ForbiddenException);
    vi.stubEnv('GALLERY_SUPER_ADMIN_PREVIEW_USER_IDS', '');
    await expect(sut.list(auth, token, query)).rejects.toBeInstanceOf(ForbiddenException);
    vi.stubEnv('GALLERY_SUPER_ADMIN_PREVIEW_USER_IDS', actor.id);
    vi.stubEnv('GALLERY_SUPER_ADMIN_PREVIEW_KEY', randomBytes(32).toString('base64url'));
    await expect(sut.list(auth, token, query)).rejects.toBeInstanceOf(ForbiddenException);
    vi.stubEnv('GALLERY_SUPER_ADMIN_PREVIEW_KEY', key);
    await database
      .updateTable('super_administrator_context')
      .set({ expiresAt: new Date(0) })
      .where('actorId', '=', actor.id)
      .execute();
    await expect(sut.list(auth, token, query)).rejects.toBeInstanceOf(ForbiddenException);
    const latest = await sut.enter(auth, key);
    await sut.exit(auth, latest.token);
    await expect(sut.list(auth, latest.token, query)).rejects.toBeInstanceOf(ForbiddenException);
    const records = await audit(actor.id);
    expect(records.map(({ operation }) => operation).sort()).toEqual([
      'context.enter',
      'context.enter',
      'context.enter',
      'context.exit',
    ]);
  });
});
