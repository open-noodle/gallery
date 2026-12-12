import { BadRequestException, ForbiddenException, HttpException, NotFoundException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { randomBytes, randomUUID } from 'node:crypto';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { UserAdminUpdateDto } from 'src/dtos/user.dto.js';
import { AssetFileType, AssetType, AssetVisibility, JobName, SharedSpaceRole, UserStatus } from 'src/enum.js';
import { SuperAdministratorRepository } from 'src/gallery/repositories/super-administrator.repository.js';
import { SuperAdministratorService } from 'src/gallery/services/super-administrator.service.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { UserAdminService } from 'src/services/user-admin.service.js';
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
    real: [SuperAdministratorRepository, UserRepository],
    mock: [JobRepository, LoggingRepository, StorageRepository],
  });
  const repository = ctx.get(SuperAdministratorRepository);
  const jobs = ctx.getMock(JobRepository);
  jobs.queue.mockResolvedValue();
  const { user: actor } = await ctx.newUser({ isAdmin: true });
  const { user: owner } = await ctx.newUser({ isAdmin: false });
  await repository.grantFromOperator(actor.id);
  const auth = factory.auth({ user: { id: actor.id, isAdmin: true }, session: {} });
  vi.stubEnv('GALLERY_SUPER_ADMIN_KEY', key);
  return { ctx, sut, repository, jobs, actor, owner, auth };
};

const audit = (actorId: string) =>
  // Each operation commits in its own transaction, so createdAt (the transaction start) orders them.
  database
    .selectFrom('super_administrator_audit')
    .selectAll()
    .where('actorId', '=', actorId)
    .orderBy('createdAt')
    .execute();

const holders = async () => {
  const rows = await database.selectFrom('super_administrator').select('userId').execute();
  return rows.map(({ userId }) => userId).toSorted();
};

const readDate = async (assetId: string) => {
  const exif = await database
    .selectFrom('asset_exif')
    .select('dateTimeOriginal')
    .where('assetId', '=', assetId)
    .executeTakeFirstOrThrow();
  return exif.dateTimeOriginal;
};

const operations = (actorId: string) => audit(actorId).then((rows) => rows.map(({ operation }) => operation));

const asUser = (id: string, isAdmin: boolean) => factory.auth({ user: { id, isAdmin }, session: {} });

