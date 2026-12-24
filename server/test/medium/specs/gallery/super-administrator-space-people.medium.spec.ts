/**
Super-administration in a Space's people, faces and libraries: ACTOR × OPERATION matrix
(specs/2026-11-22-super-administrator-design.md, "Spaces").

The companion of super-administrator-spaces.medium.spec.ts for the people tools. The access and RBAC oracles do not
reach SharedSpaceService's role gates, so this file is the guarantee that a super-administrator reads and uses every
people, face and library tool of any Space with owner authority without joining it, that nobody else gains anything,
and that a member's own person alias stays with members.

  actors     the Space creator (owner), an editor, a viewer, a non-member ordinary administrator, a non-member
             super-administrator, a super-administrator who is a viewer member, a super-administrator using an API
             key, and a revoked super-administrator
  operations the people reads, every people, face and library write a super-administrator is given, the owner-only
             duplicate search, and the member's own alias

The server's "editors can manage members" switches do not touch these gates, so the matrix has no setting axis.
Expectations come from `expected` below, written from the design's rules without importing the production gates. Per
case the outcome matches; an allowed write changes what it names and leaves exactly one audit entry when only the role
allowed it; a denied request leaves the Space's people, their faces, the photo's faces, the linked libraries, the
aliases and the audit log unchanged. The outcome grid is snapshotted.

Face suggestions need recognition data to act on, so 'confirm a suggestion' checks the gate alone: allowed calls
return without acting and record nothing.

Mutation-checked once each: replacing the manager gate of the people tools with the member-only role check, and
dropping the record call of a wrapped tool, each fails this spec.
*/
import { HttpException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import { PersonCoverRepository } from 'src/gallery/repositories/person-cover.repository.js';
import { SuperAdministratorRepository } from 'src/gallery/repositories/super-administrator.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LibraryRepository } from 'src/repositories/library.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const actors = [
  'owner',
  'editor',
  'viewer',
  'ordinary administrator',
  'super-administrator',
  'super-administrator who is a viewer',
  'super-administrator / api key',
  'revoked super-administrator',
] as const;
type Actor = (typeof actors)[number];

const operations = [
  'list people',
  'open a person',
  "list a photo's faces",
  'create a person',
  'rename a person',
  'delete a person',
  'merge people',
  'set the featured face',
  'assign a face',
  'remove a face from a person',
  'draw a face',
  'delete a drawn face',
  'confirm a suggestion',
  'find duplicate people',
  'link a library',
  'unlink a library',
  'set own alias',
] as const;
type Operation = (typeof operations)[number];

const reads = new Set<Operation>(['list people', 'open a person']);
const ownerOnly = new Set<Operation>(['find duplicate people']);
const libraries = new Set<Operation>(['link a library', 'unlink a library']);

type Outcome = 'allowed' | 'denied';

const memberRoles: Partial<Record<Actor, SharedSpaceRole>> = {
  owner: SharedSpaceRole.Owner,
  editor: SharedSpaceRole.Editor,
  viewer: SharedSpaceRole.Viewer,
  'super-administrator who is a viewer': SharedSpaceRole.Viewer,
};

const administrators = new Set<Actor>([
  'ordinary administrator',
  'super-administrator',
  'super-administrator who is a viewer',
  'super-administrator / api key',
  'revoked super-administrator',
]);

// The rules, restated. Members read the people; owners and editors use the people and face tools, owners alone search
// for duplicates; linking a library also needs an administrator. A super-administrator, member or not, has the owner's
// authority, but a person alias is the caller's own and needs a real membership. API keys, revoked holders and
// ordinary administrators gain nothing.
const expected = (actor: Actor, operation: Operation): Outcome => {
  const role = memberRoles[actor];
  const superAdministrator = actor === 'super-administrator' || actor === 'super-administrator who is a viewer';
  const allow = (condition: boolean): Outcome => (condition ? 'allowed' : 'denied');
  const manager = superAdministrator || role === SharedSpaceRole.Owner || role === SharedSpaceRole.Editor;

  if (operation === 'set own alias') {
    return allow(!!role);
  }
  if (reads.has(operation)) {
    return allow(!!role || superAdministrator);
  }
  if (ownerOnly.has(operation)) {
    return allow(superAdministrator || role === SharedSpaceRole.Owner);
  }
  if (libraries.has(operation)) {
    return allow(manager && administrators.has(actor));
  }
  return allow(manager);
};

const setup = () => {
  const { sut, ctx } = newMediumService(SharedSpaceService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      LibraryRepository,
      PersonCoverRepository,
      PersonRepository,
      SharedSpaceRepository,
      SuperAdministratorRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, LoggingRepository, JobRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  ctx.getMock(JobRepository).queueAll.mockResolvedValue(void 0);
  return { sut, ctx };
};

const newSpacePerson = async (spaceId: string, name: string, faceIds: string[]) => {
  const person = await database
    .insertInto('shared_space_person')
    .values({ spaceId, name, type: 'person', representativeFaceId: faceIds[0] ?? null })
    .returning('id')
    .executeTakeFirstOrThrow();
  if (faceIds.length > 0) {
    await database
      .insertInto('shared_space_person_face')
      .values(faceIds.map((assetFaceId) => ({ personId: person.id, assetFaceId })))
      .execute();
  }
  return person.id;
};

/** One Space per case, so no write can leak into the next. */
const buildCase = async (ctx: MediumTestContext, actor: Actor) => {
  const { user: creator } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { user: viewer } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: creator.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: creator.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: SharedSpaceRole.Viewer });

  // The creator's photo in the Space, with faces: two of Anna's, one of Ben's, one nobody's, and one an editor drew.
  const { asset: photo } = await ctx.newAsset({ ownerId: creator.id });
  await ctx.newExif({ assetId: photo.id, exifImageWidth: 1000, exifImageHeight: 1000 });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: photo.id, addedById: creator.id });
  const face = async () => {
    const { result } = await ctx.newAssetFace({ assetId: photo.id, isVisible: true });
    return result;
  };
  const [annaFace, annaSecondFace, benFace, freeFace, drawnFace] = [
    await face(),
    await face(),
    await face(),
    await face(),
    await face(),
  ];
  await database.insertInto('asset_face_creator').values({ assetFaceId: drawnFace, userId: editor.id }).execute();
  const anna = await newSpacePerson(space.id, 'Anna', [annaFace, annaSecondFace]);
  const ben = await newSpacePerson(space.id, 'Ben', [benFace]);

  const { library: linkedLibrary } = await ctx.newLibrary({ ownerId: creator.id, name: 'Linked' });
  await ctx.newSharedSpaceLibrary({ spaceId: space.id, libraryId: linkedLibrary.id, addedById: creator.id });
  const { library: freeLibrary } = await ctx.newLibrary({ ownerId: creator.id, name: 'Free' });

  let actorId: string;
  let isAdmin = false;
  switch (actor) {
    case 'owner': {
      actorId = creator.id;
      break;
    }
    case 'editor': {
      actorId = editor.id;
      break;
    }
    case 'viewer': {
      actorId = viewer.id;
      break;
    }
    default: {
      const { user } = await ctx.newUser({ isAdmin: true });
      actorId = user.id;
      isAdmin = true;
    }
  }
  const repository = ctx.get(SuperAdministratorRepository);
  if (actor.startsWith('super-administrator') || actor === 'revoked super-administrator') {
    await repository.grantFromOperator(actorId);
  }
  if (actor === 'revoked super-administrator') {
    await repository.revokeFromOperator(actorId);
  } else if (actor === 'super-administrator who is a viewer') {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actorId, role: SharedSpaceRole.Viewer });
  }

  const auth =
    actor === 'super-administrator / api key'
      ? factory.auth({ user: { id: actorId, isAdmin }, apiKey: {} })
      : factory.auth({ user: { id: actorId, isAdmin }, session: {} });

  return {
    auth,
    space,
    creator,
    photo,
    anna,
    ben,
    annaSecondFace,
    benFace,
    freeFace,
    drawnFace,
    linkedLibrary,
    freeLibrary,
  };
};

