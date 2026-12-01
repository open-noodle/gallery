/* eslint-disable unicorn/consistent-function-scoping, unicorn/no-await-expression-member, unicorn/no-nonstandard-builtin-properties -- one-line reads of a reply, and helpers kept beside the tests that use them; Reflect comes from reflect-metadata */
/**
Family trees: SHARING, AUTH KINDS and ACCOUNT DELETION (specs/2026-11-29-family-trees-design.md, access tests 7 and 8).

Auth kinds run through AuthService.authenticate with each route's real metadata: a hand-built AuthDto would prove
nothing about API keys, shared links or a deactivated user's session.

Mutation-checked: with the space role check removed from linkSpace, and with `sharedLink: true` on a route, cells fail.
*/
import { METHOD_METADATA } from '@nestjs/common/constants';
import { Reflector } from '@nestjs/core';
import { Kysely } from 'kysely';
import { createHash, randomBytes } from 'node:crypto';
import { StorageCore } from 'src/cores/storage.core.js';
import { ImmichHeader, JobName, Permission, SharedLinkType } from 'src/enum.js';
import { FamilyTreeController } from 'src/gallery/controllers/family-tree.controller.js';
import { FamilyTreeRole, SharedSpaceRole } from 'src/gallery/enum.js';
import { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';
import { handOverFamilyTrees } from 'src/gallery/utils/family-succession.js';
import { getAuthenticatedOptions } from 'src/middleware/auth.guard.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { ApiKeyRepository } from 'src/repositories/api-key.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AuthService } from 'src/services/auth.service.js';
import { UserService } from 'src/services/user.service.js';
import {
  allStrings,
  authOf,
  dumpFamily,
  familyService,
  newSpace,
  newTree,
  outcomeOf,
  setFeature,
  setupFamily,
  share,
  type FamilyCtx,
  type TestUser,
} from 'test/gallery/family-tree.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
  await setFeature(setupFamily(database), true);
});

