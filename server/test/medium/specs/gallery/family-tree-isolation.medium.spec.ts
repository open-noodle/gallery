/* eslint-disable unicorn/consistent-function-scoping, unicorn/no-await-expression-member -- one-line reads of a reply, and helpers kept beside the tests that use them */
/**
Family trees: ISOLATION, DISCLOSURE and EXISTENCE (specs/2026-11-29-family-trees-design.md, access tests 2, 4, 5).

Every id a request can carry is tried with one from a tree the caller has no access to, beside a random one: the status
and body are the same, and neither tree changes. Replies are walked recursively for anything of the other tree, and for
any face identity id in the database.

Mutation-checked: copying without the source role check, and looking a change up without its tree, fail here.
*/
import { Kysely } from 'kysely';
import { randomUUID } from 'node:crypto';
import sharp from 'sharp';
import type { FamilyOperationDto } from 'src/gallery/dtos/family-tree.dto.js';
import { FamilyParentKind, FamilyTreeRole, FamilyOperationType as Op, SharedSpaceRole } from 'src/gallery/enum.js';
import { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import {
  allStrings,
  authOf,
  dumpFamily,
  familyController,
  familyService,
  newRecognised,
  newSpace,
  newTree,
  ownRef,
  refusalOf,
  setFeature,
  setupFamily,
  share,
  showInSpace,
  spaceRef,
  type FamilyCtx,
  type TestUser,
} from 'test/gallery/family-tree.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
  await setFeature(setupFamily(database), true);
});

const world = async () => {
  const ctx = setupFamily(database);
  const { user: alice } = await ctx.newUser();
  const { user: bob } = await ctx.newUser();
  const aliceSpace = await newSpace(ctx, alice, [], 'Alice secret space');
  const bobSpace = await newSpace(ctx, bob, [], 'Bob space');
  const alicePerson = await newRecognised(ctx, alice, { name: 'Alice secret person' });
  const aliceSpacePerson = await showInSpace(ctx, await newRecognised(ctx, alice), aliceSpace, alice);

  const a = await newTree(ctx, alice, ['Alice secret', 'Alice child'], 'Alice secret tree');
  const b = await newTree(ctx, bob, ['bob', 'bobby'], 'Bob tree');
  const service = familyService(ctx);
  const partnershipId = randomUUID();
  const spouseId = randomUUID();
  const { changeId } = await service.change(authOf(alice), a.id, {
    operations: [
      { type: Op.ParentAdd, memberId: a.ids['Alice child'], otherMemberId: a.ids['Alice secret'] },
      { type: Op.PersonAdd, memberId: spouseId, name: 'Alice spouse' },
      { type: Op.PartnershipAdd, partnershipId, memberId: a.ids['Alice child'], otherMemberId: spouseId },
    ],
  });
  const graph = await ctx.get(FamilyTreeRepository).loadGraph(b.id);
  const image = await sharp({ create: { width: 8, height: 8, channels: 3, background: '#789' } })
    .png()
    .toBuffer();
  return {
    ctx,
    alice,
    bob,
    a,
    b,
    aliceSpace,
    bobSpace,
    alicePerson,
    aliceSpacePerson,
    changeId: changeId!,
    partnershipId,
    image,
    graph,
  };
};
type World = Awaited<ReturnType<typeof world>>;