type Case = Awaited<ReturnType<typeof buildCase>>;

const stateOf = async (c: Case) => {
  const people = await database
    .selectFrom('shared_space_person')
    .select(['id', 'name', 'isHidden', 'representativeFaceId'])
    .where('spaceId', '=', c.space.id)
    .orderBy('id')
    .execute();
  const personFaces = await database
    .selectFrom('shared_space_person_face')
    .innerJoin('shared_space_person', 'shared_space_person.id', 'shared_space_person_face.personId')
    .select(['shared_space_person_face.personId', 'shared_space_person_face.assetFaceId'])
    .where('shared_space_person.spaceId', '=', c.space.id)
    .execute();
  const faces = await database
    .selectFrom('asset_face')
    .select('id')
    .where('assetId', '=', c.photo.id)
    .where('deletedAt', 'is', null)
    .execute();
  const libraries = await database
    .selectFrom('shared_space_library')
    .select('libraryId')
    .where('spaceId', '=', c.space.id)
    .execute();
  const aliases = await database
    .selectFrom('shared_space_person_alias')
    .select(['personId', 'userId', 'alias'])
    .where('personId', 'in', [c.anna, c.ben])
    .execute();
  return {
    people,
    personFaces: personFaces.map(({ personId, assetFaceId }) => `${personId}:${assetFaceId}`).toSorted(),
    faces: faces.map(({ id }) => id).toSorted(),
    libraries: libraries.map(({ libraryId }) => libraryId).toSorted(),
    aliases,
  };
};
type State = Awaited<ReturnType<typeof stateOf>>;

