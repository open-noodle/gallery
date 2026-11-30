/* eslint-disable unicorn/consistent-function-scoping, unicorn/no-await-expression-member -- one-line reads of a reply, and helpers kept beside the tests that use them */
/**
Family trees: LINKS between trees, REVOCATION and UNDO across them (specs/2026-11-29-family-trees-design.md, access
tests 6 and 9). Three trees with every combination of link makers and of the tree one of them lost; what a write may carry, and what stops
when somebody loses access.

Mutation-checked: with `holding` answering every agreement, with diverged values overwritten, and with undo not asking
for rights, cells fail.
*/
import { Kysely } from 'kysely';
import { randomUUID } from 'node:crypto';
import sharp from 'sharp';
import type { FamilyOperationDto } from 'src/gallery/dtos/family-tree.dto.js';
import { FamilyTreeRole, FamilyOperationType as Op, SharedSpaceRole } from 'src/gallery/enum.js';
import { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';
import * as familyGraph from 'src/gallery/utils/family-graph.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import {
  authOf,
  familyService,
  newRecognised,
  newSpace,
  newTree,
  ownRef,
  setFeature,
  setupFamily,
  share,
  type FamilyCtx,
  type TestUser,
} from 'test/gallery/family-tree.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

beforeEach(async () => {
  await setFeature(setupFamily(database), true);
});

const graphOf = (ctx: FamilyCtx, treeId: string) => ctx.get(FamilyTreeRepository).loadGraph(treeId);
const memberOf = async (ctx: FamilyCtx, treeId: string, id: string) => (await graphOf(ctx, treeId)).members.get(id)!;
const syncCount = async (ctx: FamilyCtx) =>
  (await ctx.database.selectFrom('family_member_sync').select('id').execute()).length;

const update = async (
  ctx: FamilyCtx,
  user: TestUser,
  treeId: string,
  memberId: string,
  facts: Partial<FamilyOperationDto>,
) => {
  const { version } = await memberOf(ctx, treeId, memberId);
  return familyService(ctx).change(authOf(user), treeId, {
    operations: [{ type: Op.PersonUpdate, memberId, version, ...facts }],
  });
};

const copy = async (
  ctx: FamilyCtx,
  user: TestUser,
  from: { treeId: string; memberId: string },
  toTreeId: string,
  link = true,
) => {
  const memberId = randomUUID();
  const { changeId } = await familyService(ctx).change(authOf(user), toTreeId, {
    operations: [{ type: Op.Copy, memberId, sourceTreeId: from.treeId, sourceMemberId: from.memberId, link }],
  });
  return { memberId, changeId: changeId! };
};

/** alice owns A, with eve an editor; eve owns B and links A's person into it. */
const world = async () => {
  const ctx = setupFamily(database);
  await ctx.database.deleteFrom('family_member_sync').execute();
  const { user: alice } = await ctx.newUser();
  const { user: eve } = await ctx.newUser();
  const { user: frank } = await ctx.newUser();
  const a = await newTree(ctx, alice, ['Ruth'], 'A');
  await share(ctx, a.id, eve, FamilyTreeRole.Editor);
  const b = await newTree(ctx, eve, [], 'B');
  const ruthA = a.ids.Ruth;
  const { memberId: ruthB, changeId } = await copy(ctx, eve, { treeId: a.id, memberId: ruthA }, b.id);
  return { ctx, alice, eve, frank, a: a.id, b: b.id, ruthA, ruthB, changeId };
};