/** Each id a request by bob can carry: alice's, and a random one of the same shape. */
const PROBES: Record<string, (w: World, foreign: (theirs: string) => string) => unknown> = {
  ...Object.fromEntries(
    (
      [
        [
          'get',
          (c: ReturnType<typeof familyController>, id: string, w: World) => c.getFamilyTree(authOf(w.bob), { id }),
        ],
        ['rename', (c, id, w) => c.updateFamilyTree(authOf(w.bob), { id }, { name: 'mine' })],
        ['delete', (c, id, w) => c.deleteFamilyTree(authOf(w.bob), { id })],
        ['change', (c, id, w) => c.changeFamilyTree(authOf(w.bob), { id }, { operations: [{ type: Op.OpeningSet }] })],
        ['people', (c, id, w) => c.getFamilyTreePeople(authOf(w.bob), { id }, {})],
        ['candidates', (c, id, w) => c.getFamilyTreeCandidates(authOf(w.bob), { id }, { query: 'A' })],
        [
          'share',
          (c, id, w) =>
            c.shareFamilyTreeWithUser(authOf(w.bob), { id, userId: w.bob.id }, { role: FamilyTreeRole.Editor }),
        ],
        ['leave', (c, id, w) => c.unshareFamilyTreeWithUser(authOf(w.bob), { id, userId: w.bob.id })],
        ['link space', (c, id, w) => c.linkFamilyTreeToSpace(authOf(w.bob), { id, spaceId: w.bobSpace.id })],
        ['unlink space', (c, id, w) => c.unlinkFamilyTreeFromSpace(authOf(w.bob), { id, spaceId: w.bobSpace.id })],
        ['undo', (c, id, w) => c.undoFamilyTreeChange(authOf(w.bob), { id, changeId: w.changeId })],
      ] as [string, (c: ReturnType<typeof familyController>, id: string, w: World) => unknown][]
    ).map(([name, call]) => [
      `tree id: ${name}`,
      (w: World, foreign: (theirs: string) => string) => call(familyController(w.ctx), foreign(w.a.id), w),
    ]),
  ),
  'space id: list': (w, f) => familyController(w.ctx).getFamilyTrees(authOf(w.bob), { spaceId: f(w.aliceSpace.id) }),
  'space id: count': (w, f) =>
    familyController(w.ctx).getFamilyTreeSpaceCount(authOf(w.bob), { spaceId: f(w.aliceSpace.id) }),
  'space id: create': (w, f) =>
    familyController(w.ctx).createFamilyTree(authOf(w.bob), { name: 'x', spaceId: f(w.aliceSpace.id) }),
  'space id: people': (w, f) =>
    familyController(w.ctx).getFamilyTreePeople(authOf(w.bob), { id: w.b.id }, { spaceId: f(w.aliceSpace.id) }),
  'space id: link': (w, f) =>
    familyController(w.ctx).linkFamilyTreeToSpace(authOf(w.bob), { id: w.b.id, spaceId: f(w.aliceSpace.id) }),
  'space id: unlink': (w, f) =>
    familyController(w.ctx).unlinkFamilyTreeFromSpace(authOf(w.bob), { id: w.b.id, spaceId: f(w.aliceSpace.id) }),
  'member id: portrait': (w, f) =>
    familyController(w.ctx).getFamilyMemberPortrait(
      authOf(w.bob),
      { id: w.b.id, memberId: f(w.a.ids['Alice secret']) },
      {} as never,
    ),
  'member id: portrait upload': (w, f) =>
    familyController(w.ctx).uploadFamilyMemberPortrait(
      authOf(w.bob),
      { id: w.b.id, memberId: f(w.a.ids['Alice secret']) },
      { version: 0 },
      { buffer: w.image } as never,
    ),
  'member id: portrait removal': (w, f) =>
    familyController(w.ctx).deleteFamilyMemberPortrait(
      authOf(w.bob),
      { id: w.b.id, memberId: f(w.a.ids['Alice secret']) },
      { version: 0 },
    ),
  'change id: undo': (w, f) =>
    familyController(w.ctx).undoFamilyTreeChange(authOf(w.bob), { id: w.b.id, changeId: f(w.changeId) }),
  'profile: me': (w, f) =>
    familyController(w.ctx).setFamilySelf(authOf(w.bob), {
      profile: { type: 'person', id: f(w.alicePerson.personId) },
    }),
  'profile: me, space person': (w, f) =>
    familyController(w.ctx).setFamilySelf(authOf(w.bob), {
      profile: { ...spaceRef(w.aliceSpacePerson), id: f(w.aliceSpacePerson.id) },
    }),
};

const change = (w: World, operation: FamilyOperationDto) =>
  familyController(w.ctx).changeFamilyTree(authOf(w.bob), { id: w.b.id }, { operations: [operation] });
const bob = (w: World) => w.b.ids.bob;
const version = (w: World) => w.graph.members.get(bob(w))!.version;