describe('super-administration role and context', () => {
  // Truth table, written independently of the service: the operations each requester completes when it presents the
  // context the role holder opened in its original login. `enter` uses the requester's own login and the operator key.
  const requests = ['status', 'list', 'thumbnail', 'date', 'roles', 'grant', 'revoke', 'exit', 'enter'] as const;
  type Operation = (typeof requests)[number];
  const all = [...requests];
  const truth: Record<string, Operation[]> = {
    'holder / original login / space owner': all,
    'holder / original login / space editor': all,
    'holder / original login / space viewer': all,
    'holder / original login / non-member': all,
    'holder / second login': ['status', 'enter'],
    'holder / operator key unset': [],
    'holder / operator key rotated': ['status'],
    'holder / api key': [],
    'holder / shared link': [],
    'holder / stock client': [],
    'revoked holder': [],
    'demoted holder': [],
    'deleted holder': [],
    'ordinary administrator / space owner': [],
    'ordinary administrator / space editor': [],
    'ordinary administrator / space viewer': [],
    'ordinary administrator / non-member': [],
    'normal user with a stale assignment': [],
    'normal user': [],
  };

  it('grants every operation only to an active holder with the operator key in the login that entered', async () => {
    const grid: string[] = [];
    for (const [requester, allowedOperations] of Object.entries(truth)) {
      const { ctx, sut, repository, jobs, actor, owner, auth } = await setup();
      const { user: otherHolder } = await ctx.newUser({ isAdmin: true });
      const { user: candidate } = await ctx.newUser({ isAdmin: true });
      const { user: ordinary } = await ctx.newUser({ isAdmin: true });
      await repository.grantFromOperator(otherHolder.id);
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newExif({ assetId: asset.id, dateTimeOriginal: new Date(before) });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });
      await ctx.newAssetFile({ assetId: asset.id, type: AssetFileType.Thumbnail, path: `/tmp/${asset.id}.jpg` });
      const { token } = await sut.enter(auth, key);

      const spaceRole = requester.match(/space (owner|editor|viewer)$/)?.[1] as SharedSpaceRole | undefined;
      const member = requester.startsWith('ordinary') ? ordinary.id : actor.id;
      if (spaceRole) {
        await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member, role: spaceRole });
      }

      let principal: AuthDto = auth;
      switch (requester) {
        case 'holder / second login': {
          principal = factory.auth({ user: auth.user, session: {} });
          break;
        }
        case 'holder / operator key unset': {
          vi.stubEnv('GALLERY_SUPER_ADMIN_KEY', undefined);
          break;
        }
        case 'holder / operator key rotated': {
          vi.stubEnv('GALLERY_SUPER_ADMIN_KEY', randomBytes(32).toString('base64url'));
          break;
        }
        case 'holder / api key': {
          principal = factory.auth({ user: auth.user, apiKey: {} });
          break;
        }
        case 'holder / shared link': {
          principal = factory.auth({ user: auth.user, sharedLink: {} });
          break;
        }
        case 'holder / stock client': {
          principal = { ...auth, stockClient: true };
          break;
        }
        case 'revoked holder': {
          await repository.revokeFromOperator(actor.id);
          break;
        }
        case 'demoted holder': {
          await database.updateTable('user').set({ isAdmin: false }).where('id', '=', actor.id).execute();
          principal = { ...auth, user: { ...auth.user, isAdmin: false } };
          break;
        }
        case 'deleted holder': {
          await database
            .updateTable('user')
            .set({ status: UserStatus.Deleted, deletedAt: new Date() })
            .where('id', '=', actor.id)
            .execute();
          break;
        }
        case 'normal user with a stale assignment': {
          await database.insertInto('super_administrator').values({ userId: owner.id, grantedById: null }).execute();
          principal = asUser(owner.id, false);
          break;
        }
        case 'normal user': {
          principal = asUser(owner.id, false);
          break;
        }
        default: {
          if (requester.startsWith('ordinary administrator')) {
            principal = asUser(ordinary.id, true);
          }
        }
      }
      const auditBefore = await operations(actor.id);
      const holdersBefore = await holders();

      const attempt = async (operation: Operation): Promise<boolean> => {
        const run = {
          status: async () => {
            const status = await sut.status(principal);
            return status.available;
          },
          list: async () => !!(await sut.list(principal, token, { ...query, search: asset.id })),
          thumbnail: async () => !!(await sut.thumbnail(principal, token, asset.id)),
          date: async () => !!(await sut.updateDate(principal, token, asset.id, { dateTimeOriginal: correction })),
          roles: async () => !!(await sut.listRoles(principal, token)),
          grant: async () => {
            const result = await sut.grant(principal, token, candidate.id);
            return result.changed;
          },
          revoke: async () => {
            const result = await sut.revoke(principal, token, otherHolder.id);
            return result.changed;
          },
          exit: async () => {
            await sut.exit(principal, token);
            return true;
          },
          enter: async () => !!(await sut.enter(principal, key)),
        }[operation];
        try {
          return await run();
        } catch (error) {
          expect(error).toBeInstanceOf(ForbiddenException);
          return false;
        }
      };

      const outcome: Operation[] = [];
      for (const operation of requests) {
        if (await attempt(operation)) {
          outcome.push(operation);
        }
      }
      expect(outcome).toEqual(allowedOperations);
      grid.push(`${requester}: ${outcome.length === requests.length ? 'all' : outcome.join(', ') || 'none'}`);

      // A denied write leaves no partial state, no audit entry and no queued job.
      const allowed = new Set(outcome);
      expect(await readDate(asset.id)).toEqual(new Date(allowed.has('date') ? correction : before));
      expect(jobs.queue).toHaveBeenCalledTimes(allowed.has('date') ? 1 : 0);
      const expectedHolders = new Set(holdersBefore);
      if (allowed.has('grant')) {
        expectedHolders.add(candidate.id);
      }
      if (allowed.has('revoke')) {
        expectedHolders.delete(otherHolder.id);
      }
      expect(await holders()).toEqual([...expectedHolders].toSorted());
      const after = await operations(actor.id);
      const written = after.slice(auditBefore.length);
      const expectedAudit = [
        ...(allowed.has('date') ? ['asset.date.update'] : []),
        ...(allowed.has('grant') ? ['role.grant'] : []),
        ...(allowed.has('revoke') ? ['role.revoke'] : []),
        ...(allowed.has('exit') ? ['context.exit'] : []),
        ...(allowed.has('enter') && principal.user.id === actor.id ? ['context.enter'] : []),
      ];
      expect(written).toEqual(expectedAudit);
    }
    expect(grid).toMatchInlineSnapshot(`
      [
        "holder / original login / space owner: all",
        "holder / original login / space editor: all",
        "holder / original login / space viewer: all",
        "holder / original login / non-member: all",
        "holder / second login: status, enter",
        "holder / operator key unset: none",
        "holder / operator key rotated: status",
        "holder / api key: none",
        "holder / shared link: none",
        "holder / stock client: none",
        "revoked holder: none",
        "demoted holder: none",
        "deleted holder: none",
        "ordinary administrator / space owner: none",
        "ordinary administrator / space editor: none",
        "ordinary administrator / space viewer: none",
        "ordinary administrator / non-member: none",
        "normal user with a stale assignment: none",
        "normal user: none",
      ]
    `);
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

  it('revokes contexts on replacement, expiry, key rotation, role revocation and exit', async () => {
    const { ctx, sut, repository, actor, auth } = await setup();
    const old = await sut.enter(auth, key);
    const { token } = await sut.enter(auth, key);
    await expect(sut.list(auth, old.token, query)).rejects.toBeInstanceOf(ForbiddenException);

    vi.stubEnv('GALLERY_SUPER_ADMIN_KEY', randomBytes(32).toString('base64url'));
    await expect(sut.list(auth, token, query)).rejects.toBeInstanceOf(ForbiddenException);
    vi.stubEnv('GALLERY_SUPER_ADMIN_KEY', key);
    await database
      .updateTable('super_administrator_context')
      .set({ expiresAt: new Date(0) })
      .where('actorId', '=', actor.id)
      .execute();
    await expect(sut.list(auth, token, query)).rejects.toBeInstanceOf(ForbiddenException);

    // A revocation by another holder takes effect on the next request and removes the open context.
    const { user: other } = await ctx.newUser({ isAdmin: true });
    await repository.grantFromOperator(other.id);
    const otherAuth = factory.auth({ user: { id: other.id, isAdmin: true }, session: {} });
    const otherContext = await sut.enter(otherAuth, key);
    const current = await sut.enter(auth, key);
    await expect(sut.revoke(otherAuth, otherContext.token, actor.id)).resolves.toEqual({ changed: true });
    await expect(sut.list(auth, current.token, query)).rejects.toBeInstanceOf(ForbiddenException);
    await expect(sut.status(auth)).resolves.toEqual({ available: false });
    expect(
      await database
        .selectFrom('super_administrator_context')
        .select('sessionId')
        .where('actorId', '=', actor.id)
        .execute(),
    ).toEqual([]);

    await expect(sut.grant(otherAuth, otherContext.token, actor.id)).resolves.toEqual({ changed: true });
    const latest = await sut.enter(auth, key);
    await sut.exit(auth, latest.token);
    await expect(sut.list(auth, latest.token, query)).rejects.toBeInstanceOf(ForbiddenException);
    expect(await operations(actor.id)).toEqual([
      'role.grant.operator',
      'context.enter',
      'context.enter',
      'context.enter',
      'context.enter',
      'context.exit',
    ]);
  });

  it('grants only to active administrators, refuses self-revocation and records actor, subject and grantor', async () => {
    const { ctx, sut, actor, owner, auth } = await setup();
    const { token } = await sut.enter(auth, key);
    const { user: candidate } = await ctx.newUser({ isAdmin: true });
    const { user: deletedAdmin } = await ctx.newUser({
      isAdmin: true,
      status: UserStatus.Deleted,
      deletedAt: new Date(),
    });

    for (const target of [owner.id, deletedAdmin.id, randomUUID()]) {
      await expect(sut.grant(auth, token, target)).rejects.toBeInstanceOf(BadRequestException);
    }
    await expect(sut.revoke(auth, token, actor.id)).rejects.toBeInstanceOf(BadRequestException);
    expect(await holders()).toContain(actor.id);

    await expect(sut.listRoles(auth, token)).resolves.toMatchObject({
      holders: expect.arrayContaining([expect.objectContaining({ id: actor.id, active: true, grantedByName: null })]),
      candidates: expect.arrayContaining([expect.objectContaining({ id: candidate.id })]),
    });
    await expect(sut.grant(auth, token, candidate.id)).resolves.toEqual({ changed: true });
    await expect(sut.grant(auth, token, candidate.id)).resolves.toEqual({ changed: false });
    const roles = await sut.listRoles(auth, token);
    expect(roles.holders).toContainEqual(
      expect.objectContaining({ id: candidate.id, active: true, grantedByName: actor.name }),
    );
    expect(roles.candidates).not.toContainEqual(expect.objectContaining({ id: candidate.id }));
    await expect(sut.revoke(auth, token, candidate.id)).resolves.toEqual({ changed: true });
    await expect(sut.revoke(auth, token, candidate.id)).resolves.toEqual({ changed: false });

    const subject: Record<string, string> = { [candidate.id]: 'candidate', [actor.id]: 'self' };
    expect(
      await audit(actor.id).then((rows) =>
        rows.map(({ operation, ownerId }) => `${operation} ${ownerId ? subject[ownerId] : '-'}`),
      ),
    ).toEqual(['role.grant.operator self', 'context.enter -', 'role.grant candidate', 'role.revoke candidate']);
  });

  it('bootstraps and recovers the role through the operator commands', async () => {
    const { ctx, sut } = await setup();
    const { user: admin } = await ctx.newUser({ isAdmin: true });
    const { user: normal } = await ctx.newUser({ isAdmin: false });
    await expect(sut.grantFromOperator(normal.email)).rejects.toThrow(BadRequestException);
    await expect(sut.grantFromOperator('missing@example.com')).rejects.toThrow('User does not exist');
    await expect(sut.grantFromOperator(admin.email)).resolves.toBe(true);
    await expect(sut.grantFromOperator(admin.email)).resolves.toBe(false);
    expect(
      await database.selectFrom('super_administrator').select('grantedById').where('userId', '=', admin.id).execute(),
    ).toEqual([{ grantedById: null }]);
    await expect(sut.revokeFromOperator(admin.email)).resolves.toBe(true);
    await expect(sut.revokeFromOperator(admin.email)).resolves.toBe(false);
    expect(await holders()).not.toContain(admin.id);
    expect(await operations(admin.id)).toEqual(['role.grant.operator', 'role.revoke.operator']);
  });
});