const auditOf = (actorId: string) =>
  database
    .selectFrom('super_administrator_activity')
    .select(['operation', 'ownerId', 'targetId', 'details'])
    .where('actorId', '=', actorId)
    .where('operation', 'not like', 'role.%')
    .orderBy('createdAt')
    .execute();

const run = (sut: SharedSpaceService, c: Case, operation: Operation): Promise<unknown> => {
  const { auth, space } = c;
  switch (operation) {
    case 'list people': {
      return sut.getSpacePeople(auth, space.id, {});
    }
    case 'open a person': {
      return sut.getSpacePerson(auth, space.id, c.anna);
    }
    case "list a photo's faces": {
      return sut.getSpaceAssetFaces(auth, space.id, c.photo.id);
    }
    case 'create a person': {
      return sut.createSpacePerson(auth, space.id, { name: 'Clara', assetFaceId: c.freeFace });
    }
    case 'rename a person': {
      return sut.updateSpacePerson(auth, space.id, c.anna, { name: 'Annabel' });
    }
    case 'delete a person': {
      return sut.deleteSpacePerson(auth, space.id, c.ben);
    }
    case 'merge people': {
      return sut.mergeSpacePeople(auth, space.id, c.anna, { ids: [c.ben] });
    }
    case 'set the featured face': {
      return sut.updateSpacePersonRepresentativeFace(auth, space.id, c.anna, { assetFaceId: c.annaSecondFace });
    }
    case 'assign a face': {
      return sut.attachFaceToSpacePerson(auth, space.id, c.anna, c.freeFace);
    }
    case 'remove a face from a person': {
      return sut.detachFaceFromSpacePerson(auth, space.id, c.anna, c.annaSecondFace);
    }
    case 'draw a face': {
      return sut.createSpaceAssetFace(auth, space.id, c.photo.id, {
        x: 10,
        y: 10,
        width: 100,
        height: 100,
        imageWidth: 1000,
        imageHeight: 1000,
        spacePersonId: c.anna,
      });
    }
    case 'delete a drawn face': {
      return sut.deleteSpaceAssetFace(auth, space.id, c.drawnFace);
    }
    case 'confirm a suggestion': {
      return sut.confirmSpacePersonFaceSuggestion(auth, space.id, c.anna, c.freeFace);
    }
    case 'find duplicate people': {
      return sut.deduplicateSpacePeople(auth, space.id);
    }
    case 'link a library': {
      return sut.linkLibrary(auth, space.id, { libraryId: c.freeLibrary.id });
    }
    case 'unlink a library': {
      return sut.unlinkLibrary(auth, space.id, c.linkedLibrary.id);
    }
    case 'set own alias': {
      return sut.setSpacePersonAlias(auth, space.id, c.anna, { alias: 'Mum' });
    }
  }
};

const faceLink = (personId: string, faceId: string) => `${personId}:${faceId}`;

/** Whether an allowed operation made the change it names, compared with the state before it. */
const changed = (c: Case, operation: Operation, before: State, after: State, actorId: string): boolean => {
  const person = (id: string) => after.people.find((row) => row.id === id);
  switch (operation) {
    case 'create a person': {
      return after.people.some((row) => row.name === 'Clara') && after.people.length === before.people.length + 1;
    }
    case 'rename a person': {
      return person(c.anna)?.name === 'Annabel';
    }
    case 'delete a person': {
      return !person(c.ben) && !!person(c.anna);
    }
    case 'merge people': {
      return !person(c.ben) && after.personFaces.includes(faceLink(c.anna, c.benFace));
    }
    case 'set the featured face': {
      return person(c.anna)?.representativeFaceId === c.annaSecondFace;
    }
    case 'assign a face': {
      return after.personFaces.includes(faceLink(c.anna, c.freeFace));
    }
    case 'remove a face from a person': {
      return !after.personFaces.includes(faceLink(c.anna, c.annaSecondFace));
    }
    case 'draw a face': {
      return after.faces.length === before.faces.length + 1;
    }
    case 'delete a drawn face': {
      return !after.faces.includes(c.drawnFace);
    }
    case 'link a library': {
      return after.libraries.includes(c.freeLibrary.id);
    }
    case 'unlink a library': {
      return !after.libraries.includes(c.linkedLibrary.id);
    }
    case 'set own alias': {
      return after.aliases.some((row) => row.userId === actorId && row.alias === 'Mum');
    }
    default: {
      // Reads, the duplicate search (a queued job) and a suggestion with nothing pending change nothing here.
      return JSON.stringify(after) === JSON.stringify(before);
    }
  }
};