const BATCH_PROBES: Record<string, (w: World, foreign: (theirs: string) => string) => FamilyOperationDto> = {
  'person-update': (w, f) => ({ type: Op.PersonUpdate, memberId: f(w.a.ids['Alice secret']), version: 0, name: 'x' }),
  'person-remove': (w, f) => ({ type: Op.PersonRemove, memberId: f(w.a.ids['Alice secret']), version: 0 }),
  'placeholder-take': (w, f) => ({
    type: Op.PlaceholderTake,
    memberId: bob(w),
    otherMemberId: f(w.a.ids['Alice secret']),
  }),
  'partnership-add': (w, f) => ({
    type: Op.PartnershipAdd,
    partnershipId: randomUUID(),
    memberId: bob(w),
    otherMemberId: f(w.a.ids['Alice secret']),
  }),
  'partnership-update': (w, f) => ({
    type: Op.PartnershipUpdate,
    partnershipId: f(w.partnershipId),
    version: 0,
    startDate: '1900',
  }),
  'partnership-remove': (w, f) => ({ type: Op.PartnershipRemove, partnershipId: f(w.partnershipId), version: 0 }),
  'parent-update': (w, f) => ({
    type: Op.ParentUpdate,
    memberId: f(w.a.ids['Alice child']),
    otherMemberId: f(w.a.ids['Alice secret']),
    version: 0,
    kind: FamilyParentKind.Step,
  }),
  'parent-add as child': (w, f) => ({
    type: Op.ParentAdd,
    memberId: f(w.a.ids['Alice secret']),
    otherMemberId: bob(w),
  }),
  'parent-add as parent': (w, f) => ({
    type: Op.ParentAdd,
    memberId: bob(w),
    otherMemberId: f(w.a.ids['Alice secret']),
  }),
  'parent-remove': (w, f) => ({
    type: Op.ParentRemove,
    memberId: f(w.a.ids['Alice child']),
    otherMemberId: f(w.a.ids['Alice secret']),
    version: 0,
  }),
  'main-parents-set': (w, f) => ({
    type: Op.MainParentsSet,
    memberId: bob(w),
    expectedParentIds: [],
    parentIds: [f(w.a.ids['Alice secret'])],
  }),
  'opening-set': (w, f) => ({ type: Op.OpeningSet, memberId: f(w.a.ids['Alice secret']) }),
  'photo-link, member': (w, f) => ({ type: Op.PhotoUnlink, memberId: f(w.a.ids['Alice secret']), version: 0 }),
  'photo-link, own person of another': (w, f) => ({
    type: Op.PhotoLink,
    memberId: bob(w),
    version: version(w),
    profile: { type: 'person', id: f(w.alicePerson.personId) },
  }),
  'photo-link, space person': (w, f) => ({
    type: Op.PhotoLink,
    memberId: bob(w),
    version: version(w),
    profile: { type: 'space-person', id: f(w.aliceSpacePerson.id), spaceId: f(w.aliceSpace.id) },
  }),
  'copy source': (w, f) => ({
    type: Op.Copy,
    memberId: randomUUID(),
    sourceTreeId: f(w.a.id),
    sourceMemberId: f(w.a.ids['Alice secret']),
  }),
  'copy source member in the right tree': (w, f) => ({
    type: Op.Copy,
    memberId: randomUUID(),
    sourceTreeId: w.b.id,
    sourceMemberId: f(w.a.ids['Alice secret']),
  }),
  'sync-remove': (w, f) => ({ type: Op.SyncRemove, syncId: f(w.changeId) }),
};
for (const [name, build] of Object.entries(BATCH_PROBES)) {
  PROBES[`batch: ${name}`] = (w, f) => change(w, build(w, f));
}