describe('super-administrator account protection', () => {
  const changes = {
    name: { name: 'Renamed' },
    quota: { quotaSizeInBytes: 1024 },
    'storage label': { storageLabel: 'renamed' },
    'force password change': { shouldChangePassword: true },
    'unchanged email and admin flag': 'resubmit',
    password: { password: 'replacement-password' },
    'set PIN': { pinCode: '123456' },
    'clear PIN': { pinCode: null },
    email: 'new-email',
    'admin flag': 'flip-admin',
    delete: 'delete',
  } as const;
  type Change = keyof typeof changes;
  const takeover = new Set<Change>(['password', 'set PIN', 'clear PIN', 'email', 'admin flag', 'delete']);
  const actors = ['ordinary administrator', 'another super-administrator', 'the account itself'] as const;
  const targets = ['ordinary administrator', 'super-administrator', 'demoted super-administrator'] as const;
  type Outcome = 'allowed' | 'forbidden' | 'bad request';

  // Truth table: a takeover change to an account that holds an assignment is forbidden to everyone but its holder.
  // Upstream separately stops an account changing its own admin flag or deleting itself.
  const expected = (actor: (typeof actors)[number], target: (typeof targets)[number], change: Change): Outcome => {
    const self = actor === 'the account itself';
    if (self && change === 'admin flag') {
      return 'bad request';
    }
    if (self && change === 'delete') {
      return 'forbidden';
    }
    if (!self && target !== 'ordinary administrator' && takeover.has(change)) {
      return 'forbidden';
    }
    return 'allowed';
  };

  it('blocks takeover changes to a role holder from every other administrator and leaves the account unchanged', async () => {
    const grid: string[] = [];
    for (const actor of actors) {
      for (const target of targets) {
        for (const change of Object.keys(changes) as Change[]) {
          const { ctx, sut } = newMediumService(UserAdminService, {
            database,
            real: [
              SuperAdministratorRepository,
              UserRepository,
              AlbumRepository,
              CryptoRepository,
              ConfigRepository,
              SystemMetadataRepository,
            ],
            mock: [EventRepository, JobRepository, LoggingRepository],
          });
          ctx.getMock(EventRepository).emit.mockResolvedValue();
          ctx.getMock(JobRepository).queue.mockResolvedValue();
          const repository = ctx.get(SuperAdministratorRepository);
          // Start from a set PIN and no forced password change, so every allowed change is visible in the row.
          const { user: account } = await ctx.newUser({
            isAdmin: true,
            pinCode: 'existing-pin-hash',
            shouldChangePassword: false,
          });
          if (target !== 'ordinary administrator') {
            await repository.grantFromOperator(account.id);
          }
          if (target === 'demoted super-administrator') {
            await database.updateTable('user').set({ isAdmin: false }).where('id', '=', account.id).execute();
          }
          const isAdmin = target !== 'demoted super-administrator';
          let actorId = account.id;
          if (actor !== 'the account itself') {
            const { user } = await ctx.newUser({ isAdmin: true });
            if (actor === 'another super-administrator') {
              await repository.grantFromOperator(user.id);
            }
            actorId = user.id;
          }
          const auth = factory.auth({ user: { id: actorId, isAdmin: actorId !== account.id || isAdmin } });
          const snapshot = () =>
            database
              .selectFrom('user')
              .select([
                'name',
                'email',
                'password',
                'pinCode',
                'isAdmin',
                'deletedAt',
                'quotaSizeInBytes',
                'storageLabel',
                'shouldChangePassword',
              ])
              .where('id', '=', account.id)
              .executeTakeFirstOrThrow();
          const stored = await snapshot();

          const toDto = (spec: (typeof changes)[Change]): UserAdminUpdateDto | undefined => {
            switch (spec) {
              case 'resubmit': {
                return { email: account.email.toUpperCase(), isAdmin, name: stored.name };
              }
              case 'new-email': {
                return { email: `${randomUUID()}@example.com` };
              }
              case 'flip-admin': {
                return { isAdmin: !isAdmin };
              }
              case 'delete': {
                return undefined;
              }
              default: {
                // Storage labels are unique across accounts, so each iteration needs its own.
                return 'storageLabel' in spec ? { storageLabel: randomUUID() } : { ...spec };
              }
            }
          };
          const dto = toDto(changes[change]);
          let outcome: Outcome = 'allowed';
          try {
            await (dto ? sut.update(auth, account.id, dto) : sut.delete(auth, account.id, {}));
          } catch (error) {
            expect(error).toBeInstanceOf(HttpException);
            outcome = error instanceof ForbiddenException ? 'forbidden' : 'bad request';
          }
          expect(outcome, `${actor} → ${target}: ${change}`).toBe(expected(actor, target, change));
          const after = await snapshot();
          if (outcome !== 'allowed') {
            expect(after).toEqual(stored);
          } else if (change !== 'unchanged email and admin flag') {
            expect(after).not.toEqual(stored);
          }
          grid.push(`${actor} → ${target}: ${change} = ${outcome}`);
        }
      }
    }
    expect(grid.filter((line) => !line.endsWith('= allowed'))).toMatchInlineSnapshot(`
      [
        "ordinary administrator → super-administrator: password = forbidden",
        "ordinary administrator → super-administrator: set PIN = forbidden",
        "ordinary administrator → super-administrator: clear PIN = forbidden",
        "ordinary administrator → super-administrator: email = forbidden",
        "ordinary administrator → super-administrator: admin flag = forbidden",
        "ordinary administrator → super-administrator: delete = forbidden",
        "ordinary administrator → demoted super-administrator: password = forbidden",
        "ordinary administrator → demoted super-administrator: set PIN = forbidden",
        "ordinary administrator → demoted super-administrator: clear PIN = forbidden",
        "ordinary administrator → demoted super-administrator: email = forbidden",
        "ordinary administrator → demoted super-administrator: admin flag = forbidden",
        "ordinary administrator → demoted super-administrator: delete = forbidden",
        "another super-administrator → super-administrator: password = forbidden",
        "another super-administrator → super-administrator: set PIN = forbidden",
        "another super-administrator → super-administrator: clear PIN = forbidden",
        "another super-administrator → super-administrator: email = forbidden",
        "another super-administrator → super-administrator: admin flag = forbidden",
        "another super-administrator → super-administrator: delete = forbidden",
        "another super-administrator → demoted super-administrator: password = forbidden",
        "another super-administrator → demoted super-administrator: set PIN = forbidden",
        "another super-administrator → demoted super-administrator: clear PIN = forbidden",
        "another super-administrator → demoted super-administrator: email = forbidden",
        "another super-administrator → demoted super-administrator: admin flag = forbidden",
        "another super-administrator → demoted super-administrator: delete = forbidden",
        "the account itself → ordinary administrator: admin flag = bad request",
        "the account itself → ordinary administrator: delete = forbidden",
        "the account itself → super-administrator: admin flag = bad request",
        "the account itself → super-administrator: delete = forbidden",
        "the account itself → demoted super-administrator: admin flag = bad request",
        "the account itself → demoted super-administrator: delete = forbidden",
      ]
    `);
  });
});