describe('who may share', () => {
  const SPACE_ROLES = [SharedSpaceRole.Owner, SharedSpaceRole.Editor, SharedSpaceRole.Viewer, 'none'] as const;

  it.each(SPACE_ROLES)('the owner links into a space where they are: %s', async (role) => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: host } = await ctx.newUser();
    const space = await newSpace(ctx, host, role === 'none' ? [] : [[owner, role]]);
    const tree = await newTree(ctx, owner, []);
    const before = await dumpFamily(ctx);
    const expected = role === 'none' ? '404' : role === SharedSpaceRole.Viewer ? '403' : 'ok';
    expect(await outcomeOf(() => familyService(ctx).linkSpace(authOf(owner), tree.id, space.id))).toBe(expected);
    expect(await outcomeOf(() => familyService(ctx).create(authOf(owner), { name: 'direct', spaceId: space.id }))).toBe(
      expected,
    );
    if (expected !== 'ok') {
      expect(await dumpFamily(ctx)).toEqual(before);
    }
  });

  it('someone else who edits the tree and the space cannot link it there', async () => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: editor } = await ctx.newUser();
    const space = await newSpace(ctx, editor);
    const tree = await newTree(ctx, owner, []);
    await share(ctx, tree.id, editor, FamilyTreeRole.Editor);
    expect(await outcomeOf(() => familyService(ctx).linkSpace(authOf(editor), tree.id, space.id))).toBe('403');
  });

  it('an Editor of the space may unlink a tree they do not own; a Viewer may not; the owner may from outside', async () => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: editor } = await ctx.newUser();
    const { user: viewer } = await ctx.newUser();
    const space = await newSpace(ctx, editor, [[viewer, SharedSpaceRole.Viewer]]);
    const tree = await newTree(ctx, owner, []);
    const repository = ctx.get(FamilyTreeRepository);
    const service = familyService(ctx);
    await repository.linkSpace(tree.id, space.id, owner.id);
    expect(await outcomeOf(() => service.unlinkSpace(authOf(viewer), tree.id, space.id))).toBe('403');
    expect(await outcomeOf(() => service.unlinkSpace(authOf(editor), tree.id, space.id))).toBe('ok');
    await repository.linkSpace(tree.id, space.id, owner.id);
    expect(await outcomeOf(() => service.unlinkSpace(authOf(owner), tree.id, space.id))).toBe('ok');
    // the tree is kept
    expect(await outcomeOf(() => service.get(authOf(owner), tree.id))).toBe('ok');
  });

  it('shares with active users only, never with the owner', async () => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: gone } = await ctx.newUser();
    await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', gone.id).execute();
    const tree = await newTree(ctx, owner, []);
    for (const userId of [owner.id, gone.id, '00000000-0000-4000-8000-000000000000']) {
      expect(
        await outcomeOf(() =>
          familyService(ctx).shareWithUser(authOf(owner), tree.id, userId, { role: FamilyTreeRole.Viewer }),
        ),
      ).toBe('400');
    }
  });

  it('changing a role, and removing a share that is not there', async () => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    const tree = await newTree(ctx, owner, []);
    const service = familyService(ctx);
    await service.shareWithUser(authOf(owner), tree.id, other.id, { role: FamilyTreeRole.Viewer });
    await service.shareWithUser(authOf(owner), tree.id, other.id, { role: FamilyTreeRole.Editor });
    expect((await service.get(authOf(other), tree.id)).role).toBe('editor');
    await service.unshareWithUser(authOf(owner), tree.id, other.id);
    expect(await outcomeOf(() => service.unshareWithUser(authOf(owner), tree.id, other.id))).toBe('404');
  });

  it('two trees in two spaces: each space sees only its own', async () => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: one } = await ctx.newUser();
    const { user: two } = await ctx.newUser();
    const s1 = await newSpace(ctx, owner, [[one, SharedSpaceRole.Viewer]], 'S1');
    const s2 = await newSpace(ctx, owner, [[two, SharedSpaceRole.Viewer]], 'S2');
    const t1 = await newTree(ctx, owner, [], 'T1');
    const t2 = await newTree(ctx, owner, [], 'T2');
    const both = await newTree(ctx, owner, [], 'Both');
    const service = familyService(ctx);
    for (const [tree, space] of [
      [t1, s1],
      [t2, s2],
      [both, s1],
      [both, s2],
    ]) {
      await service.linkSpace(authOf(owner), tree.id, space.id);
    }
    const names = async (user: TestUser, spaceId?: string) =>
      (await service.list(authOf(user), { spaceId })).map((tree) => tree.name);
    expect(await names(one)).toEqual(['Both', 'T1']);
    expect(await names(two)).toEqual(['Both', 'T2']);
    expect(await names(owner, s1.id)).toEqual(['Both', 'T1']);
    expect(await names(owner, s2.id)).toEqual(['Both', 'T2']);
    await expect(names(one, s2.id)).rejects.toThrow('Space not found');
  });
});

