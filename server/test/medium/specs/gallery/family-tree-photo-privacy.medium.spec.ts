/* eslint-disable unicorn/consistent-function-scoping, unicorn/no-await-expression-member -- one-line reads of a reply, and helpers kept beside the tests that use them */
/**
Family trees: PHOTO PRIVACY (specs/2026-11-29-family-trees-design.md, access test 3) and identity events.

A tree shared with a viewer never shows them a person they could not already see. Each state of the linked person × the
actor, read through the real resolver; where the actor cannot see the person, the reply is deep-equal to the reply for
no link at all, apart from the flag editors get.

Mutation-checked: without the recognition check, without the pet filter, and with hidden profiles included, cells fail.
*/
import { Kysely } from 'kysely';
import { randomUUID } from 'node:crypto';
import { AssetVisibility } from 'src/enum.js';
import { FamilyTreeRole, FamilyOperationType as Op, SharedSpaceRole } from 'src/gallery/enum.js';
import { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { DB } from 'src/schema/index.js';
import {
  allStrings,
  authOf,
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
  type Recognised,
  type TestUser,
} from 'test/gallery/family-tree.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
  await setFeature(setupFamily(database), true);
});

type World = {
  ctx: FamilyCtx;
  owner: TestUser;
  actor: TestUser;
  space: { id: string };
  treeId: string;
  memberId: string;
};

const build = async (): Promise<World> => {
  const ctx = setupFamily(database);
  const { user: owner } = await ctx.newUser();
  const { user: actor } = await ctx.newUser();
  const space = await newSpace(ctx, owner, [[actor, SharedSpaceRole.Viewer]]);
  const tree = await newTree(ctx, owner, ['Theo']);
  return { ctx, owner, actor, space, treeId: tree.id, memberId: tree.ids.Theo };
};

const link = async ({ ctx, treeId, memberId, owner }: World, recognised: Recognised) => {
  await ctx.database
    .insertInto('family_member_photo')
    .values({ memberId, identityId: recognised.identityId, linkedById: owner.id, viaSpace: false, spaceId: null })
    .onConflict((oc) => oc.column('memberId').doUpdateSet({ identityId: recognised.identityId }))
    .execute();
  return treeId;
};

/** Puts one of the actor's own photos of the person on the same identity. */
const ownPhotoOf = async (ctx: FamilyCtx, actor: TestUser, identityId: string, options = {}) => {
  const mine = await newRecognised(ctx, actor, options);
  await ctx.database
    .updateTable('person_identity')
    .set({ identityId })
    .where('personGroupId', '=', mine.personId)
    .execute();
  await ctx.database
    .updateTable('face_identity_face')
    .set({ identityId })
    .where('assetFaceId', '=', mine.faceId)
    .execute();
  return mine;
};