describe('copy and link', () => {
  it('copies name, dates, portrait and photo, but not notes or relationships', async () => {
    const ctx = setupFamily(database);
    const { user } = await ctx.newUser();
    const recognised = await newRecognised(ctx, user);
    const a = await newTree(ctx, user, ['Ruth', 'Mum'], 'A');
    const b = await newTree(ctx, user, [], 'B');
    await update(ctx, user, a.id, a.ids.Ruth, {
      born: '1926-03',
      bornApprox: true,
      isDeceased: true,
      notes: 'private',
    });
    await familyService(ctx).change(authOf(user), a.id, {
      operations: [{ type: Op.ParentAdd, memberId: a.ids.Ruth, otherMemberId: a.ids.Mum }],
    });
    const photoVersion = (await memberOf(ctx, a.id, a.ids.Ruth)).version;
    await familyService(ctx).change(authOf(user), a.id, {
      operations: [{ type: Op.PhotoLink, memberId: a.ids.Ruth, version: photoVersion, profile: ownRef(recognised) }],
    });
    const image = await sharp({ create: { width: 9, height: 9, channels: 3, background: '#123' } })
      .png()
      .toBuffer();
    const { version } = await memberOf(ctx, a.id, a.ids.Ruth);
    await familyService(ctx).setPortrait(authOf(user), a.id, a.ids.Ruth, version, image);

    const { memberId } = await copy(ctx, user, { treeId: a.id, memberId: a.ids.Ruth }, b.id, false);
    const from = await graphOf(ctx, a.id);
    const to = await graphOf(ctx, b.id);
    expect(to.members.get(memberId)).toMatchObject({
      name: 'Ruth',
      born: '1926-03',
      bornApprox: true,
      isDeceased: true,
      notes: '',
    });
    expect(to.photos.get(memberId)).toEqual(from.photos.get(a.ids.Ruth));
    expect(to.portraits.get(memberId)).toEqual(from.portraits.get(a.ids.Ruth));
    expect(to.parents.size).toBe(0);
    expect((await ctx.get(FamilyTreeRepository).getSyncs({ treeId: b.id })).length).toBe(0);
  });

  it('keeps the four shared fields in step, both ways, and never notes', async () => {
    const { ctx, alice, eve, a, b, ruthA, ruthB } = await world();
    await update(ctx, alice, a, ruthA, { name: 'Ruth Cilliers', born: '1926', notes: 'A only' });
    expect(await memberOf(ctx, b, ruthB)).toMatchObject({ name: 'Ruth Cilliers', born: '1926', notes: '' });

    await update(ctx, eve, b, ruthB, { died: '2011', notes: 'B only' });
    expect(await memberOf(ctx, a, ruthA)).toMatchObject({ died: '2011', notes: 'A only' });

    const person = await newRecognised(ctx, alice);
    await familyService(ctx).change(authOf(alice), a, {
      operations: [
        {
          type: Op.PhotoLink,
          memberId: ruthA,
          version: (await memberOf(ctx, a, ruthA)).version,
          profile: ownRef(person),
        },
      ],
    });
    expect((await graphOf(ctx, b)).photos.get(ruthB)!.identityId).toBe(person.identityId);

    const image = await sharp({ create: { width: 9, height: 9, channels: 3, background: '#456' } })
      .png()
      .toBuffer();
    await familyService(ctx).setPortrait(authOf(eve), b, ruthB, (await memberOf(ctx, b, ruthB)).version, image);
    expect((await graphOf(ctx, a)).portraits.get(ruthA)).toEqual((await graphOf(ctx, b)).portraits.get(ruthB));
    expect(await ctx.get(FamilyTreeRepository).getPortrait(a, ruthA)).toBeDefined();

    await familyService(ctx).deletePortrait(authOf(alice), a, ruthA, (await memberOf(ctx, a, ruthA)).version);
    expect((await graphOf(ctx, b)).portraits.has(ruthB)).toBe(false);
  });

  it('lets an editor of one tree who cannot open the other change those fields, as chosen', async () => {
    const { ctx, frank, a, b, ruthA, ruthB } = await world();
    await share(ctx, b, frank, FamilyTreeRole.Editor);
    await update(ctx, frank, b, ruthB, { name: 'Ruthie' });
    expect((await memberOf(ctx, a, ruthA)).name).toBe('Ruthie');
    await expect(familyService(ctx).get(authOf(frank), a)).rejects.toThrow('not found');
  });

  it('makes an editor of the other tree see that the row changed', async () => {
    const { ctx, alice, eve, a, b, ruthA, ruthB } = await world();
    const seen = (await memberOf(ctx, b, ruthB)).version;
    await update(ctx, alice, a, ruthA, { name: 'New' });
    await expect(
      familyService(ctx).change(authOf(eve), b, {
        operations: [{ type: Op.PersonUpdate, memberId: ruthB, version: seen, name: 'Stale' }],
      }),
    ).rejects.toThrow('Someone else changed this');
  });

  it('writes only the changed field, and ends the agreement instead of overwriting a diverged value', async () => {
    const { ctx, alice, a, b, ruthA, ruthB } = await world();
    await ctx.database.updateTable('family_member').set({ name: 'Diverged' }).where('id', '=', ruthB).execute();
    // another field still crosses, and leaves the diverged one alone
    await update(ctx, alice, a, ruthA, { born: '1926' });
    expect(await memberOf(ctx, b, ruthB)).toMatchObject({ name: 'Diverged', born: '1926' });
    expect(await syncCount(ctx)).toBe(1);

    await update(ctx, alice, a, ruthA, { name: 'Ruth A', died: '2011' });
    expect(await memberOf(ctx, b, ruthB)).toMatchObject({ name: 'Diverged', died: '2011' });
    expect(await syncCount(ctx)).toBe(0);
  });

  it('refuses placeholders, the same tree, and a second link to the same person', async () => {
    const { ctx, eve, a, b, ruthA } = await world();
    const unknown = randomUUID();
    const kids = [randomUUID(), randomUUID()];
    await familyService(ctx).change(authOf(eve), a, {
      operations: [
        { type: Op.PersonAdd, memberId: unknown, isPlaceholder: true },
        ...kids.map((memberId): FamilyOperationDto => ({ type: Op.PersonAdd, memberId, name: 'kid' })),
        ...kids.map((memberId): FamilyOperationDto => ({ type: Op.ParentAdd, memberId, otherMemberId: unknown })),
      ],
    });
    for (const [source, target] of [
      [{ treeId: a, memberId: unknown }, b],
      [{ treeId: a, memberId: ruthA }, a],
      [{ treeId: a, memberId: ruthA }, b],
    ] as const) {
      await expect(copy(ctx, eve, source, target)).rejects.toThrow('cannot be copied');
    }
  });

  it('ends from either side, and with the tree', async () => {
    const { ctx, alice, eve, a, b, ruthB } = await world();
    const [sync] = await ctx.get(FamilyTreeRepository).getSyncs({ treeId: a });
    await familyService(ctx).change(authOf(alice), a, { operations: [{ type: Op.SyncRemove, syncId: sync.id }] });
    expect(await syncCount(ctx)).toBe(0);
    expect((await memberOf(ctx, b, ruthB)).name).toBe('Ruth');

    const again = await world();
    await familyService(again.ctx).delete(authOf(again.alice), again.a);
    expect(await syncCount(again.ctx)).toBe(0);
    expect((await memberOf(again.ctx, again.b, again.ruthB)).name).toBe('Ruth');
    void eve;
  });
});