describe('family tree isolation', () => {
  it.each(Object.keys(PROBES))('%s: refused like a random id, and nothing changes', async (name) => {
    const w = await world();
    const before = await dumpFamily(w.ctx);
    const theirs = await refusalOf(() => PROBES[name](w, (id) => id));
    const random = await refusalOf(() => PROBES[name](w, () => randomUUID()));
    expect(theirs).toEqual(random);
    expect(await dumpFamily(w.ctx)).toEqual(before);
  });

  it('refuses a client-supplied id that exists in another tree like a malformed request', async () => {
    const w = await world();
    const before = await dumpFamily(w.ctx);
    const taken = await refusalOf(() =>
      change(w, { type: Op.PersonAdd, memberId: w.a.ids['Alice secret'], name: 'mine now' }),
    );
    const duplicate = await refusalOf(() => change(w, { type: Op.PersonAdd, memberId: bob(w), name: 'again' }));
    expect(taken).toEqual(duplicate);
    expect(taken.status).toBe(400);
    expect(await dumpFamily(w.ctx)).toEqual(before);
  });

  it('refuses a copy from a tree the caller can only view like one they cannot open', async () => {
    const w = await world();
    const source = { type: Op.Copy, sourceTreeId: w.a.id, sourceMemberId: w.a.ids['Alice secret'] };
    const closed = await refusalOf(() => change(w, { ...source, memberId: randomUUID() }));
    await share(w.ctx, w.a.id, w.bob, FamilyTreeRole.Viewer);
    const viewable = await refusalOf(() => change(w, { ...source, memberId: randomUUID() }));
    const missing = await refusalOf(() =>
      change(w, { ...source, sourceMemberId: randomUUID(), memberId: randomUUID() }),
    );
    await share(w.ctx, w.a.id, w.bob, FamilyTreeRole.Editor);
    const missingInEditable = await refusalOf(() =>
      change(w, { ...source, sourceMemberId: randomUUID(), memberId: randomUUID() }),
    );
    expect([viewable, missing, missingInEditable]).toEqual([closed, closed, closed]);
  });

  it('an id once used says nothing of whether it still exists, and cannot be taken over', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const { user: bobUser } = await ctx.newUser();
    const theirs = await newTree(ctx, alice, []);
    const own = await newTree(ctx, bobUser, []);
    const service = familyService(ctx);
    const memberId = randomUUID();
    await service.change(authOf(alice), theirs.id, { operations: [{ type: Op.PersonAdd, memberId, name: 'kept' }] });
    const tryIt = () =>
      refusalOf(() =>
        service.change(authOf(bobUser), own.id, { operations: [{ type: Op.PersonAdd, memberId, name: 'x' }] }),
      );
    const whileThere = await tryIt();
    const { version } = (await ctx.get(FamilyTreeRepository).loadGraph(theirs.id)).members.get(memberId)!;
    const { changeId } = await service.change(authOf(alice), theirs.id, {
      operations: [{ type: Op.PersonRemove, memberId, version }],
    });
    expect(await tryIt()).toEqual(whileThere);
    // and the one it belongs to can still bring the person back
    await service.undo(authOf(alice), theirs.id, changeId!);
    expect((await ctx.get(FamilyTreeRepository).loadGraph(theirs.id)).members.has(memberId)).toBe(true);
    await service.delete(authOf(alice), theirs.id);
    expect(await tryIt()).toEqual(whileThere);
  });

  it('takes photographs as portraits, not documents', async () => {
    const ctx = setupFamily(database);
    const { user } = await ctx.newUser();
    const tree = await newTree(ctx, user, ['p']);
    const version = (await ctx.get(FamilyTreeRepository).loadGraph(tree.id)).members.get(tree.ids.p)!.version;
    const svg = Buffer.from(
      '<svg xmlns="http://www.w3.org/2000/svg" width="8" height="8"><rect width="8" height="8"/></svg>',
    );
    const refused = await refusalOf(() =>
      familyService(ctx).setPortrait(authOf(user), tree.id, tree.ids.p, version, svg),
    );
    expect(refused.status).toBe(400);
  });

  it('a change is undone in its own tree only, even by someone who edits both', async () => {
    const ctx = setupFamily(database);
    const { user } = await ctx.newUser();
    const one = await newTree(ctx, user, ['one']);
    const two = await newTree(ctx, user, ['two']);
    const service = familyService(ctx);
    const { changeId } = await service.change(authOf(user), one.id, {
      operations: [{ type: Op.PersonAdd, memberId: randomUUID(), name: 'added' }],
    });
    const before = await dumpFamily(ctx);
    const refused = await refusalOf(() => service.undo(authOf(user), two.id, changeId!));
    const random = await refusalOf(() => service.undo(authOf(user), two.id, randomUUID()));
    expect(refused).toEqual(random);
    expect(refused.status).toBe(404);
    expect(await dumpFamily(ctx)).toEqual(before);
    await expect(service.undo(authOf(user), one.id, changeId!)).resolves.toBeDefined();
  });

  it('the people list is narrowed only to a space the tree is in', async () => {
    const ctx = setupFamily(database);
    const { user } = await ctx.newUser();
    const linked = await newSpace(ctx, user, [], 'Linked');
    const other = await newSpace(ctx, user, [], 'Other');
    const tree = await newTree(ctx, user, ['one']);
    const service = familyService(ctx);
    await service.linkSpace(authOf(user), tree.id, linked.id);
    await expect(service.getPeople(authOf(user), tree.id, { spaceId: linked.id })).resolves.toEqual([]);
    const unlinked = await refusalOf(() => service.getPeople(authOf(user), tree.id, { spaceId: other.id }));
    const random = await refusalOf(() => service.getPeople(authOf(user), tree.id, { spaceId: randomUUID() }));
    expect(unlinked).toEqual(random);
    expect(unlinked.status).toBe(404);
  });

  it("another editor cannot undo, or learn of, someone else's change", async () => {
    const w = await world();
    await share(w.ctx, w.a.id, w.bob, FamilyTreeRole.Editor);
    const service = familyService(w.ctx);
    const theirs = await refusalOf(() => service.undo(authOf(w.bob), w.a.id, w.changeId));
    const random = await refusalOf(() => service.undo(authOf(w.bob), w.a.id, randomUUID()));
    expect(theirs).toEqual(random);
    // the actor's change is not reachable through a tree of theirs either
    await expect(service.undo(authOf(w.alice), w.b.id, w.changeId)).rejects.toThrow('Family tree not found');
  });
});