describe('auth kinds', () => {
  const setupAuth = () => {
    const { ctx } = newMediumService(AuthService, {
      database,
      real: [
        ApiKeyRepository,
        ConfigRepository,
        CryptoRepository,
        DatabaseRepository,
        SessionRepository,
        SharedLinkRepository,
        SystemMetadataRepository,
        UserRepository,
      ],
      mock: [EventRepository, LoggingRepository],
    });
    ctx.getMock(EventRepository).emit.mockResolvedValue();
    return ctx;
  };
  const sha = (value: string) => createHash('sha256').update(value).digest();

  const routes = Object.getOwnPropertyNames(FamilyTreeController.prototype).filter((name) =>
    Reflect.hasMetadata(METHOD_METADATA, (FamilyTreeController.prototype as never)[name]),
  );

  const KINDS = [
    'session',
    'key: all',
    'key: none',
    'key: unrelated',
    'album link',
    'individual link',
    'space link',
  ] as const;
  const EXPECTED: Record<(typeof KINDS)[number], string> = {
    session: 'ok',
    'key: all': 'ok',
    'key: none': '403',
    'key: unrelated': '403',
    'album link': '403',
    'individual link': '403',
    'space link': '403',
  };

  const headersFor = async (ctx: ReturnType<typeof setupAuth>, kind: (typeof KINDS)[number], user: TestUser) => {
    const token = randomBytes(24).toString('hex');
    switch (kind) {
      case 'session': {
        await ctx.newSession({ userId: user.id, token: sha(token) as never });
        return { [ImmichHeader.UserToken]: token };
      }
      case 'key: all':
      case 'key: none':
      case 'key: unrelated': {
        const permissions = { 'key: all': [Permission.All], 'key: none': [], 'key: unrelated': [Permission.AlbumRead] }[
          kind
        ];
        await ctx.get(ApiKeyRepository).create({ userId: user.id, name: kind, key: sha(token) as never, permissions });
        return { [ImmichHeader.ApiKey]: token };
      }
      case 'album link': {
        const { album } = await ctx.newAlbum({ ownerId: user.id });
        return link(await ctx.newSharedLink({ userId: user.id, type: SharedLinkType.Album, albumId: album.id }));
      }
      case 'individual link': {
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        return link(
          await ctx.newSharedLink({ userId: user.id, type: SharedLinkType.Individual, assetIds: [asset.id] }),
        );
      }
      case 'space link': {
        // An individual link made in a space carries the space beside its assets.
        const space = await newSpace(ctx as never, user);
        const { asset } = await ctx.newAsset({ ownerId: user.id });
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: user.id });
        return link(
          await ctx.newSharedLink({
            userId: user.id,
            type: SharedLinkType.Individual,
            spaceId: space.id,
            assetIds: [asset.id],
          }),
        );
      }
    }
  };
  const link = (created: unknown) => {
    const row = (created as { sharedLink?: { key: Buffer }; key?: Buffer }).sharedLink ?? (created as { key: Buffer });
    return { [ImmichHeader.SharedLinkKey]: row.key!.toString('base64url') };
  };

  it.each(KINDS)('%s on every route', async (kind) => {
    const ctx = setupAuth();
    const { user } = await ctx.newUser();
    const headers = await headersFor(ctx, kind, user);
    for (const route of routes) {
      const options = getAuthenticatedOptions(new Reflector(), [(FamilyTreeController.prototype as never)[route]])!;
      const outcome = await outcomeOf(() =>
        ctx.getService(AuthService).authenticate({
          headers: headers as never,
          queryParams: {},
          metadata: {
            adminRoute: options.admin as boolean,
            sharedLinkRoute: options.sharedLink as boolean,
            permission: options.permission,
            uri: route,
          },
        }),
      );
      expect(outcome, `${kind} ${route}`).toBe(EXPECTED[kind]);
      expect(options).toMatchObject({ public: false, setup: false, admin: false, sharedLink: false });
    }
  });

  it.each(['session', 'key: all'] as const)("a deactivated user's %s opens nothing", async (kind) => {
    const ctx = setupAuth();
    const { user } = await ctx.newUser();
    const headers = await headersFor(ctx, kind, user);
    await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', user.id).execute();
    const outcome = await outcomeOf(() =>
      ctx.getService(AuthService).authenticate({
        headers: headers as never,
        queryParams: {},
        metadata: { adminRoute: false, sharedLinkRoute: false, uri: 'x' },
      }),
    );
    expect(outcome).toBe('401');
  });

  it('a deactivated user has no role, whatever they are in the tree', async () => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: editor } = await ctx.newUser();
    const tree = await newTree(ctx, owner, []);
    await share(ctx, tree.id, editor, FamilyTreeRole.Editor);
    await ctx.database.updateTable('user').set({ deletedAt: new Date() }).execute();
    for (const user of [owner, editor]) {
      expect(await outcomeOf(() => familyService(ctx).get(authOf(user), tree.id))).toBe('404');
    }
  });
});

describe('removing somebody else', () => {
  it('is for the owner only; a viewer or editor can remove only themselves', async () => {
    const ctx = setupFamily(database);
    const { user: owner } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    const tree = await newTree(ctx, owner, ['a']);
    await share(ctx, tree.id, other, FamilyTreeRole.Viewer);
    for (const role of [FamilyTreeRole.Viewer, FamilyTreeRole.Editor] as const) {
      const { user } = await ctx.newUser();
      await share(ctx, tree.id, user, role);
      expect(await outcomeOf(() => familyService(ctx).unshareWithUser(authOf(user), tree.id, other.id))).toBe('403');
      expect(await outcomeOf(() => familyService(ctx).get(authOf(other), tree.id))).toBe('ok');
      expect(await outcomeOf(() => familyService(ctx).unshareWithUser(authOf(user), tree.id, user.id))).toBe('ok');
      expect(await outcomeOf(() => familyService(ctx).get(authOf(user), tree.id))).toBe('404');
    }
  });
});