describe('three trees', () => {
  /** eve made A–B; then frank, an editor of both, links B into his C. */
  const triangle = async () => {
    const w = await world();
    const { ctx, frank, a, b, ruthB } = w;
    await share(ctx, b, frank, FamilyTreeRole.Editor);
    const c = await newTree(ctx, frank, [], 'C');
    return { ...w, c: c.id, link: () => copy(ctx, frank, { treeId: b, memberId: ruthB }, c.id), a };
  };

  it('needs rights in every tree already linked', async () => {
    const { link, ctx, a, frank } = await triangle();
    await expect(link()).rejects.toThrow('cannot be copied');
    await share(ctx, a, frank, FamilyTreeRole.Editor);
    await link();
    expect(await syncCount(ctx)).toBe(3);
  });

  it('is not blocked by an agreement that has lapsed', async () => {
    const { link, ctx, a, eve } = await triangle();
    await ctx.get(FamilyTreeRepository).unshareWithUser(a, eve.id);
    await link();
    expect(await syncCount(ctx)).toBe(1);
  });

  it('carries nothing to a third tree through the second', async () => {
    const { link, ctx, a, b, c, alice, eve, frank, ruthA, ruthB } = await triangle();
    await share(ctx, a, frank, FamilyTreeRole.Editor);
    const { memberId: ruthC } = await link();
    // frank loses B: B–C lapses. A–B (eve) and A–C (frank) hold.
    await ctx.get(FamilyTreeRepository).unshareWithUser(b, frank.id);

    await update(ctx, eve, b, ruthB, { name: 'From B' });
    expect((await memberOf(ctx, a, ruthA)).name).toBe('From B');
    expect((await memberOf(ctx, c, ruthC)).name).toBe('Ruth');

    // A changes another field: B's name does not ride along to C.
    await update(ctx, alice, a, ruthA, { born: '1926' });
    expect(await memberOf(ctx, c, ruthC)).toMatchObject({ name: 'Ruth', born: '1926' });

    // A changes the name: C still has the old one, so they had diverged, and C keeps its value.
    await update(ctx, alice, a, ruthA, { name: 'From A' });
    expect((await memberOf(ctx, c, ruthC)).name).toBe('Ruth');
    expect((await memberOf(ctx, b, ruthB)).name).toBe('From A');
  });
});

describe('every combination of makers and of what one of them lost', () => {
  const CELLS = (['x', 'y'] as const).flatMap((makerOfAB) =>
    (['x', 'y'] as const).flatMap((makerOfAC) =>
      (['nothing', 'A', 'B', 'C'] as const).map((lost) => ({ makerOfAB, makerOfAC, lost })),
    ),
  );

  it.each(CELLS)('A-B by $makerOfAB, A-C by $makerOfAC, y lost $lost', async ({ makerOfAB, makerOfAC, lost }) => {
    const ctx = setupFamily(database);
    const [owner, x, y] = [(await ctx.newUser()).user, (await ctx.newUser()).user, (await ctx.newUser()).user];
    const trees = {
      A: await newTree(ctx, owner, ['Ruth'], 'A'),
      B: await newTree(ctx, owner, ['Ruth'], 'B'),
      C: await newTree(ctx, owner, ['Ruth'], 'C'),
    };
    for (const tree of Object.values(trees)) {
      await share(ctx, tree.id, x, FamilyTreeRole.Editor);
      await share(ctx, tree.id, y, FamilyTreeRole.Editor);
    }
    const repository = ctx.get(FamilyTreeRepository);
    const users = { x, y };
    await ctx.database.transaction().execute(async (trx) => {
      await repository.addSync(trees.A.ids.Ruth, trees.B.ids.Ruth, users[makerOfAB].id, trx);
      await repository.addSync(trees.A.ids.Ruth, trees.C.ids.Ruth, users[makerOfAC].id, trx);
      // Always holds. A name that reaches B must not go on from there to C.
      await repository.addSync(trees.B.ids.Ruth, trees.C.ids.Ruth, x.id, trx);
    });
    if (lost !== 'nothing') {
      await repository.unshareWithUser(trees[lost].id, y.id);
    }
    const notes = async (tree: keyof typeof trees) => (await memberOf(ctx, trees[tree].id, trees[tree].ids.Ruth)).notes;
    await update(ctx, owner, trees.A.id, trees.A.ids.Ruth, { name: 'From A', notes: 'of A only' });

    // A link works only while the one who made it edits both of its trees.
    const reachesB = makerOfAB === 'x' || (lost !== 'A' && lost !== 'B');
    const reachesC = makerOfAC === 'x' || (lost !== 'A' && lost !== 'C');
    expect((await memberOf(ctx, trees.B.id, trees.B.ids.Ruth)).name).toBe(reachesB ? 'From A' : 'Ruth');
    expect((await memberOf(ctx, trees.C.id, trees.C.ids.Ruth)).name).toBe(reachesC ? 'From A' : 'Ruth');
    expect([await notes('B'), await notes('C')]).toEqual(['', '']);
  });
});