describe('family tree disclosure', () => {
  const linkIntoPrivate = async (ctx: FamilyCtx, alice: TestUser, bobUser: TestUser) => {
    // Alice edits both; bob only B. A member of B is kept in step with one of A.
    const person = await newRecognised(ctx, alice, { name: 'Linked' });
    const a = await newTree(ctx, alice, ['Secret one', 'Secret two'], 'Secret tree');
    const b = await newTree(ctx, alice, [], 'Open tree');
    const service = familyService(ctx);
    const graph = await ctx.get(FamilyTreeRepository).loadGraph(a.id);
    await service.change(authOf(alice), a.id, {
      operations: [
        {
          type: Op.PhotoLink,
          memberId: a.ids['Secret one'],
          version: graph.members.get(a.ids['Secret one'])!.version,
          profile: ownRef(person),
        },
        { type: Op.PersonUpdate, memberId: a.ids['Secret two'], version: 1, notes: 'Secret note' },
        { type: Op.ParentAdd, memberId: a.ids['Secret one'], otherMemberId: a.ids['Secret two'] },
      ],
    });
    const copyId = randomUUID();
    await service.change(authOf(alice), b.id, {
      operations: [
        {
          type: Op.Copy,
          memberId: copyId,
          sourceTreeId: a.id,
          sourceMemberId: a.ids['Secret one'],
          link: true,
        },
      ],
    });
    await share(ctx, b.id, bobUser, FamilyTreeRole.Editor);
    return { a, b, copyId, person };
  };

  it('says nothing of the other tree to an editor who cannot open it', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const { user: bobUser } = await ctx.newUser();
    const { a, b, copyId, person } = await linkIntoPrivate(ctx, alice, bobUser);
    const controller = familyController(ctx);
    const auth = authOf(bobUser);
    const graph = await ctx.get(FamilyTreeRepository).loadGraph(b.id);

    const replies: unknown[] = [
      await controller.getFamilyTree(auth, { id: b.id }),
      await controller.getFamilyTrees(auth, {}),
      await controller.getFamilyTreeCandidates(auth, { id: b.id }, { query: 'Secret' }),
      await controller.getFamilyTreePeople(auth, { id: b.id }, {}),
      await controller.getFamilySelf(auth),
      await refusalOf(() => controller.getFamilyTree(auth, { id: a.id })),
      await refusalOf(() =>
        controller.changeFamilyTree(
          auth,
          { id: b.id },
          { operations: [{ type: Op.PersonUpdate, memberId: copyId, version: 99, name: 'n' }] },
        ),
      ),
    ];
    const changed = await controller.changeFamilyTree(
      auth,
      { id: b.id },
      {
        operations: [
          { type: Op.PersonUpdate, memberId: copyId, version: graph.members.get(copyId)!.version, born: '1801' },
        ],
      },
    );
    replies.push(changed, await controller.undoFamilyTreeChange(auth, { id: b.id, changeId: changed.changeId! }));

    const strings = replies.flatMap((reply) => allStrings(reply));
    // The name came over with the copy; nothing else of the tree did.
    for (const secret of [a.id, a.ids['Secret one'], a.ids['Secret two'], 'Secret tree', 'Secret two', 'Secret note']) {
      expect(strings, secret).not.toContain(secret);
    }
    const identities = await ctx.database.selectFrom('face_identity').select('id').execute();
    for (const { id } of identities) {
      expect(strings).not.toContain(id);
    }
    // nor who made the link, nor the person behind it
    expect(strings).not.toContain(alice.id);
    expect(strings).not.toContain(person.personId);
    expect(changed.tree.members.find((member) => member.id === copyId)!.syncs).toEqual([{ id: expect.any(String) }]);
  });

  it('tells a viewer nothing about agreements, versions, revisions or hidden links', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const { user: bobUser } = await ctx.newUser();
    const { b, copyId } = await linkIntoPrivate(ctx, alice, bobUser);
    await share(ctx, b.id, bobUser, FamilyTreeRole.Viewer);
    const tree = await familyService(ctx).get(authOf(bobUser), b.id);
    expect(tree).not.toHaveProperty('revision');
    const member = tree.members.find((item) => item.id === copyId)!;
    expect(Object.keys(member).toSorted()).toEqual(
      ['born', 'bornApprox', 'died', 'diedApprox', 'id', 'isDeceased', 'isPlaceholder', 'name', 'notes'].toSorted(),
    );
  });

  it('shows who else has access only to the owner', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const { user: bobUser } = await ctx.newUser();
    const { user: carol } = await ctx.newUser();
    const secretSpace = await newSpace(ctx, alice, [], 'Secret space');
    const common = await newSpace(ctx, alice, [[carol, SharedSpaceRole.Viewer]], 'Common space');
    const tree = await newTree(ctx, alice, ['p'], 'Shared tree');
    const service = familyService(ctx);
    await service.linkSpace(authOf(alice), tree.id, secretSpace.id);
    await service.linkSpace(authOf(alice), tree.id, common.id);
    await service.shareWithUser(authOf(alice), tree.id, bobUser.id, { role: FamilyTreeRole.Editor });

    for (const read of [
      async (user: TestUser) => service.get(authOf(user), tree.id),
      async (user: TestUser) => (await service.list(authOf(user), {})).find((item) => item.id === tree.id)!,
    ]) {
      const owner = await read(alice);
      expect(owner.spaces.map((space) => space.name)).toEqual(['Common space', 'Secret space']);
      expect(owner.users!.map((item) => item.user.id)).toEqual([bobUser.id]);

      const direct = await read(bobUser);
      expect(direct).toMatchObject({ spaces: [], sharedWithYou: true });
      expect(direct).not.toHaveProperty('users');

      const member = await read(carol);
      expect(member.spaces.map((space) => space.name)).toEqual(['Common space']);
      expect(member).toMatchObject({ sharedWithYou: false });
      expect(allStrings([direct, member])).not.toContain('Secret space');
      expect(allStrings(member)).not.toContain(bobUser.id);
    }
  });

  it('names a tree in the activity feed only while it is linked there', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const space = await newSpace(ctx, alice);
    const service = familyService(ctx);
    const tree = await service.create(authOf(alice), { name: 'Feed tree', spaceId: space.id });
    const feed = () => ctx.getService(SharedSpaceService).getActivities(authOf(alice), space.id, {});
    expect(allStrings(await feed())).toContain('Feed tree');
    await service.unlinkSpace(authOf(alice), tree.id, space.id);
    const after = await feed();
    expect(after.map((item) => item.type)).toEqual(['family_tree_unlink', 'family_tree_link']);
    expect(allStrings(after)).not.toContain('Feed tree');
    expect(allStrings(after)).not.toContain(tree.id);
  });

  it('names no tree in a feed it has left, even while it is linked elsewhere', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const space = await newSpace(ctx, alice);
    const elsewhere = await newSpace(ctx, alice);
    const service = familyService(ctx);
    const tree = await service.create(authOf(alice), { name: 'Moved tree', spaceId: space.id });
    await service.linkSpace(authOf(alice), tree.id, elsewhere.id);
    await service.unlinkSpace(authOf(alice), tree.id, space.id);
    const feed = await ctx.getService(SharedSpaceService).getActivities(authOf(alice), space.id, {});
    expect(allStrings(feed)).not.toContain('Moved tree');
  });

  it('serves a portrait only through its own tree', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const { user: bobUser } = await ctx.newUser();
    const closed = await newTree(ctx, alice, ['hidden']);
    const open = await newTree(ctx, bobUser, ['shown']);
    const service = familyService(ctx);
    const graph = await ctx.get(FamilyTreeRepository).loadGraph(closed.id);
    const file = await sharp({ create: { width: 8, height: 8, channels: 3, background: 'red' } })
      .png()
      .toBuffer();
    await service.setPortrait(
      authOf(alice),
      closed.id,
      closed.ids.hidden,
      graph.members.get(closed.ids.hidden)!.version,
      file,
    );
    await expect(service.getPortrait(authOf(alice), closed.id, closed.ids.hidden)).resolves.toBeDefined();
    const refused = await refusalOf(() => service.getPortrait(authOf(bobUser), open.id, closed.ids.hidden));
    const random = await refusalOf(() => service.getPortrait(authOf(bobUser), open.id, randomUUID()));
    expect(refused).toEqual(random);
    expect(refused.status).toBe(404);
  });

  it('suggests people only from trees the caller can edit', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const { user: bobUser } = await ctx.newUser();
    const viewed = await newTree(ctx, alice, ['Viewed Anna']);
    const edited = await newTree(ctx, alice, ['Edited Anna']);
    const own = await newTree(ctx, bobUser, []);
    await share(ctx, viewed.id, bobUser, FamilyTreeRole.Viewer);
    await share(ctx, edited.id, bobUser, FamilyTreeRole.Editor);
    const found = await familyService(ctx).getCandidates(authOf(bobUser), own.id, { query: 'Anna' });
    expect(found.map((match) => match.name)).toEqual(['Edited Anna']);
  });

  it('never returns an identity id to anyone, owner included', async () => {
    const ctx = setupFamily(database);
    const { user: alice } = await ctx.newUser();
    const person = await newRecognised(ctx, alice, { name: 'Me' });
    const tree = await newTree(ctx, alice, [], 'Mine');
    const service = familyService(ctx);
    const auth = authOf(alice);
    const people = await service.getPeople(auth, tree.id, {});
    const added = await service.change(auth, tree.id, {
      operations: [{ type: Op.PersonAdd, memberId: randomUUID(), name: 'Me', profile: ownRef(person) }],
    });
    const self = await service.setSelf(auth, { profile: ownRef(person) });
    const strings = allStrings([people, added, self, await service.list(auth, {}), await service.get(auth, tree.id)]);
    expect(strings).toContain(person.personId);
    const identities = await ctx.database.selectFrom('face_identity').select('id').execute();
    for (const { id } of identities) {
      expect(strings).not.toContain(id);
    }
  });
});