describe('leaving a space while linking a tree into it', () => {
  it('never leaves the tree linked to a space its owner is not in', async () => {
    for (let round = 0; round < 10; round++) {
      const ctx = setupFamily(database);
      const { user: host } = await ctx.newUser();
      const { user: owner } = await ctx.newUser();
      const space = await newSpace(ctx, host, [[owner, SharedSpaceRole.Editor]]);
      const tree = await newTree(ctx, owner, ['a']);
      const repository = ctx.get(FamilyTreeRepository);
      await Promise.allSettled([
        familyService(ctx).linkSpace(authOf(owner), tree.id, space.id),
        ctx.database.transaction().execute(async (trx) => {
          await trx
            .deleteFrom('shared_space_member')
            .where('spaceId', '=', space.id)
            .where('userId', '=', owner.id)
            .execute();
          await repository.unlinkOwnedFromSpace(space.id, owner.id, trx);
        }),
      ]);
      const linked = await ctx.database
        .selectFrom('family_tree_space')
        .select('treeId')
        .where('spaceId', '=', space.id)
        .execute();
      expect(linked).toEqual([]);
    }
  });
});

describe('the nightly run', () => {
  it('rides the nightly sweep and nothing else', async () => {
    const ctx = setupFamily(database);
    const [leaving, editor] = [(await ctx.newUser()).user, (await ctx.newUser()).user];
    const tree = await newTree(ctx, leaving, ['a']);
    await share(ctx, tree.id, editor, FamilyTreeRole.Editor);
    await ctx.database.deleteFrom('user').where('id', '=', leaving.id).execute();
    const owner = async () =>
      (await ctx.database.selectFrom('family_tree').select('ownerId').where('id', '=', tree.id).executeTakeFirst())!
        .ownerId;
    const finish = (name: JobName) => familyService(ctx).onJobSuccess({ job: { name } } as never);
    await finish(JobName.AuditTableCleanup);
    expect(await owner()).toBeNull();
    await finish(JobName.SharedSpaceAlbumGrantReconcileSweep);
    expect(await owner()).toBe(editor.id);
  });
});

describe('the list of trees', () => {
  it('reads only small trees in full, and sends no notes', async () => {
    const ctx = setupFamily(database);
    const { user } = await ctx.newUser();
    const small = await newTree(ctx, user, ['small one'], 'Small');
    const large = await newTree(
      ctx,
      user,
      Array.from({ length: 201 }, (_, index) => `p${index}`),
      'Large',
    );
    await ctx.database.updateTable('family_member').set({ notes: 'a private note' }).execute();
    const load = vi.spyOn(FamilyTreeRepository.prototype, 'loadGraphs');
    const list = await familyService(ctx).list(authOf(user), {});
    expect(load.mock.calls.map(([ids]) => ids)).toEqual([[small.id]]);
    load.mockRestore();
    expect(list.find((tree) => tree.id === large.id)).toMatchObject({ peopleCount: 201, since: null });
    expect(list.find((tree) => tree.id === large.id)).not.toHaveProperty('members');
    expect(list.find((tree) => tree.id === small.id)).toMatchObject({ peopleCount: 1 });
    expect(allStrings(list)).not.toContain('a private note');
  });
});

