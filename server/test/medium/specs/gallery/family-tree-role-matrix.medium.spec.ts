/* eslint-disable unicorn/no-await-expression-member, unicorn/no-nonstandard-builtin-properties -- one-line reads of a reply, and helpers kept beside the tests that use them; Reflect comes from reflect-metadata */
/**
Family trees: ROLE matrix (CLAUDE.md rule 7, specs/2026-11-29-family-trees-design.md "Who can do what").

Every actor × feature switch × every controller route and every change operation type, against the real service and
database. Routes come from the controller's metadata and operations from the enum, so a new one fails until it has a
row. Expected values are the truth table below; the production role resolver is not imported. After a refusal every
family row in the database is unchanged.

Mutation-checked: see the list at the end of the file.
*/
import { METHOD_METADATA } from '@nestjs/common/constants';
import { Kysely } from 'kysely';
import { randomUUID } from 'node:crypto';
import sharp from 'sharp';
import { FamilyTreeController } from 'src/gallery/controllers/family-tree.controller.js';
import type { FamilyOperationDto } from 'src/gallery/dtos/family-tree.dto.js';
import { FamilyTreeRole, FamilyOperationType as Op, SharedSpaceRole } from 'src/gallery/enum.js';
import { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';
import { DB } from 'src/schema/index.js';
import {
  authOf,
  dumpFamily,
  familyController,
  familyService,
  newRecognised,
  newSpace,
  newTree,
  outcomeOf,
  ownRef,
  setFeature,
  setupFamily,
  share,
  type FamilyCtx,
  type TestUser,
} from 'test/gallery/family-tree.js';
import { getKyselyDB } from 'test/utils.js';

/** Effective role on the tree, and role in the space it is linked to (S1). */
type Expected = {
  role: 'owner' | 'editor' | 'viewer' | 'none';
  s1: 'owner' | 'editor' | 'viewer' | 'none';
  direct?: true;
};

const ACTORS = {
  owner: { role: 'owner', s1: 'none' },
  'owner who left the space': { role: 'owner', s1: 'none' },
  'direct viewer': { role: 'viewer', s1: 'none', direct: true },
  'direct editor': { role: 'editor', s1: 'none', direct: true },
  'space viewer': { role: 'viewer', s1: 'viewer' },
  'space editor': { role: 'editor', s1: 'editor' },
  'space creator': { role: 'editor', s1: 'owner' },
  'space co-owner': { role: 'editor', s1: 'owner' },
  'direct viewer and space editor': { role: 'editor', s1: 'editor', direct: true },
  'viewer here, editor in a second linked space': { role: 'editor', s1: 'viewer' },
  'viewer promoted to editor': { role: 'editor', s1: 'editor' },
  'editor demoted to viewer': { role: 'viewer', s1: 'viewer' },
  'editor of an ownerless tree': { role: 'editor', s1: 'none', direct: true },
  'editor here, with a link they cannot follow': { role: 'editor', s1: 'none', direct: true },
  'maker of a link who lost the other tree': { role: 'editor', s1: 'none', direct: true },
  'removed space member': { role: 'none', s1: 'none' },
  'removed direct share': { role: 'none', s1: 'none' },
  'member of a space it was unlinked from': { role: 'none', s1: 'none' },
  'non-member': { role: 'none', s1: 'none' },
  'server admin': { role: 'none', s1: 'none' },
  'partner of the owner': { role: 'none', s1: 'none' },
  'shared-album member of the owner': { role: 'none', s1: 'none' },
} satisfies Record<string, Expected>;
type Actor = keyof typeof ACTORS;

const buildWorld = async (ctx: FamilyCtx, label: Actor) => {
  const newUser = async (isAdmin = false): Promise<TestUser> => (await ctx.newUser({ isAdmin })).user;
  const owner = await newUser();
  const host = await newUser();
  const other = await newUser();
  const outsider = await newUser();
  let actor: TestUser = await newUser(label === 'server admin');
  if (label === 'owner' || label === 'owner who left the space') {
    actor = owner;
  } else if (label === 'space creator') {
    actor = host;
  }

  const s1 = await newSpace(ctx, host, [], 'S1');
  const s2 = await newSpace(ctx, host, [], 'S2');
  const formerSpace = await newSpace(ctx, other, [], 'Former');
  // Where the actor may always link: they are an Editor there.
  const mine = await newSpace(ctx, other, [[actor, SharedSpaceRole.Editor]], 'Mine');

  const tree = await newTree(ctx, owner, ['a', 'b', 'c', 'gone']);
  const service = familyService(ctx);
  const partnershipId = randomUUID();
  await service.change(authOf(owner), tree.id, {
    operations: [
      { type: Op.ParentAdd, memberId: tree.ids.b, otherMemberId: tree.ids.a },
      { type: Op.PartnershipAdd, partnershipId, memberId: tree.ids.a, otherMemberId: tree.ids.c },
    ],
  });
  const placeholderId = randomUUID();
  const siblings = [randomUUID(), randomUUID()];
  await service.change(authOf(owner), tree.id, {
    operations: [
      { type: Op.PersonAdd, memberId: placeholderId, isPlaceholder: true },
      ...siblings.map((memberId): FamilyOperationDto => ({ type: Op.PersonAdd, memberId, name: 'sibling' })),
      ...siblings.map((memberId): FamilyOperationDto => ({
        type: Op.ParentAdd,
        memberId,
        otherMemberId: placeholderId,
      })),
    ],
  });

  const repository = ctx.get(FamilyTreeRepository);
  await repository.linkSpace(tree.id, s1.id, owner.id);
  await repository.linkSpace(tree.id, s2.id, owner.id);
  const join = (spaceId: string, role: SharedSpaceRole) =>
    ctx.newSharedSpaceMember({ spaceId, userId: actor.id, role });
  const setRole = (role: SharedSpaceRole) =>
    ctx.database
      .updateTable('shared_space_member')
      .set({ role })
      .where('spaceId', '=', s1.id)
      .where('userId', '=', actor.id)
      .execute();

  switch (label) {
    case 'direct viewer': {
      await share(ctx, tree.id, actor, FamilyTreeRole.Viewer);
      break;
    }
    case 'direct editor': {
      await share(ctx, tree.id, actor, FamilyTreeRole.Editor);
      break;
    }
    case 'editor of an ownerless tree': {
      await share(ctx, tree.id, actor, FamilyTreeRole.Editor);
      await ctx.database.updateTable('family_tree').set({ ownerId: null }).where('id', '=', tree.id).execute();
      break;
    }
    case 'space viewer': {
      await join(s1.id, SharedSpaceRole.Viewer);
      break;
    }
    case 'space editor': {
      await join(s1.id, SharedSpaceRole.Editor);
      break;
    }
    case 'space co-owner': {
      await join(s1.id, SharedSpaceRole.Owner);
      break;
    }
    case 'direct viewer and space editor': {
      await share(ctx, tree.id, actor, FamilyTreeRole.Viewer);
      await join(s1.id, SharedSpaceRole.Editor);
      break;
    }
    case 'viewer here, editor in a second linked space': {
      await join(s1.id, SharedSpaceRole.Viewer);
      await join(s2.id, SharedSpaceRole.Editor);
      break;
    }
    case 'viewer promoted to editor': {
      await join(s1.id, SharedSpaceRole.Viewer);
      await setRole(SharedSpaceRole.Editor);
      break;
    }
    case 'editor demoted to viewer': {
      await join(s1.id, SharedSpaceRole.Editor);
      await setRole(SharedSpaceRole.Viewer);
      break;
    }
    case 'removed space member': {
      await join(s1.id, SharedSpaceRole.Editor);
      await ctx.database
        .deleteFrom('shared_space_member')
        .where('spaceId', '=', s1.id)
        .where('userId', '=', actor.id)
        .execute();
      break;
    }
    case 'removed direct share': {
      await share(ctx, tree.id, actor, FamilyTreeRole.Editor);
      await repository.unshareWithUser(tree.id, actor.id);
      break;
    }
    case 'member of a space it was unlinked from': {
      await join(formerSpace.id, SharedSpaceRole.Owner);
      await repository.linkSpace(tree.id, formerSpace.id, owner.id);
      await repository.unlinkSpace(tree.id, formerSpace.id);
      break;
    }
    case 'owner who left the space': {
      // The tree was in a space they belonged to, and went out of it with them.
      await join(formerSpace.id, SharedSpaceRole.Editor);
      await repository.linkSpace(tree.id, formerSpace.id, owner.id);
      await ctx.database
        .deleteFrom('shared_space_member')
        .where('spaceId', '=', formerSpace.id)
        .where('userId', '=', actor.id)
        .execute();
      await repository.unlinkOwnedFromSpace(formerSpace.id, owner.id, ctx.database);
      break;
    }
    case 'editor here, with a link they cannot follow':
    case 'maker of a link who lost the other tree': {
      await share(ctx, tree.id, actor, FamilyTreeRole.Editor);
      const elsewhere = await newTree(ctx, outsider, ['a elsewhere'], 'Elsewhere');
      const isMaker = label === 'maker of a link who lost the other tree';
      const maker = isMaker ? actor : outsider;
      // Edits both trees when the link is made; the actor then loses the other one.
      await share(ctx, isMaker ? elsewhere.id : tree.id, maker, FamilyTreeRole.Editor);
      await ctx.database
        .transaction()
        .execute((trx) => repository.addSync(tree.ids.a, elsewhere.ids['a elsewhere'], maker.id, trx));
      if (isMaker) {
        await repository.unshareWithUser(elsewhere.id, actor.id);
      }
      break;
    }
    case 'partner of the owner': {
      await ctx.newPartner({ sharedById: owner.id, sharedWithId: actor.id });
      break;
    }
    case 'shared-album member of the owner': {
      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      await ctx.newAlbumUser({ albumId: album.id, userId: actor.id, role: 'editor' as never });
      break;
    }
    default: {
      break;
    }
  }

  // Something of the actor's own to copy from.
  const own = await newTree(ctx, actor, ['Ancestor'], 'Own');
  const recognised = await newRecognised(ctx, actor, { name: 'Me' });
  const change = await service
    .change(authOf(owner === actor || label !== 'editor of an ownerless tree' ? owner : actor), tree.id, {
      operations: [{ type: Op.PersonAdd, memberId: randomUUID(), name: 'undone' }],
    })
    .catch(() => ({ changeId: null }));
  const graph = await repository.loadGraph(tree.id);
  return {
    owner,
    host,
    outsider,
    actor,
    s1,
    mine,
    tree,
    own,
    partnershipId,
    placeholderId,
    recognised,
    graph,
    changeId: change.changeId ?? randomUUID(),
    isOwnChange: actor === owner || label === 'editor of an ownerless tree',
  };
};
type World = Awaited<ReturnType<typeof buildWorld>>;

const OPERATIONS: Record<Op, (world: World) => FamilyOperationDto> = {
  [Op.PersonAdd]: () => ({ type: Op.PersonAdd, memberId: randomUUID(), name: 'new' }),
  [Op.PersonUpdate]: ({ tree, graph }) => ({
    type: Op.PersonUpdate,
    memberId: tree.ids.a,
    version: graph.members.get(tree.ids.a)!.version,
    name: 'renamed',
  }),
  [Op.PersonRemove]: ({ tree, graph }) => ({
    type: Op.PersonRemove,
    memberId: tree.ids.gone,
    version: graph.members.get(tree.ids.gone)!.version,
  }),
  [Op.PlaceholderTake]: ({ tree, placeholderId }) => ({
    type: Op.PlaceholderTake,
    memberId: tree.ids.gone,
    otherMemberId: placeholderId,
  }),
  [Op.PartnershipAdd]: ({ tree }) => ({
    type: Op.PartnershipAdd,
    partnershipId: randomUUID(),
    memberId: tree.ids.b,
    otherMemberId: tree.ids.gone,
  }),
  [Op.PartnershipUpdate]: ({ partnershipId, graph }) => ({
    type: Op.PartnershipUpdate,
    partnershipId,
    version: graph.partnerships.get(partnershipId)!.version,
    startDate: '1990',
  }),
  [Op.PartnershipRemove]: ({ partnershipId, graph }) => ({
    type: Op.PartnershipRemove,
    partnershipId,
    version: graph.partnerships.get(partnershipId)!.version,
  }),
  [Op.ParentAdd]: ({ tree }) => ({ type: Op.ParentAdd, memberId: tree.ids.b, otherMemberId: tree.ids.c }),
  [Op.ParentUpdate]: ({ tree, graph }) => ({
    type: Op.ParentUpdate,
    memberId: tree.ids.b,
    otherMemberId: tree.ids.a,
    version: graph.parents.get(`${tree.ids.b}:${tree.ids.a}`)!.version,
    kind: 'adoptive' as never,
  }),
  [Op.ParentRemove]: ({ tree, graph }) => ({
    type: Op.ParentRemove,
    memberId: tree.ids.b,
    otherMemberId: tree.ids.a,
    version: graph.parents.get(`${tree.ids.b}:${tree.ids.a}`)!.version,
  }),
  [Op.MainParentsSet]: ({ tree }) => ({
    type: Op.MainParentsSet,
    memberId: tree.ids.b,
    expectedParentIds: [tree.ids.a],
    parentIds: [tree.ids.c],
  }),
  [Op.OpeningSet]: ({ tree }) => ({ type: Op.OpeningSet, memberId: tree.ids.a }),
  [Op.PhotoLink]: ({ tree, graph, recognised }) => ({
    type: Op.PhotoLink,
    memberId: tree.ids.a,
    version: graph.members.get(tree.ids.a)!.version,
    profile: ownRef(recognised),
  }),
  [Op.PhotoUnlink]: ({ tree, graph }) => ({
    type: Op.PhotoUnlink,
    memberId: tree.ids.a,
    version: graph.members.get(tree.ids.a)!.version,
  }),
  [Op.Copy]: ({ own }) => ({
    type: Op.Copy,
    memberId: randomUUID(),
    sourceTreeId: own.id,
    sourceMemberId: own.ids.Ancestor,
    link: true,
  }),
  // There is no agreement to end, which an editor learns as a conflict.
  [Op.SyncRemove]: () => ({ type: Op.SyncRemove, syncId: randomUUID() }),
};

type Route = { call: (controller: FamilyTreeController, world: World) => unknown; expected: (cell: Cell) => string };
type Cell = Expected & { isOwnChange: boolean };

const open = ({ role }: Cell) => (role === 'none' ? '404' : 'ok');
const edit = ({ role }: Cell) => (role === 'none' ? '404' : role === 'viewer' ? '403' : 'ok');
const own = ({ role }: Cell) => (role === 'none' ? '404' : role === 'owner' ? 'ok' : '403');
const always = () => 'ok';

const portrait = await sharp({ create: { width: 8, height: 8, channels: 3, background: '#888' } })
  .png()
  .toBuffer();
const response = () => ({ set: vitest.fn().mockReturnThis(), send: vitest.fn() }) as never;
const auth = (world: World) => authOf(world.actor);

const ROUTES: Record<string, Route> = {
  getFamilyTrees: {
    call: async (c, w) => {
      const trees = await c.getFamilyTrees(auth(w), {});
      if (trees.every((tree) => tree.id !== w.tree.id)) {
        // not listed counts as not found
        await c.getFamilyTree(auth(w), { id: w.tree.id });
      }
    },
    expected: open,
  },
  createFamilyTree: { call: (c, w) => c.createFamilyTree(auth(w), { name: 'New' }), expected: always },
  getFamilyTreeSpaceCount: {
    call: (c, w) => c.getFamilyTreeSpaceCount(auth(w), { spaceId: w.s1.id }),
    expected: ({ s1 }) => (s1 === 'none' ? '404' : 'ok'),
  },
  getFamilySelf: { call: (c, w) => c.getFamilySelf(auth(w)), expected: always },
  setFamilySelf: { call: (c, w) => c.setFamilySelf(auth(w), { profile: ownRef(w.recognised) }), expected: always },
  clearFamilySelf: { call: (c, w) => c.clearFamilySelf(auth(w)), expected: always },
  getFamilyTree: { call: (c, w) => c.getFamilyTree(auth(w), { id: w.tree.id }), expected: open },
  updateFamilyTree: { call: (c, w) => c.updateFamilyTree(auth(w), { id: w.tree.id }, { name: 'N' }), expected: own },
  deleteFamilyTree: { call: (c, w) => c.deleteFamilyTree(auth(w), { id: w.tree.id }), expected: own },
  changeFamilyTree: {
    call: (c, w) => c.changeFamilyTree(auth(w), { id: w.tree.id }, { operations: [OPERATIONS[Op.PersonAdd](w)] }),
    expected: edit,
  },
  undoFamilyTreeChange: {
    call: (c, w) => c.undoFamilyTreeChange(auth(w), { id: w.tree.id, changeId: w.changeId }),
    // Only the person who made a change can undo it.
    expected: (cell) => (edit(cell) === 'ok' && !cell.isOwnChange ? '404' : edit(cell)),
  },
  getFamilyTreePeople: { call: (c, w) => c.getFamilyTreePeople(auth(w), { id: w.tree.id }, {}), expected: edit },
  getFamilyTreeCandidates: {
    call: (c, w) => c.getFamilyTreeCandidates(auth(w), { id: w.tree.id }, { query: 'A' }),
    expected: edit,
  },
  shareFamilyTreeWithUser: {
    call: (c, w) =>
      c.shareFamilyTreeWithUser(auth(w), { id: w.tree.id, userId: w.outsider.id }, { role: FamilyTreeRole.Viewer }),
    expected: own,
  },
  unshareFamilyTreeWithUser: {
    // Leaving: only someone with a direct share can.
    call: (c, w) => c.unshareFamilyTreeWithUser(auth(w), { id: w.tree.id, userId: w.actor.id }),
    expected: ({ direct }) => (direct ? 'ok' : '404'),
  },
  linkFamilyTreeToSpace: {
    call: (c, w) => c.linkFamilyTreeToSpace(auth(w), { id: w.tree.id, spaceId: w.mine.id }),
    expected: own,
  },
  unlinkFamilyTreeFromSpace: {
    call: (c, w) => c.unlinkFamilyTreeFromSpace(auth(w), { id: w.tree.id, spaceId: w.s1.id }),
    expected: ({ role, s1 }) =>
      role === 'none' ? '404' : role === 'owner' ? 'ok' : s1 === 'none' ? '404' : s1 === 'viewer' ? '403' : 'ok',
  },
  getFamilyMemberPortrait: {
    // There is none: a 404 that says so, after the role check.
    call: async (c, w) => {
      try {
        await c.getFamilyMemberPortrait(auth(w), { id: w.tree.id, memberId: w.tree.ids.a }, response());
      } catch (error) {
        if ((error as Error).message !== 'Portrait not found') {
          throw error;
        }
      }
    },
    expected: open,
  },
  uploadFamilyMemberPortrait: {
    call: (c, w) =>
      c.uploadFamilyMemberPortrait(
        auth(w),
        { id: w.tree.id, memberId: w.tree.ids.a },
        { version: w.graph.members.get(w.tree.ids.a)!.version },
        { buffer: portrait } as never,
      ),
    expected: edit,
  },
  deleteFamilyMemberPortrait: {
    call: (c, w) =>
      c.deleteFamilyMemberPortrait(
        auth(w),
        { id: w.tree.id, memberId: w.tree.ids.a },
        { version: w.graph.members.get(w.tree.ids.a)!.version },
      ),
    expected: edit,
  },
};

const OPERATION_ROUTES: Record<string, Route> = Object.fromEntries(
  Object.entries(OPERATIONS).map(([type, build]) => [
    `change: ${type}`,
    {
      call: (c: FamilyTreeController, w: World) =>
        c.changeFamilyTree(auth(w), { id: w.tree.id }, { operations: [build(w)] }),
      expected: (cell: Cell) => (type === Op.SyncRemove && edit(cell) === 'ok' ? '409' : edit(cell)),
    },
  ]),
);
const ALL = { ...ROUTES, ...OPERATION_ROUTES };

let database: Kysely<DB>;
const grid: Record<string, Record<string, string>> = {};

beforeAll(async () => {
  database = await getKyselyDB();
});

describe('family tree role matrix', () => {
  it('covers every route and every operation', () => {
    const routes = Object.getOwnPropertyNames(FamilyTreeController.prototype).filter((name) =>
      Reflect.hasMetadata(METHOD_METADATA, (FamilyTreeController.prototype as never)[name]),
    );
    expect(Object.keys(ROUTES).toSorted()).toEqual(routes.toSorted());
    expect(Object.keys(OPERATIONS).toSorted()).toEqual(Object.values(Op).toSorted());
  });

  it.each(Object.keys(ACTORS) as Actor[])('%s', { timeout: 240_000 }, async (label) => {
    const row: Record<string, string> = {};
    for (const [name, route] of Object.entries(ALL)) {
      const ctx = setupFamily(database);
      await setFeature(ctx, true);
      const world = await buildWorld(ctx, label);
      const before = await dumpFamily(ctx);
      const outcome = await outcomeOf(() => route.call(familyController(ctx), world));
      row[name] = outcome;
      expect(outcome, `${label} / ${name}`).toBe(route.expected({ ...ACTORS[label], isOwnChange: world.isOwnChange }));
      if (outcome !== 'ok') {
        expect(await dumpFamily(ctx), `${label} / ${name} wrote something`).toEqual(before);
      }
    }
    grid[label] = row;
  });

  it.each(Object.keys(ACTORS) as Actor[])(
    'feature off, %s: 404 on every route',
    { timeout: 240_000 },
    async (label) => {
      const ctx = setupFamily(database);
      await setFeature(ctx, true);
      // Nothing is written while the feature is off, so one world serves every route.
      const world = await buildWorld(ctx, label);
      await setFeature(ctx, false);
      const before = await dumpFamily(ctx);
      for (const [name, route] of Object.entries(ALL)) {
        expect(await outcomeOf(() => route.call(familyController(ctx), world)), `${label} / ${name}`).toBe('404');
      }
      expect(await dumpFamily(ctx)).toEqual(before);
      await setFeature(ctx, true);
    },
  );

  it('outcome grid', () => {
    expect(Object.keys(grid).toSorted()).toEqual(Object.keys(ACTORS).toSorted());
    expect(grid).toMatchSnapshot();
  });
});