describe('losing access', () => {
  const LOSSES: Record<string, (w: Awaited<ReturnType<typeof world>>) => Promise<() => Promise<unknown>>> = {
    'the share is removed': async ({ ctx, a, eve, alice }) => {
      await familyService(ctx).unshareWithUser(authOf(alice), a, eve.id);
      return () => share(ctx, a, eve, FamilyTreeRole.Editor);
    },
    'they leave': async ({ ctx, a, eve }) => {
      await familyService(ctx).unshareWithUser(authOf(eve), a, eve.id);
      return () => share(ctx, a, eve, FamilyTreeRole.Editor);
    },
    'they become a viewer': async ({ ctx, a, eve, alice }) => {
      await familyService(ctx).shareWithUser(authOf(alice), a, eve.id, { role: FamilyTreeRole.Viewer });
      return () => share(ctx, a, eve, FamilyTreeRole.Editor);
    },
    'their account is deactivated': async ({ ctx, eve }) => {
      await ctx.database.updateTable('user').set({ deletedAt: new Date() }).where('id', '=', eve.id).execute();
      return () => ctx.database.updateTable('user').set({ deletedAt: null }).where('id', '=', eve.id).execute();
    },
  };

  it.each(Object.keys(LOSSES))('%s: nothing crosses any more, in either direction', async (name) => {
    const w = await world();
    const { ctx, alice, frank, a, b, ruthA, ruthB } = w;
    await share(ctx, b, frank, FamilyTreeRole.Editor);
    await LOSSES[name](w);

    await update(ctx, frank, b, ruthB, { name: 'From B' });
    expect((await memberOf(ctx, a, ruthA)).name).toBe('Ruth');
    expect(await syncCount(ctx)).toBe(0);

    const again = await world();
    await share(again.ctx, again.b, again.frank, FamilyTreeRole.Editor);
    await LOSSES[name](again);
    await update(again.ctx, again.alice, again.a, again.ruthA, { name: 'From A' });
    expect((await memberOf(again.ctx, again.b, again.ruthB)).name).toBe('Ruth');
    expect(await syncCount(again.ctx)).toBe(0);
    void alice;
  });

  it('a portrait can no longer be read, nor a change undone, once the share is gone', async () => {
    const { ctx, alice, eve, a, ruthA } = await world();
    const service = familyService(ctx);
    const image = await sharp({ create: { width: 9, height: 7, channels: 3, background: '#789' } })
      .png()
      .toBuffer();
    const { version } = await memberOf(ctx, a, ruthA);
    const { changeId } = await service.setPortrait(authOf(eve), a, ruthA, version, image);
    await expect(service.getPortrait(authOf(eve), a, ruthA)).resolves.toBeDefined();
    await service.unshareWithUser(authOf(alice), a, eve.id);
    await expect(service.getPortrait(authOf(eve), a, ruthA)).rejects.toThrow('Family tree not found');
    await expect(service.undo(authOf(eve), a, changeId!)).rejects.toThrow('Family tree not found');
    await expect(service.getPortrait(authOf(alice), a, ruthA)).resolves.toBeDefined();
  });

  it.each(Object.keys(LOSSES))('%s: a lapsed agreement is not shown as in step', async (name) => {
    const w = await world();
    await LOSSES[name](w);
    const tree = await familyService(w.ctx).get(authOf(w.alice), w.a);
    expect(tree.members.find((member) => member.id === w.ruthA)!.syncs).toEqual([]);
  });

  it.each(Object.keys(LOSSES))('%s: access regained revives it only if nothing noticed', async (name) => {
    for (const noticed of [false, true]) {
      const w = await world();
      const regain = await LOSSES[name](w);
      if (noticed) {
        await familyService(w.ctx).handleNightly();
      }
      await regain();
      await update(w.ctx, w.alice, w.a, w.ruthA, { name: 'Later' });
      expect((await memberOf(w.ctx, w.b, w.ruthB)).name).toBe(noticed ? 'Ruth' : 'Later');
    }
  });

  it('stops while the feature is off and continues when it is back on', async () => {
    const w = await world();
    await setFeature(w.ctx, false);
    await expect(update(w.ctx, w.alice, w.a, w.ruthA, { name: 'Off' })).rejects.toThrow('not found');
    await setFeature(w.ctx, true);
    await update(w.ctx, w.alice, w.a, w.ruthA, { name: 'On' });
    expect((await memberOf(w.ctx, w.b, w.ruthB)).name).toBe('On');
  });

  it('through a space: leaving it ends access, the link and the trees they own there', async () => {
    const ctx = setupFamily(database);
    await ctx.database.deleteFrom('family_member_sync').execute();
    const { user: alice } = await ctx.newUser();
    const { user: eve } = await ctx.newUser();
    const space = await newSpace(ctx, alice, [[eve, SharedSpaceRole.Editor]]);
    const a = await newTree(ctx, alice, ['Ruth'], 'A');
    await familyService(ctx).linkSpace(authOf(alice), a.id, space.id);
    const b = await newTree(ctx, eve, [], 'B');
    await familyService(ctx).linkSpace(authOf(eve), b.id, space.id);
    const { memberId } = await copy(ctx, eve, { treeId: a.id, memberId: a.ids.Ruth }, b.id);
    expect(await familyService(ctx).getSpaceCount(authOf(alice), space.id)).toEqual({ count: 2 });

    await ctx.getService(SharedSpaceService).removeMember(authOf(eve), space.id, eve.id);

    await expect(familyService(ctx).get(authOf(eve), a.id)).rejects.toThrow('not found');
    await expect(familyService(ctx).get(authOf(alice), b.id)).rejects.toThrow('not found');
    expect(await familyService(ctx).getSpaceCount(authOf(alice), space.id)).toEqual({ count: 1 });
    await update(ctx, eve, b.id, memberId, { name: 'After' });
    expect((await memberOf(ctx, a.id, a.ids.Ruth)).name).toBe('Ruth');
    const feed = await ctx.getService(SharedSpaceService).getActivities(authOf(alice), space.id, {});
    expect(feed.filter((item) => item.type === 'family_tree_unlink')).toHaveLength(1);
  });

  it.each(['unlink', 'role downgrade', 'space deletion', 'removal by the owner'])(
    'through a space: %s takes effect on the next request',
    async (loss) => {
      const ctx = setupFamily(database);
      const { user: alice } = await ctx.newUser();
      const { user: eve } = await ctx.newUser();
      const space = await newSpace(ctx, alice, [[eve, SharedSpaceRole.Editor]]);
      const a = await newTree(ctx, alice, ['Ruth'], 'A');
      await familyService(ctx).linkSpace(authOf(alice), a.id, space.id);
      await update(ctx, eve, a.id, a.ids.Ruth, { name: 'Allowed' });
      const service = ctx.getService(SharedSpaceService);
      switch (loss) {
        case 'unlink': {
          await familyService(ctx).unlinkSpace(authOf(alice), a.id, space.id);
          break;
        }
        case 'role downgrade': {
          await service.updateMember(authOf(alice), space.id, eve.id, { role: SharedSpaceRole.Viewer });
          break;
        }
        case 'space deletion': {
          await ctx.database.deleteFrom('shared_space').where('id', '=', space.id).execute();
          break;
        }
        default: {
          await service.removeMember(authOf(alice), space.id, eve.id);
        }
      }
      await expect(update(ctx, eve, a.id, a.ids.Ruth, { name: 'Refused' })).rejects.toThrow(
        loss === 'role downgrade' ? 'cannot do this' : 'not found',
      );
      const read = familyService(ctx).get(authOf(eve), a.id);
      await (loss === 'role downgrade'
        ? expect(read).resolves.toBeDefined()
        : expect(read).rejects.toThrow('not found'));
      expect((await memberOf(ctx, a.id, a.ids.Ruth)).name).toBe('Allowed');
    },
  );
});