describe('account deletion', () => {
  const handOver = async (ctx: FamilyCtx, user: TestUser) => {
    await handOverFamilyTrees({ familyTreeRepository: ctx.get(FamilyTreeRepository) }, user.id);
    await ctx.database.deleteFrom('user').where('id', '=', user.id).execute();
  };
  const ownerOf = async (ctx: FamilyCtx, treeId: string) =>
    (await ctx.database.selectFrom('family_tree').select('ownerId').where('id', '=', treeId).executeTakeFirst())
      ?.ownerId;
  const people = async (ctx: FamilyCtx, count: number): Promise<TestUser[]> => {
    const users: TestUser[] = [];
    for (let index = 0; index < count; index++) {
      users.push((await ctx.newUser()).user);
    }
    return users;
  };

  it('happens when the account is really deleted', async () => {
    StorageCore.setMediaLocation('/data');
    const ctx = setupFamily(database);
    const [leaving, editor] = await people(ctx, 2);
    const tree = await newTree(ctx, leaving, ['a']);
    await share(ctx, tree.id, editor, FamilyTreeRole.Editor);
    const { sut, ctx: userCtx } = newMediumService(UserService, {
      database,
      real: [
        AlbumRepository,
        ConfigRepository,
        FamilyTreeRepository,
        SharedSpaceRepository,
        SystemMetadataRepository,
        UserRepository,
      ],
      mock: [EventRepository, JobRepository, LoggingRepository, StorageRepository],
    });
    userCtx.getMock(EventRepository).emit.mockResolvedValue();
    userCtx.getMock(StorageRepository).unlinkDir.mockResolvedValue();
    await sut.handleUserDelete({ id: leaving.id, force: true });
    expect(await ownerOf(ctx, tree.id)).toBe(editor.id);
  });

  it('goes to an owner of a linked space, before its editors and before direct editors', async () => {
    const ctx = setupFamily(database);
    const [leaving, host, spaceEditor, direct] = await people(ctx, 4);
    const space = await newSpace(ctx, host, [
      [spaceEditor, SharedSpaceRole.Editor],
      [leaving, SharedSpaceRole.Editor],
    ]);
    const tree = await newTree(ctx, leaving, ['a']);
    await share(ctx, tree.id, direct, FamilyTreeRole.Editor);
    await ctx.get(FamilyTreeRepository).linkSpace(tree.id, space.id, leaving.id);
    await handOver(ctx, leaving);
    expect(await ownerOf(ctx, tree.id)).toBe(host.id);
  });

  it("not through the leaving user's own space, which goes with them", async () => {
    const ctx = setupFamily(database);
    const [leaving, coOwner, direct] = await people(ctx, 3);
    const space = await newSpace(ctx, leaving, [[coOwner, SharedSpaceRole.Owner]]);
    const tree = await newTree(ctx, leaving, ['a']);
    await ctx.get(FamilyTreeRepository).linkSpace(tree.id, space.id, leaving.id);
    await share(ctx, tree.id, direct, FamilyTreeRole.Editor);
    await handOver(ctx, leaving);
    expect(await ownerOf(ctx, tree.id)).toBe(direct.id);
  });

  it('to the longest-standing space editor, then the earliest direct editor, skipping deactivated users', async () => {
    const ctx = setupFamily(database);
    const [leaving, host, first, second] = await people(ctx, 4);
    const space = await newSpace(ctx, host, [
      [first, SharedSpaceRole.Editor],
      [second, SharedSpaceRole.Editor],
    ]);
    await ctx.database
      .updateTable('user')
      .set({ deletedAt: new Date() })
      .where('id', 'in', [host.id, first.id])
      .execute();
    const tree = await newTree(ctx, leaving, ['a']);
    await ctx.get(FamilyTreeRepository).linkSpace(tree.id, space.id, leaving.id);
    await handOver(ctx, leaving);
    expect(await ownerOf(ctx, tree.id)).toBe(second.id);
  });

  it('is deleted when nobody else could edit it: never to a viewer, an admin or a non-member', async () => {
    const ctx = setupFamily(database);
    const [leaving, host, viewer] = await people(ctx, 3);
    await ctx.newUser({ isAdmin: true });
    const space = await newSpace(ctx, host, [[viewer, SharedSpaceRole.Viewer]]);
    await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', host.id).execute();
    const tree = await newTree(ctx, leaving, ['a']);
    await ctx.get(FamilyTreeRepository).linkSpace(tree.id, space.id, leaving.id);
    await share(ctx, tree.id, viewer, FamilyTreeRole.Viewer);
    await handOver(ctx, leaving);
    expect(await ownerOf(ctx, tree.id)).toBeUndefined();
  });

  it('prefers the earliest linked space, then the longest-standing editor, then the earliest share', async () => {
    const at = (day: number) => new Date(Date.UTC(2020, 0, day));
    const ctx = setupFamily(database);
    const [leaving, hostOne, hostTwo, early, late] = await people(ctx, 5);
    const [one, two] = [
      await newSpace(ctx, hostOne, [
        [late, SharedSpaceRole.Editor],
        [early, SharedSpaceRole.Editor],
      ]),
      await newSpace(ctx, hostTwo),
    ];
    const tree = await newTree(ctx, leaving, ['a']);
    for (const [space, day] of [
      [two, 2],
      [one, 1],
    ] as const) {
      await ctx.get(FamilyTreeRepository).linkSpace(tree.id, space.id, leaving.id);
      await ctx.database
        .updateTable('family_tree_space')
        .set({ createdAt: at(day) })
        .where('spaceId', '=', space.id)
        .execute();
    }
    for (const [user, day] of [
      [early, 3],
      [late, 4],
    ] as const) {
      await ctx.database
        .updateTable('shared_space_member')
        .set({ joinedAt: at(day) })
        .where('userId', '=', user.id)
        .execute();
    }
    const next = () =>
      ctx.database.transaction().execute((trx) => ctx.get(FamilyTreeRepository).getSuccessor(tree.id, leaving.id, trx));
    expect(await next()).toBe(hostOne.id);
    // Owners gone: the editor who joined first, then the other.
    await ctx.database
      .updateTable('user')
      .set({ deletedAt: new Date() })
      .where('id', 'in', [hostOne.id, hostTwo.id])
      .execute();
    expect(await next()).toBe(early.id);
    await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', early.id).execute();
    expect(await next()).toBe(late.id);
  });

  it('only ever goes to someone who could already edit it', async () => {
    const ctx = setupFamily(database);
    const [leaving, host, editor, viewer, outsider] = await people(ctx, 5);
    const tree = await newTree(ctx, leaving, ['a']);
    const space = await newSpace(ctx, host, [[viewer, SharedSpaceRole.Viewer]]);
    await ctx.get(FamilyTreeRepository).linkSpace(tree.id, space.id, leaving.id);
    await share(ctx, tree.id, editor, FamilyTreeRole.Editor);
    await handOver(ctx, leaving);
    // By the truth table: the space's owner and the direct editor could; a space viewer and an outsider could not.
    expect([viewer.id, outsider.id]).not.toContain(await ownerOf(ctx, tree.id));
    expect([host.id, editor.id]).toContain(await ownerOf(ctx, tree.id));
  });

  it('shows the new owner no space they are not in, and leaves no share row', async () => {
    const ctx = setupFamily(database);
    const [leaving, host, direct] = await people(ctx, 3);
    const unknown = await newSpace(ctx, host, [], 'Space they do not know');
    await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', host.id).execute();
    const tree = await newTree(ctx, leaving, ['a']);
    await ctx.get(FamilyTreeRepository).linkSpace(tree.id, unknown.id, leaving.id);
    await share(ctx, tree.id, direct, FamilyTreeRole.Editor);
    await handOver(ctx, leaving);
    const seen = await familyService(ctx).get(authOf(direct), tree.id);
    expect(seen).toMatchObject({ role: 'owner', spaces: [], users: [], sharedWithYou: false });
    // Nor does the space hear who the new owner is.
    const feed = await ctx.database
      .selectFrom('shared_space_activity')
      .selectAll()
      .where('spaceId', '=', unknown.id)
      .execute();
    expect(allStrings(feed)).not.toContain(direct.id);
  });

  it('ends agreements they made, and an ownerless tree is adopted by the nightly run, never deleted', async () => {
    const ctx = setupFamily(database);
    const [leaving, editor] = await people(ctx, 2);
    const tree = await newTree(ctx, leaving, ['a']);
    const alone = await newTree(ctx, leaving, ['a']);
    await share(ctx, tree.id, editor, FamilyTreeRole.Editor);
    await ctx.database.deleteFrom('user').where('id', '=', leaving.id).execute();
    expect(await ownerOf(ctx, tree.id)).toBeNull();
    expect(await outcomeOf(() => familyService(ctx).get(authOf(editor), tree.id))).toBe('ok');
    await familyService(ctx).handleNightly();
    expect(await ownerOf(ctx, tree.id)).toBe(editor.id);
    expect(await ownerOf(ctx, alone.id)).toBeNull();
  });
});