const STATES: Record<string, { seen: boolean; arrange: (world: World) => Promise<Recognised> }> = {
  'their own person': {
    seen: true,
    arrange: async ({ ctx, owner, actor }) => {
      const person = await newRecognised(ctx, owner);
      await ownPhotoOf(ctx, actor, person.identityId);
      return person;
    },
  },
  'their own, only in archived photos': {
    seen: false,
    arrange: async ({ ctx, owner, actor }) => {
      const person = await newRecognised(ctx, owner);
      await ownPhotoOf(ctx, actor, person.identityId, { visibility: AssetVisibility.Archive });
      return person;
    },
  },
  'shown in a common space': {
    seen: true,
    arrange: async ({ ctx, owner, space }) => {
      const person = await newRecognised(ctx, owner);
      await showInSpace(ctx, person, space, owner);
      return person;
    },
  },
  'shown in a space kept off the timeline': {
    seen: true,
    arrange: async ({ ctx, owner, actor, space }) => {
      const person = await newRecognised(ctx, owner);
      await showInSpace(ctx, person, space, owner);
      await ctx.database
        .updateTable('shared_space_member')
        .set({ showInTimeline: false })
        .where('userId', '=', actor.id)
        .execute();
      return person;
    },
  },
  'shown in a space with recognition off': {
    seen: false,
    arrange: async ({ ctx, owner, space }) => {
      const person = await newRecognised(ctx, owner);
      await showInSpace(ctx, person, space, owner);
      await ctx.database
        .updateTable('shared_space')
        .set({ faceRecognitionEnabled: false })
        .where('id', '=', space.id)
        .execute();
      return person;
    },
  },
  'hidden in the space': {
    seen: false,
    arrange: async ({ ctx, owner, space }) => {
      const person = await newRecognised(ctx, owner);
      await showInSpace(ctx, person, space, owner, { isHidden: true });
      return person;
    },
  },
  'hidden by the actor': {
    seen: false,
    arrange: async ({ ctx, owner, actor }) => {
      const person = await newRecognised(ctx, owner);
      await ownPhotoOf(ctx, actor, person.identityId, { isHidden: true });
      return person;
    },
  },
  'hidden by the actor but shown in a space': {
    seen: true,
    arrange: async ({ ctx, owner, actor, space }) => {
      const person = await newRecognised(ctx, owner);
      await ownPhotoOf(ctx, actor, person.identityId, { isHidden: true });
      await showInSpace(ctx, person, space, owner);
      return person;
    },
  },
  'only in another account': {
    seen: false,
    arrange: ({ ctx, owner }) => newRecognised(ctx, owner),
  },
  'a photo in the space but no person shown there': {
    seen: false,
    arrange: async ({ ctx, owner, space }) => {
      const person = await newRecognised(ctx, owner);
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: person.asset.id, addedById: owner.id });
      return person;
    },
  },
  'only in an album kept off the space photos tab': {
    seen: false,
    arrange: async ({ ctx, owner, space }) => {
      const person = await newRecognised(ctx, owner);
      await showInSpace(ctx, person, space, owner);
      await ctx.database.deleteFrom('shared_space_asset').where('spaceId', '=', space.id).execute();
      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: person.asset.id });
      await ctx.database
        .insertInto('shared_space_album')
        .values({ spaceId: space.id, albumId: album.id, addedById: owner.id, showInTimeline: false })
        .execute();
      return person;
    },
  },
  'hidden by the actor, and in the space only in an album kept off its photos tab': {
    seen: false,
    arrange: async ({ ctx, owner, actor, space }) => {
      const person = await newRecognised(ctx, owner);
      await ownPhotoOf(ctx, actor, person.identityId, { isHidden: true });
      await showInSpace(ctx, person, space, owner);
      await ctx.database.deleteFrom('shared_space_asset').where('spaceId', '=', space.id).execute();
      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      await ctx.newAlbumAsset({ albumId: album.id, assetId: person.asset.id });
      await ctx.database
        .insertInto('shared_space_album')
        .values({ spaceId: space.id, albumId: album.id, addedById: owner.id, showInTimeline: false })
        .execute();
      return person;
    },
  },
  'shown in a space, but every photo is in the trash': {
    seen: false,
    arrange: async ({ ctx, owner, space }) => {
      const person = await newRecognised(ctx, owner);
      await showInSpace(ctx, person, space, owner);
      await ctx.database
        .updateTable('asset')
        .set({ deletedAt: new Date() })
        .where('id', '=', person.asset.id)
        .execute();
      return person;
    },
  },
  'their own, only in locked photos': {
    seen: false,
    arrange: async ({ ctx, owner, actor }) => {
      const person = await newRecognised(ctx, owner);
      await ownPhotoOf(ctx, actor, person.identityId, { visibility: AssetVisibility.Locked });
      return person;
    },
  },
  'turned into a pet after it was linked': {
    seen: false,
    arrange: async ({ ctx, owner, actor }) => {
      const person = await newRecognised(ctx, owner);
      const mine = await ownPhotoOf(ctx, actor, person.identityId);
      await ctx.database.insertInto('person_pet').values({ personGroupId: mine.personId }).execute();
      return person;
    },
  },
  'a pet': {
    seen: false,
    arrange: async ({ ctx, owner, space }) => {
      const person = await newRecognised(ctx, owner);
      await showInSpace(ctx, person, space, owner, { type: 'pet' });
      await ctx.database
        .updateTable('face_identity')
        .set({ type: 'pet' })
        .where('id', '=', person.identityId)
        .execute();
      return person;
    },
  },
};