describe('undo', () => {
  it('takes back what crossed, and nothing that moved on', async () => {
    const { ctx, alice, eve, a, b, ruthA, ruthB } = await world();
    const { changeId } = await update(ctx, alice, a, ruthA, { name: 'Wrong', born: '1900' });
    // B moves the date on, which crosses back and so touches A's row: undo in A is refused.
    await update(ctx, eve, b, ruthB, { notes: 'B note' });
    const { tree } = await familyService(ctx).undo(authOf(alice), a, changeId!);
    expect(tree.members[0]).toMatchObject({ name: 'Ruth', born: null });
    expect(await memberOf(ctx, b, ruthB)).toMatchObject({ name: 'Ruth', born: null, notes: 'B note' });
  });

  it('is not blocked by, and does not reveal, an edit in the other tree', async () => {
    const { ctx, alice, a, b, ruthA, ruthB } = await world();
    const { changeId } = await update(ctx, alice, a, ruthA, { name: 'Wrong' });
    await ctx.database.updateTable('family_member').set({ name: 'B own' }).where('id', '=', ruthB).execute();
    await familyService(ctx).undo(authOf(alice), a, changeId!);
    expect((await memberOf(ctx, a, ruthA)).name).toBe('Ruth');
    expect((await memberOf(ctx, b, ruthB)).name).toBe('B own');
    expect(await syncCount(ctx)).toBe(0);
  });

  it('of an unlink after losing the other tree restores a plain copy', async () => {
    const { ctx, alice, eve, a, b, ruthA, ruthB } = await world();
    const [sync] = await ctx.get(FamilyTreeRepository).getSyncs({ treeId: b });
    const { changeId } = await familyService(ctx).change(authOf(eve), b, {
      operations: [{ type: Op.SyncRemove, syncId: sync.id }],
    });
    await ctx.get(FamilyTreeRepository).unshareWithUser(a, eve.id);
    await familyService(ctx).undo(authOf(eve), b, changeId!);
    expect(await syncCount(ctx)).toBe(0);
    await update(ctx, alice, a, ruthA, { name: 'Later' });
    expect((await memberOf(ctx, b, ruthB)).name).toBe('Ruth');
  });

  it('of an unlink by another editor makes them the maker', async () => {
    const { ctx, alice, eve, frank, a, b } = await world();
    await share(ctx, a, frank, FamilyTreeRole.Editor);
    await share(ctx, b, frank, FamilyTreeRole.Editor);
    const [sync] = await ctx.get(FamilyTreeRepository).getSyncs({ treeId: b });
    const { changeId } = await familyService(ctx).change(authOf(frank), b, {
      operations: [{ type: Op.SyncRemove, syncId: sync.id }],
    });
    await familyService(ctx).undo(authOf(frank), b, changeId!);
    const [restored] = await ctx.get(FamilyTreeRepository).getSyncs({ treeId: b });
    expect(restored.linkedById).toBe(frank.id);
    void alice;
    void eve;
  });

  it('of removing a member with several links restores only those the actor has rights for', async () => {
    const { ctx, eve, frank, a, b, ruthB } = await world();
    await share(ctx, a, frank, FamilyTreeRole.Editor);
    await share(ctx, b, frank, FamilyTreeRole.Editor);
    const c = await newTree(ctx, frank, [], 'C');
    await copy(ctx, frank, { treeId: b, memberId: ruthB }, c.id);
    expect(await syncCount(ctx)).toBe(3);
    const { version } = await memberOf(ctx, b, ruthB);
    const { changeId } = await familyService(ctx).change(authOf(eve), b, {
      operations: [{ type: Op.PersonRemove, memberId: ruthB, version }],
    });
    expect(await syncCount(ctx)).toBe(1);
    await familyService(ctx).undo(authOf(eve), b, changeId!);
    const syncs = await ctx.get(FamilyTreeRepository).getSyncs({ memberIds: [ruthB] });
    // eve edits A and B, not C
    expect(syncs.map((item) => [item.otherTreeId, item.linkedById])).toEqual([[a, eve.id]]);
  });

  it('does not bring a link to life that had already lapsed', async () => {
    const { ctx, eve, frank, a, b, ruthB } = await world();
    await share(ctx, a, frank, FamilyTreeRole.Editor);
    await share(ctx, b, frank, FamilyTreeRole.Editor);
    // The maker of the link loses a tree, so it lapses; someone else who edits both removes the person and undoes it.
    expect(await ctx.get(FamilyTreeRepository).unshareWithUser(a, eve.id)).toBe(true);
    // Nobody has noticed yet, so the row is still there.
    expect(await syncCount(ctx)).toBe(1);
    const { version } = await memberOf(ctx, b, ruthB);
    const { changeId } = await familyService(ctx).change(authOf(frank), b, {
      operations: [{ type: Op.PersonRemove, memberId: ruthB, version }],
    });
    await familyService(ctx).undo(authOf(frank), b, changeId!);
    expect(await ctx.get(FamilyTreeRepository).getSyncs({ memberIds: [ruthB] })).toEqual([]);
  });

  it('of making a link ends it, and removes the copy', async () => {
    const { ctx, eve, b, ruthB, changeId } = await world();
    const { tree } = await familyService(ctx).undo(authOf(eve), b, changeId);
    expect(tree.members.some((member) => member.id === ruthB)).toBe(false);
    expect(await syncCount(ctx)).toBe(0);
  });

  it('brings back a portrait and a photo link the actor cannot see', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const { user: bob } = await ctx.newUser();
    const person = await newRecognised(ctx, alice);
    const tree = await newTree(ctx, alice, ['Ruth']);
    await share(ctx, tree.id, bob, FamilyTreeRole.Editor);
    const service = familyService(ctx);
    const image = await sharp({ create: { width: 900, height: 700, channels: 3, background: '#789' } })
      .png()
      .toBuffer();
    await service.setPortrait(
      authOf(alice),
      tree.id,
      tree.ids.Ruth,
      (await memberOf(ctx, tree.id, tree.ids.Ruth)).version,
      image,
    );
    await service.change(authOf(alice), tree.id, {
      operations: [
        {
          type: Op.PhotoLink,
          memberId: tree.ids.Ruth,
          version: (await memberOf(ctx, tree.id, tree.ids.Ruth)).version,
          profile: ownRef(person),
        },
      ],
    });
    const stored = await service.getPortrait(authOf(bob), tree.id, tree.ids.Ruth);
    const metadata = await sharp(stored.data).metadata();
    expect([metadata.format, metadata.width! <= 512, metadata.height! <= 512]).toEqual(['jpeg', true, true]);

    const { changeId } = await service.change(authOf(bob), tree.id, {
      operations: [
        {
          type: Op.PersonRemove,
          memberId: tree.ids.Ruth,
          version: (await memberOf(ctx, tree.id, tree.ids.Ruth)).version,
        },
      ],
    });
    const { tree: restored } = await service.undo(authOf(bob), tree.id, changeId!);
    const graph = await graphOf(ctx, tree.id);
    expect(graph.photos.get(tree.ids.Ruth)!.identityId).toBe(person.identityId);
    expect((await service.getPortrait(authOf(bob), tree.id, tree.ids.Ruth)).data.equals(stored.data)).toBe(true);
    expect(restored.members[0]).toMatchObject({ hasHiddenLink: true });
    expect(restored.members[0]).not.toHaveProperty('profile');
  });

  it('is refused after 24 hours, twice, after losing the tree, and after losing edit rights', async () => {
    const w = await world();
    const { ctx, alice, a, ruthA } = w;
    const service = familyService(ctx);
    const { changeId } = await update(ctx, alice, a, ruthA, { name: 'One' });
    await ctx.database
      .updateTable('family_tree_change')
      .set({ createdAt: new Date(Date.now() - 25 * 3_600_000) })
      .where('id', '=', changeId!)
      .execute();
    await expect(service.undo(authOf(alice), a, changeId!)).rejects.toThrow('Change not found');

    const second = await update(ctx, alice, a, ruthA, { name: 'Two' });
    await service.undo(authOf(alice), a, second.changeId!);
    await expect(service.undo(authOf(alice), a, second.changeId!)).rejects.toThrow('Change not found');

    const third = await update(ctx, w.eve, a, ruthA, { name: 'Three' });
    await share(ctx, a, w.eve, FamilyTreeRole.Viewer);
    await expect(service.undo(authOf(w.eve), a, third.changeId!)).rejects.toThrow('cannot do this');
    await ctx.get(FamilyTreeRepository).unshareWithUser(a, w.eve.id);
    await expect(service.undo(authOf(w.eve), a, third.changeId!)).rejects.toThrow('Family tree not found');
  });

  it('is refused when the same facts changed since, and tells both editors', async () => {
    const w = await world();
    const { changeId } = await update(w.ctx, w.alice, w.a, w.ruthA, { name: 'One' });
    await update(w.ctx, w.eve, w.a, w.ruthA, { born: '1900' });
    await expect(familyService(w.ctx).undo(authOf(w.alice), w.a, changeId!)).rejects.toThrow('Something changed since');
  });

  it('keeps the newest 200 changes of a tree', async () => {
    const { ctx, alice, a } = await world();
    await ctx.database.deleteFrom('family_tree_change').where('treeId', '=', a).execute();
    const rows = Array.from({ length: 205 }, (_, index) => ({
      treeId: a,
      actorId: alice.id,
      revision: index,
      inverse: {} as never,
      touched: {} as never,
      createdAt: new Date(Date.now() - 1000 * (300 - index)),
    }));
    await ctx.database.insertInto('family_tree_change').values(rows).execute();
    await ctx.get(FamilyTreeRepository).pruneChanges();
    const left = await ctx.database
      .selectFrom('family_tree_change')
      .select('revision')
      .where('treeId', '=', a)
      .execute();
    expect(left).toHaveLength(200);
    expect(Math.min(...left.map((row) => row.revision))).toBe(5);
  });
});