/** The operation an allowed write records when only the super-administrator role allowed it, or none. */
const auditOperation = (operation: Operation): string | undefined =>
  (
    ({
      'create a person': 'sharedSpace.person.create',
      'rename a person': 'sharedSpace.person.update',
      'delete a person': 'sharedSpace.person.delete',
      'merge people': 'sharedSpace.person.merge',
      'set the featured face': 'sharedSpace.person.update',
      'assign a face': 'sharedSpace.person.face.assign',
      'remove a face from a person': 'sharedSpace.person.face.unassign',
      'draw a face': 'sharedSpace.face.create',
      'delete a drawn face': 'sharedSpace.face.delete',
      'find duplicate people': 'sharedSpace.person.deduplicate',
      'link a library': 'sharedSpace.library.link',
      'unlink a library': 'sharedSpace.library.unlink',
    }) as Partial<Record<Operation, string>>
  )[operation];

describe('super-administration in a Space’s people', () => {
  it('uses every people, face and library tool of any Space only as a super-administrator, and records each change', async () => {
    const { sut, ctx } = setup();
    const grid: string[] = [];
    for (const actor of actors) {
      for (const operation of operations) {
        const c = await buildCase(ctx, actor);
        const label = `${actor}: ${operation}`;
        const before = await stateOf(c);

        let outcome: Outcome = 'allowed';
        try {
          await run(sut, c, operation);
        } catch (error) {
          expect(error, label).toBeInstanceOf(HttpException);
          outcome = 'denied';
        }

        expect(outcome, label).toBe(expected(actor, operation));
        grid.push(`${label} = ${outcome}`);

        const after = await stateOf(c);
        const audit = await auditOf(c.auth.user.id);
        if (outcome === 'denied') {
          expect(after, label).toEqual(before);
          expect(audit, label).toEqual([]);
          continue;
        }
        expect(changed(c, operation, before, after, c.auth.user.id), label).toBe(true);
        const recorded =
          (actor === 'super-administrator' || actor === 'super-administrator who is a viewer') &&
          auditOperation(operation);
        expect(
          audit.map(({ operation, ownerId, targetId }) => ({ operation, ownerId, targetId })),
          label,
        ).toEqual(recorded ? [{ operation: recorded, ownerId: c.creator.id, targetId: c.space.id }] : []);
      }
    }

    expect(grid.filter((line) => line.endsWith('= allowed') && /^(editor|super-administrator):/.test(line)))
      .toMatchInlineSnapshot(`
      [
        "editor: list people = allowed",
        "editor: open a person = allowed",
        "editor: list a photo's faces = allowed",
        "editor: create a person = allowed",
        "editor: rename a person = allowed",
        "editor: delete a person = allowed",
        "editor: merge people = allowed",
        "editor: set the featured face = allowed",
        "editor: assign a face = allowed",
        "editor: remove a face from a person = allowed",
        "editor: draw a face = allowed",
        "editor: delete a drawn face = allowed",
        "editor: confirm a suggestion = allowed",
        "editor: set own alias = allowed",
        "super-administrator: list people = allowed",
        "super-administrator: open a person = allowed",
        "super-administrator: list a photo's faces = allowed",
        "super-administrator: create a person = allowed",
        "super-administrator: rename a person = allowed",
        "super-administrator: delete a person = allowed",
        "super-administrator: merge people = allowed",
        "super-administrator: set the featured face = allowed",
        "super-administrator: assign a face = allowed",
        "super-administrator: remove a face from a person = allowed",
        "super-administrator: draw a face = allowed",
        "super-administrator: delete a drawn face = allowed",
        "super-administrator: confirm a suggestion = allowed",
        "super-administrator: find duplicate people = allowed",
        "super-administrator: link a library = allowed",
        "super-administrator: unlink a library = allowed",
      ]
    `);
    expect(grid.filter((line) => line.endsWith('= allowed')).length).toMatchInlineSnapshot(`65`);
  }, 180_000);

  it('records a person rename with its name before and after', async () => {
    const { sut, ctx } = setup();
    const c = await buildCase(ctx, 'super-administrator');
    await sut.updateSpacePerson(c.auth, c.space.id, c.anna, { name: 'Annabel', isHidden: true });
    const [entry] = await auditOf(c.auth.user.id);
    expect(entry.details).toEqual({
      personId: c.anna,
      fields: ['isHidden', 'name'],
      changes: { name: { from: 'Anna', to: 'Annabel' }, isHidden: { from: false, to: true } },
    });
  });
});