describe('family tree photo privacy', () => {
  for (const role of [FamilyTreeRole.Viewer, FamilyTreeRole.Editor, FamilyTreeRole.Owner] as const) {
    it.each(Object.keys(STATES))(`${role}: %s`, async (state) => {
      const world = await build();
      const { ctx, actor, treeId, memberId } = world;
      await (role === FamilyTreeRole.Owner
        ? ctx.database.updateTable('family_tree').set({ ownerId: actor.id }).where('id', '=', treeId).execute()
        : share(ctx, treeId, actor, role));
      const service = familyService(ctx);
      const unlinked = await service.get(authOf(actor), treeId);
      const unlinkedList = await service.list(authOf(actor), {});

      const recognised = await STATES[state].arrange(world);
      if (role !== FamilyTreeRole.Viewer && !STATES[state].seen) {
        // Nor offered to add, nor found by their name.
        expect(await service.getPeople(authOf(actor), treeId, {})).toEqual([]);
        expect(await service.getPeople(authOf(actor), treeId, { query: 'person' })).toEqual([]);
      }
      await link(world, recognised);
      const linked = await service.get(authOf(actor), treeId);
      const member = linked.members.find((item) => item.id === memberId)!;

      if (STATES[state].seen) {
        expect(member.profile).toBeDefined();
        expect(member).not.toHaveProperty('hasHiddenLink');
        return;
      }
      if (role === FamilyTreeRole.Viewer) {
        expect(linked).toEqual(unlinked);
        expect(await service.list(authOf(actor), {})).toEqual(unlinkedList);
      } else {
        expect(member.hasHiddenLink).toBe(true);
        expect({
          ...linked,
          members: linked.members.map(({ hasHiddenLink: _, ...item }) => item),
        }).toEqual(unlinked);
      }
    });
  }

  it('cannot link a person the caller cannot see, through either kind of reference', async () => {
    const unseen = Object.keys(STATES).filter((name) => !STATES[name].seen);
    for (const state of unseen) {
      const world = await build();
      const { ctx, actor, treeId, memberId, space } = world;
      await share(ctx, treeId, actor, FamilyTreeRole.Editor);
      const recognised = await STATES[state].arrange(world);
      const spacePerson = await ctx.database
        .selectFrom('shared_space_person')
        .select(['id', 'spaceId'])
        .where('identityId', '=', recognised.identityId)
        .executeTakeFirst();
      const mine = await ctx.database
        .selectFrom('person_identity')
        .select('personGroupId')
        .where('identityId', '=', recognised.identityId)
        .where('ownerId', '=', actor.id)
        .executeTakeFirst();
      const references = [
        ...(spacePerson ? [spaceRef(spacePerson)] : []),
        ...(mine ? [{ type: 'person' as const, id: mine.personGroupId }] : []),
        { type: 'person' as const, id: recognised.personId },
        { type: 'space-person' as const, id: recognised.personId, spaceId: space.id },
      ];
      const { version } = (await ctx.get(FamilyTreeRepository).loadGraph(treeId)).members.get(memberId)!;
      for (const profile of references) {
        await expect(
          familyService(ctx).change(authOf(actor), treeId, {
            operations: [{ type: Op.PhotoLink, memberId, version, profile }],
          }),
          `${state} ${profile.type}`,
        ).rejects.toThrow('Person not found');
        await expect(familyService(ctx).setSelf(authOf(actor), { profile })).rejects.toThrow('Person not found');
      }
    }
  });

  it("offers the profile's own name, never the caller's private alias", async () => {
    const { ctx, owner, actor, space, treeId } = await build();
    await share(ctx, treeId, actor, FamilyTreeRole.Editor);
    const person = await newRecognised(ctx, owner, { name: 'Theodore' });
    const spacePerson = await showInSpace(ctx, person, space, owner, { name: 'Theo' });
    await ctx.database
      .insertInto('shared_space_person_alias')
      .values({ personId: spacePerson.id, userId: actor.id, alias: 'Private nickname' })
      .execute();
    await ctx.get(FamilyTreeRepository).linkSpace(treeId, space.id, owner.id);
    const people = await familyService(ctx).getPeople(authOf(actor), treeId, { spaceId: space.id });
    expect(people.map((item) => item.name)).toEqual(['Theo']);
    expect(allStrings(people)).not.toContain('Private nickname');
  });

  it('lends an unnamed person their name in the photos, only to those who can see them there', async () => {
    const world = await build();
    const { ctx, owner, actor, treeId, memberId } = world;
    await share(ctx, treeId, actor, FamilyTreeRole.Editor);
    const person = await newRecognised(ctx, owner, { name: '' });
    await link(world, person);
    await ctx.database.updateTable('family_member').set({ name: '' }).where('id', '=', memberId).execute();
    const nameForOwner = async () => {
      const { members } = await familyService(ctx).get(authOf(owner), treeId);
      const { name, profileName } = members.find((member) => member.id === memberId)!;
      return { name, profileName };
    };
    expect(await nameForOwner()).toEqual({ name: '', profileName: undefined });

    // Named in the photos after the link was made.
    await ctx.database
      .updateTable('person')
      .set({ name: 'Theodore' })
      .where('personGroupId', '=', person.personId)
      .execute();
    expect(await nameForOwner()).toEqual({ name: '', profileName: 'Theodore' });
    const seen = await familyService(ctx).get(authOf(actor), treeId);
    expect(allStrings([seen, await familyService(ctx).list(authOf(actor), {})])).not.toContain('Theodore');

    // A name of the tree's own is not touched.
    await ctx.database.updateTable('family_member').set({ name: 'Grandpa' }).where('id', '=', memberId).execute();
    expect(await nameForOwner()).toEqual({ name: 'Grandpa', profileName: undefined });
  });

  it('marks "you" and "also linked to" only through links the caller can see', async () => {
    const world = await build();
    const { ctx, owner, actor, treeId, memberId } = world;
    await share(ctx, treeId, actor, FamilyTreeRole.Editor);
    const secondId = randomUUID();
    await familyService(ctx).change(authOf(owner), treeId, {
      operations: [{ type: Op.PersonAdd, memberId: secondId, name: 'Twin' }],
    });
    const person = await newRecognised(ctx, owner);
    const mine = await ownPhotoOf(ctx, actor, person.identityId);
    await link(world, person);
    await link({ ...world, memberId: secondId }, person);
    await familyService(ctx).setSelf(authOf(actor), { profile: ownRef(mine) });

    const seen = await familyService(ctx).get(authOf(actor), treeId);
    expect(seen.members.filter((member) => member.isMe).map((member) => member.id)).toEqual(
      expect.arrayContaining([memberId, secondId]),
    );
    expect(seen.members.find((member) => member.id === memberId)!.sameAs).toEqual([secondId]);

    // Once the person no longer resolves, nothing ties the two links together.
    await ctx.database
      .updateTable('person')
      .set({ isHidden: true })
      .where('personGroupId', '=', mine.personId)
      .execute();
    const hidden = await familyService(ctx).get(authOf(actor), treeId);
    expect(hidden.members.some((member) => member.isMe || member.sameAs)).toBe(false);
    expect(await familyService(ctx).getSelf(authOf(actor))).toEqual({ profile: null });
  });
});