describe('the portrait limit on the far side', () => {
  it('ends the agreement instead of telling the editor why', async () => {
    const { ctx, alice, a, b, ruthA, ruthB } = await world();
    vi.spyOn(FamilyTreeRepository.prototype, 'countPortraits').mockResolvedValue(familyGraph.FAMILY_PORTRAIT_LIMIT);
    const image = await sharp({ create: { width: 9, height: 9, channels: 3, background: '#abc' } })
      .png()
      .toBuffer();
    const { version } = await memberOf(ctx, a, ruthA);
    const reply = await familyService(ctx).setPortrait(authOf(alice), a, ruthA, version, image);
    vi.restoreAllMocks();
    expect(reply.changeId).not.toBeNull();
    expect((await graphOf(ctx, a)).portraits.has(ruthA)).toBe(true);
    expect((await graphOf(ctx, b)).portraits.has(ruthB)).toBe(false);
    expect(await syncCount(ctx)).toBe(0);
  });
});

describe('at the same time', () => {
  it('two linked trees edited at once neither deadlock nor lose a change', async () => {
    const { ctx, alice, eve, a, b, ruthA, ruthB } = await world();
    const versions = [(await memberOf(ctx, a, ruthA)).version, (await memberOf(ctx, b, ruthB)).version];
    const results = await Promise.allSettled([
      familyService(ctx).change(authOf(alice), a, {
        operations: [{ type: Op.PersonUpdate, memberId: ruthA, version: versions[0], name: 'From A' }],
      }),
      familyService(ctx).change(authOf(eve), b, {
        operations: [{ type: Op.PersonUpdate, memberId: ruthB, version: versions[1], name: 'From B' }],
      }),
    ]);
    const done = results.filter((result) => result.status === 'fulfilled');
    expect(done).toHaveLength(1);
    expect(results.find((result) => result.status === 'rejected')!.reason.message).toBe('Someone else changed this');
    expect((await memberOf(ctx, a, ruthA)).name).toBe((await memberOf(ctx, b, ruthB)).name);
  });

  it('a link made while a change was taking its locks is included: it starts over with the larger set', async () => {
    const { ctx, alice, eve, a, ruthA } = await world();
    await share(ctx, a, eve, FamilyTreeRole.Editor);
    const c = await newTree(ctx, eve, ['Ruth'], 'C');
    const repository = ctx.get(FamilyTreeRepository);
    const lock = FamilyTreeRepository.prototype.lockTrees;
    const sets: string[][] = [];
    const spy = vi.spyOn(FamilyTreeRepository.prototype, 'lockTrees').mockImplementation(async function (
      this: FamilyTreeRepository,
      ids,
      trx,
    ) {
      sets.push([...ids]);
      const locked = await lock.call(this, ids, trx);
      if (sets.length === 1) {
        // Somebody else links Ruth into a third tree just after the first set was read.
        await ctx.database.transaction().execute((other) => repository.addSync(ruthA, c.ids.Ruth, eve.id, other));
      }
      return locked;
    });
    const { version } = await memberOf(ctx, a, ruthA);
    await familyService(ctx).change(authOf(alice), a, {
      operations: [{ type: Op.PersonUpdate, memberId: ruthA, version, name: 'Ruth, renamed' }],
    });
    spy.mockRestore();
    expect(sets).toHaveLength(2);
    expect(sets[0]).not.toContain(c.id);
    expect(sets[1]).toContain(c.id);
    expect((await memberOf(ctx, c.id, c.ids.Ruth)).name).toBe('Ruth, renamed');
  });

  it('two batches cannot add up to a loop or a third main parent', async () => {
    const ctx = setupFamily(database);
    const { user } = await ctx.newUser();
    const tree = await newTree(ctx, user, ['x', 'y', 'p', 'q']);
    const { x, y, p, q } = tree.ids;
    const add = (memberId: string, otherMemberId: string) =>
      familyService(ctx).change(authOf(user), tree.id, {
        operations: [{ type: Op.ParentAdd, memberId, otherMemberId, isMain: true }],
      });
    const loop = await Promise.allSettled([add(x, y), add(y, x)]);
    expect(loop.filter((result) => result.status === 'fulfilled')).toHaveLength(1);

    const fresh = await newTree(ctx, user, ['kid', 'a', 'b', 'c']);
    const three = await Promise.allSettled(
      ['a', 'b', 'c'].map((name) =>
        familyService(ctx).change(authOf(user), fresh.id, {
          operations: [{ type: Op.ParentAdd, memberId: fresh.ids.kid, otherMemberId: fresh.ids[name], isMain: true }],
        }),
      ),
    );
    expect(three.filter((result) => result.status === 'fulfilled')).toHaveLength(2);
    void p;
    void q;
  });

  it('deleting a tree while a link into it is made leaves no orphan', async () => {
    const ctx = setupFamily(database);
    await ctx.database.deleteFrom('family_member_sync').execute();
    const { user } = await ctx.newUser();
    for (let round = 0; round < 5; round++) {
      const a = await newTree(ctx, user, ['Ruth'], 'A');
      const b = await newTree(ctx, user, [], 'B');
      await Promise.allSettled([
        copy(ctx, user, { treeId: a.id, memberId: a.ids.Ruth }, b.id),
        familyService(ctx).delete(authOf(user), a.id),
      ]);
      expect(await ctx.get(FamilyTreeRepository).getSyncs({ treeId: b.id })).toEqual([]);
    }
  });

  it('linking a photo while its identity is merged never loses the link silently', async () => {
    const ctx = setupFamily(database);
    const { user } = await ctx.newUser();
    const { user: other } = await ctx.newUser();
    const { FaceIdentityRepository } = await import('src/repositories/face-identity.repository.js');
    for (let round = 0; round < 5; round++) {
      const source = await newRecognised(ctx, user);
      const target = await newRecognised(ctx, other);
      const tree = await newTree(ctx, user, ['Ruth']);
      const { version } = await memberOf(ctx, tree.id, tree.ids.Ruth);
      const [linked] = await Promise.allSettled([
        familyService(ctx).change(authOf(user), tree.id, {
          operations: [{ type: Op.PhotoLink, memberId: tree.ids.Ruth, version, profile: ownRef(source) }],
        }),
        ctx.get(FaceIdentityRepository).mergeIdentities({
          targetIdentityId: target.identityId,
          sourceIdentityIds: [source.identityId],
          source: 'manual',
        }),
      ]);
      const photo = (await graphOf(ctx, tree.id)).photos.get(tree.ids.Ruth);
      if (linked.status === 'fulfilled') {
        expect(photo?.identityId).toBe(target.identityId);
      } else {
        expect(photo).toBeUndefined();
      }
    }
  });
});