describe('family tree identity events', () => {
  const identityOf = async (ctx: FamilyCtx, memberId: string) =>
    (
      await ctx.database
        .selectFrom('family_member_photo')
        .select('identityId')
        .where('memberId', '=', memberId)
        .executeTakeFirst()
    )?.identityId;

  it('moves links to the survivor of a merge made by hand, after its profiles were settled', async () => {
    const world = await build();
    const { ctx, owner, memberId } = world;
    const source = await newRecognised(ctx, owner);
    const { user: otherOwner } = await ctx.newUser();
    const target = await newRecognised(ctx, otherOwner);
    await link(world, source);
    await ctx.get(FaceIdentityRepository).mergeIdentitiesAfterProfileResolution({
      targetIdentityId: target.identityId,
      sourceIdentityIds: [source.identityId],
      source: 'manual',
    });
    expect(await identityOf(ctx, memberId)).toBe(target.identityId);
  });

  it.each(['unlinking', 'removing'] as const)(
    '%s a person while their identity is merged fails neither',
    async (how) => {
      for (let round = 0; round < 10; round++) {
        const world = await build();
        const { ctx, owner, treeId, memberId } = world;
        const source = await newRecognised(ctx, owner);
        const { user: otherOwner } = await ctx.newUser();
        const target = await newRecognised(ctx, otherOwner);
        await link(world, source);
        const { version } = (await ctx.get(FamilyTreeRepository).loadGraph(treeId)).members.get(memberId)!;
        const type = how === 'unlinking' ? Op.PhotoUnlink : Op.PersonRemove;
        const [merge, edit] = await Promise.allSettled([
          ctx.get(FaceIdentityRepository).mergeIdentities({
            targetIdentityId: target.identityId,
            sourceIdentityIds: [source.identityId],
            source: 'manual',
          }),
          familyService(ctx).change(authOf(owner), treeId, { operations: [{ type, memberId, version }] }),
        ]);
        expect(merge.status).toBe('fulfilled');
        // The edit may be asked to try again; it never fails as a server error.
        expect(edit.status === 'fulfilled' ? 200 : edit.reason.getStatus?.()).toBeOneOf([200, 409]);
      }
    },
  );

  it('moves links, "me" and pending undo photos to the survivor of a merge', async () => {
    const world = await build();
    const { ctx, owner, treeId, memberId } = world;
    const source = await newRecognised(ctx, owner);
    const { user: otherOwner } = await ctx.newUser();
    const target = await newRecognised(ctx, otherOwner);
    await link(world, source);
    const service = familyService(ctx);
    await service.setSelf(authOf(owner), { profile: ownRef(source) });
    const { version } = (await ctx.get(FamilyTreeRepository).loadGraph(treeId)).members.get(memberId)!;
    const { changeId } = await service.change(authOf(owner), treeId, {
      operations: [{ type: Op.PhotoUnlink, memberId, version }],
    });

    await ctx.get(FaceIdentityRepository).mergeIdentities({
      targetIdentityId: target.identityId,
      sourceIdentityIds: [source.identityId],
      source: 'manual',
    });

    const self = await ctx.get(FamilyTreeRepository).getSelf(owner.id);
    expect(self!.identityId).toBe(target.identityId);
    await service.undo(authOf(owner), treeId, changeId!);
    expect(await identityOf(ctx, memberId)).toBe(target.identityId);
  });

  it('leaves links alone when a merge is refused', async () => {
    const world = await build();
    const { ctx, owner, memberId } = world;
    const source = await newRecognised(ctx, owner);
    // Same owner on both sides is a conflict, so nothing is merged.
    const target = await newRecognised(ctx, owner);
    await link(world, source);
    await ctx.get(FaceIdentityRepository).mergeIdentities({
      targetIdentityId: target.identityId,
      sourceIdentityIds: [source.identityId],
      source: 'shared-space-evidence',
    });
    expect(await identityOf(ctx, memberId)).toBe(source.identityId);
  });

  it('follows the person a link was made through when they are detached, and "me" with them', async () => {
    const world = await build();
    const { ctx, owner, actor, treeId, memberId } = world;
    const otherMember = randomUUID();
    await familyService(ctx).change(authOf(owner), treeId, {
      operations: [{ type: Op.PersonAdd, memberId: otherMember, name: 'Other' }],
    });
    const person = await newRecognised(ctx, owner);
    const mine = await ownPhotoOf(ctx, actor, person.identityId);
    await link(world, person);
    await ctx.database
      .insertInto('family_member_photo')
      .values({
        memberId: otherMember,
        identityId: person.identityId,
        linkedById: actor.id,
        viaSpace: false,
        spaceId: null,
      })
      .execute();
    await familyService(ctx).setSelf(authOf(actor), { profile: ownRef(mine) });
    await familyService(ctx).setSelf(authOf(owner), { profile: ownRef(person) });

    const fresh = await ctx.get(FaceIdentityRepository).detachScopedProfile({ type: 'person', id: mine.personId });

    expect(await identityOf(ctx, otherMember)).toBe(fresh);
    expect(await identityOf(ctx, memberId)).toBe(person.identityId);
    expect((await ctx.get(FamilyTreeRepository).getSelf(actor.id))!.identityId).toBe(fresh);
    expect((await ctx.get(FamilyTreeRepository).getSelf(owner.id))!.identityId).toBe(person.identityId);
  });

  it('follows a person who was merged into somebody else and detached again', async () => {
    const world = await build();
    const { ctx, owner, memberId } = world;
    const mine = await newRecognised(ctx, owner);
    const { user: otherOwner } = await ctx.newUser();
    const theirs = await newRecognised(ctx, otherOwner);
    await link(world, mine);
    await ctx.get(FaceIdentityRepository).mergeIdentities({
      targetIdentityId: theirs.identityId,
      sourceIdentityIds: [mine.identityId],
      source: 'manual',
    });
    expect(await identityOf(ctx, memberId)).toBe(theirs.identityId);
    const fresh = await ctx.get(FaceIdentityRepository).detachScopedProfile({ type: 'person', id: mine.personId });
    expect(fresh).not.toBe(theirs.identityId);
    expect(await identityOf(ctx, memberId)).toBe(fresh);
  });

  it('follows a space person that is detached', async () => {
    const { ctx, owner, space, memberId } = await build();
    const person = await newRecognised(ctx, owner);
    const spacePerson = await showInSpace(ctx, person, space, owner);
    await ctx.database
      .insertInto('family_member_photo')
      .values({
        memberId,
        identityId: person.identityId,
        linkedById: owner.id,
        viaSpace: true,
        spaceId: space.id,
      })
      .execute();
    const fresh = await ctx
      .get(FaceIdentityRepository)
      .detachScopedProfile({ type: 'space-person', id: spacePerson.id, spaceId: space.id });
    expect(await identityOf(ctx, memberId)).toBe(fresh);
  });

  it('moves "me" and pending undo photos too when a space person is detached', async () => {
    const { ctx, owner, space, treeId, memberId } = await build();
    const person = await newRecognised(ctx, owner);
    const spacePerson = await showInSpace(ctx, person, space, owner);
    await ctx.database
      .insertInto('family_member_photo')
      .values({ memberId, identityId: person.identityId, linkedById: owner.id, viaSpace: true, spaceId: space.id })
      .execute();
    await ctx
      .get(FamilyTreeRepository)
      .setSelf(owner.id, { identityId: person.identityId, viaSpace: true, spaceId: space.id }, ctx.database as never);
    const { version } = (await ctx.get(FamilyTreeRepository).loadGraph(treeId)).members.get(memberId)!;
    const { changeId } = await familyService(ctx).change(authOf(owner), treeId, {
      operations: [{ type: Op.PhotoUnlink, memberId, version }],
    });
    const fresh = await ctx
      .get(FaceIdentityRepository)
      .detachScopedProfile({ type: 'space-person', id: spacePerson.id, spaceId: space.id });
    expect((await ctx.get(FamilyTreeRepository).getSelf(owner.id))!.identityId).toBe(fresh);
    await familyService(ctx).undo(authOf(owner), treeId, changeId!);
    expect(await identityOf(ctx, memberId)).toBe(fresh);
  });

  it("cannot name somebody's person by another account's id, even when both show the same human", async () => {
    const { ctx, owner, actor, treeId, memberId } = await build();
    await share(ctx, treeId, actor, FamilyTreeRole.Editor);
    const person = await newRecognised(ctx, owner);
    const mine = await ownPhotoOf(ctx, actor, person.identityId);
    const { version } = (await ctx.get(FamilyTreeRepository).loadGraph(treeId)).members.get(memberId)!;
    const linkTo = (id: string) =>
      refusalOf(() =>
        familyService(ctx).change(authOf(actor), treeId, {
          operations: [{ type: Op.PhotoLink, memberId, version, profile: { type: 'person', id } }],
        }),
      );
    expect(await linkTo(person.personId)).toEqual(await linkTo(randomUUID()));
    await familyService(ctx).change(authOf(actor), treeId, {
      operations: [{ type: Op.PhotoLink, memberId, version, profile: { type: 'person', id: mine.personId } }],
    });
    expect(await identityOf(ctx, memberId)).toBe(person.identityId);
  });

  it('does not mistake a link through a deleted space for a personal one', async () => {
    const { ctx, owner, space, memberId } = await build();
    const person = await newRecognised(ctx, owner);
    await ctx.database
      .insertInto('family_member_photo')
      .values({
        memberId,
        identityId: person.identityId,
        linkedById: owner.id,
        viaSpace: true,
        spaceId: space.id,
      })
      .execute();
    await ctx.database.deleteFrom('shared_space').where('id', '=', space.id).execute();
    await ctx.get(FaceIdentityRepository).detachScopedProfile({ type: 'person', id: person.personId });
    expect(await identityOf(ctx, memberId)).toBe(person.identityId);
  });

  it('keeps the person, without photos, when the identity is deleted', async () => {
    const world = await build();
    const { ctx, owner, treeId, memberId } = world;
    const person = await newRecognised(ctx, owner);
    await link(world, person);
    const { version } = (await ctx.get(FamilyTreeRepository).loadGraph(treeId)).members.get(memberId)!;
    const { changeId } = await familyService(ctx).change(authOf(owner), treeId, {
      operations: [{ type: Op.PersonRemove, memberId, version }],
    });
    await ctx.database.deleteFrom('face_identity').where('id', '=', person.identityId).execute();
    const { tree } = await familyService(ctx).undo(authOf(owner), treeId, changeId!);
    expect(tree.members.find((member) => member.id === memberId)).toMatchObject({ name: 'Theo' });
    expect(await identityOf(ctx, memberId)).toBeUndefined();
  });

  it('never fails a merge that leaves two members on one identity', async () => {
    const world = await build();
    const { ctx, owner, treeId, memberId } = world;
    const twin = randomUUID();
    await familyService(ctx).change(authOf(owner), treeId, {
      operations: [{ type: Op.PersonAdd, memberId: twin, name: 'Twin' }],
    });
    const one = await newRecognised(ctx, owner);
    const { user: otherOwner } = await ctx.newUser();
    const two = await newRecognised(ctx, otherOwner);
    await link(world, one);
    await link({ ...world, memberId: twin }, two);
    await ctx.get(FaceIdentityRepository).mergeIdentities({
      targetIdentityId: two.identityId,
      sourceIdentityIds: [one.identityId],
      source: 'manual',
    });
    expect([await identityOf(ctx, memberId), await identityOf(ctx, twin)]).toEqual([two.identityId, two.identityId]);
  });
});
