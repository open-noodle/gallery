/**
Super-administration in Spaces: ACTOR × SERVER SETTING × OPERATION matrix
(specs/2026-11-22-super-administrator-design.md, "Spaces").

The access and RBAC oracles do not reach SharedSpaceService's role gates, so this file is the guarantee that a
super-administrator reads and manages any Space with owner authority without joining it, that nobody else gains
anything, and that a member's own settings stay with members.

  actors     the Space creator (owner), an editor, a viewer, a non-member ordinary administrator, a non-member
             super-administrator, a super-administrator who is a viewer member, a super-administrator using an API
             key, and a revoked super-administrator
  setting    the server's "editors can add members / change roles" switches, off and on (they change the editor's
             answer, and must not change anyone else's)
  operations the reads the Space pages make, every management write a super-administrator is given, and the
             member's own "hide from my timeline" switch

Expectations come from `expected` below, written from the design's rules without importing the production gates. Per
case the outcome matches; an allowed write leaves its change and exactly one audit entry when only the role allowed
it; a denied request leaves the Space, its members, photos, albums and folders, and the audit log unchanged. The
outcome grid is snapshotted.

Mutation-checked once each: removing the super-administrator arm of the manager gate, of the reader gate and of the
unlink gate, and dropping the record call of a write, each fails this spec.
*/
import { HttpException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { SharedSpaceRole, SystemMetadataKey } from 'src/enum.js';
import { SuperAdministratorRepository } from 'src/gallery/repositories/super-administrator.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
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
  'open the Space',
  'list members',
  'list albums',
  'rename',
  'turn on face recognition',
  'add a member',
  'make a member an editor',
  'remove a member',
  'add own photo',
  'remove a photo',
  'link own album',
  'unlink an album',
  'create a folder',
  'delete the Space',
  'hide from own timeline',
] as const;
type Operation = (typeof operations)[number];

const reads = new Set<Operation>(['open the Space', 'list members', 'list albums']);
const editorWrites = new Set<Operation>([
  'rename',
  'add own photo',
  'remove a photo',
  'link own album',
  'unlink an album',
  'create a folder',
]);
const memberManagement = new Set<Operation>(['add a member', 'make a member an editor']);

type Outcome = 'allowed' | 'denied';

const memberRoles: Partial<Record<Actor, SharedSpaceRole>> = {
  owner: SharedSpaceRole.Owner,
  editor: SharedSpaceRole.Editor,
  viewer: SharedSpaceRole.Viewer,
  'super-administrator who is a viewer': SharedSpaceRole.Viewer,
};

// The rules, restated. Owners do everything. Editors do the editor writes, and add members or change roles only when
// the server lets editors do so. Viewers read and set their own timeline. A super-administrator, member or not, reads
// and does every write with owner authority, but sets "my timeline" only through a real membership. API keys, revoked
// holders and ordinary administrators gain nothing.
const expected = (actor: Actor, editorsManage: boolean, operation: Operation): Outcome => {
  const role = memberRoles[actor];
  const superAdministrator = actor === 'super-administrator' || actor === 'super-administrator who is a viewer';
  const allow = (condition: boolean): Outcome => (condition ? 'allowed' : 'denied');

  if (operation === 'hide from own timeline') {
    return allow(!!role);
  }
  if (reads.has(operation)) {
    return allow(!!role || superAdministrator);
  }
  if (superAdministrator || role === SharedSpaceRole.Owner) {
    return 'allowed';
  }
  if (role === SharedSpaceRole.Editor) {
    return allow(editorWrites.has(operation) || (memberManagement.has(operation) && editorsManage));
  }
  return 'denied';
};

const setup = () => {
  const { sut, ctx } = newMediumService(SharedSpaceService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      PartnerRepository,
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

const setServerConfig = (ctx: MediumTestContext, editorsManage: boolean) =>
  ctx.get(SystemMetadataRepository).set(SystemMetadataKey.SystemConfig, {
    server: { spaceEditorsCanAddMembers: editorsManage, spaceEditorsCanChangeRoles: editorsManage },
  } as any);

const SPACE_NAME = 'Family';

/** One Space per case, so no write can leak into the next. */
const buildCase = async (ctx: MediumTestContext, actor: Actor) => {
  const { user: creator } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { user: viewer } = await ctx.newUser();
  const { user: target } = await ctx.newUser();
  const { user: outsider } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({
    name: SPACE_NAME,
    createdById: creator.id,
    faceRecognitionEnabled: false,
  });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: creator.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: viewer.id, role: SharedSpaceRole.Viewer });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: target.id, role: SharedSpaceRole.Viewer });

  const { asset: spacePhoto } = await ctx.newAsset({ ownerId: creator.id });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: spacePhoto.id, addedById: creator.id });
  const { album: spaceAlbum } = await ctx.newAlbum({ ownerId: creator.id });
  await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: spaceAlbum.id, addedById: creator.id });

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
  const { asset: ownPhoto } = await ctx.newAsset({ ownerId: actorId });
  const { album: ownAlbum } = await ctx.newAlbum({ ownerId: actorId });

  const auth =
    actor === 'super-administrator / api key'
      ? factory.auth({ user: { id: actorId, isAdmin }, apiKey: {} })
      : factory.auth({ user: { id: actorId, isAdmin }, session: {} });

  return { auth, space, creator, target, outsider, spacePhoto, spaceAlbum, ownPhoto, ownAlbum };
};

type Case = Awaited<ReturnType<typeof buildCase>>;

const column = async <T extends 'assetId' | 'albumId' | 'name'>(
  table: 'shared_space_asset' | 'shared_space_album' | 'shared_space_album_folder',
  name: T,
  spaceId: string,
) => {
  const rows = await database
    .selectFrom(table)
    .select(name as any)
    .where('spaceId', '=', spaceId)
    .execute();
  return rows.map((row) => (row as Record<T, string>)[name]);
};

const stateOf = async (spaceId: string) => ({
  space: await database
    .selectFrom('shared_space')
    .select(['name', 'faceRecognitionEnabled'])
    .where('id', '=', spaceId)
    .executeTakeFirst(),
  members: await database
    .selectFrom('shared_space_member')
    .select(['userId', 'role', 'showInTimeline'])
    .where('spaceId', '=', spaceId)
    .orderBy('userId')
    .execute(),
  assets: await column('shared_space_asset', 'assetId', spaceId),
  albums: await column('shared_space_album', 'albumId', spaceId),
  folders: await column('shared_space_album_folder', 'name', spaceId),
});
type State = Awaited<ReturnType<typeof stateOf>>;

// Row order is not part of the state: compare sets.
const normalized = (state: State) => ({
  ...state,
  assets: state.assets.toSorted(),
  albums: state.albums.toSorted(),
  folders: state.folders.toSorted(),
});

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
    case 'open the Space': {
      return sut.get(auth, space.id);
    }
    case 'list members': {
      return sut.getMembers(auth, space.id);
    }
    case 'list albums': {
      return sut.getLinkedAlbums(auth, space.id);
    }
    case 'rename': {
      return sut.update(auth, space.id, { name: 'Renamed' });
    }
    case 'turn on face recognition': {
      return sut.update(auth, space.id, { faceRecognitionEnabled: true });
    }
    case 'add a member': {
      return sut.addMember(auth, space.id, { userId: c.outsider.id });
    }
    case 'make a member an editor': {
      return sut.updateMember(auth, space.id, c.target.id, { role: SharedSpaceRole.Editor });
    }
    case 'remove a member': {
      return sut.removeMember(auth, space.id, c.target.id);
    }
    case 'add own photo': {
      return sut.addAssets(auth, space.id, { assetIds: [c.ownPhoto.id] });
    }
    case 'remove a photo': {
      return sut.removeAssets(auth, space.id, { assetIds: [c.spacePhoto.id] });
    }
    case 'link own album': {
      return sut.linkAlbum(auth, space.id, c.ownAlbum.id);
    }
    case 'unlink an album': {
      return sut.unlinkAlbum(auth, space.id, c.spaceAlbum.id);
    }
    case 'create a folder': {
      return sut.createAlbumFolder(auth, space.id, { name: 'Trips' });
    }
    case 'delete the Space': {
      return sut.remove(auth, space.id);
    }
    case 'hide from own timeline': {
      return sut.updateMemberTimeline(auth, space.id, { showInTimeline: false });
    }
  }
};

/** What an allowed operation changes, applied to the state before it. */
const change = (c: Case, operation: Operation, before: State, actorId: string): State => {
  const members = (update: (m: State['members']) => State['members']) => ({
    ...before,
    members: update(before.members),
  });
  switch (operation) {
    case 'rename': {
      return { ...before, space: { ...before.space!, name: 'Renamed' } };
    }
    case 'turn on face recognition': {
      return { ...before, space: { ...before.space!, faceRecognitionEnabled: true } };
    }
    case 'add a member': {
      return members((m) =>
        [...m, { userId: c.outsider.id, role: SharedSpaceRole.Viewer, showInTimeline: true }].toSorted((a, b) =>
          a.userId.localeCompare(b.userId),
        ),
      );
    }
    case 'make a member an editor': {
      return members((m) =>
        m.map((row) => (row.userId === c.target.id ? { ...row, role: SharedSpaceRole.Editor } : row)),
      );
    }
    case 'remove a member': {
      return members((m) => m.filter((row) => row.userId !== c.target.id));
    }
    case 'add own photo': {
      return { ...before, assets: [...before.assets, c.ownPhoto.id] };
    }
    case 'remove a photo': {
      return { ...before, assets: before.assets.filter((id) => id !== c.spacePhoto.id) };
    }
    case 'link own album': {
      return { ...before, albums: [...before.albums, c.ownAlbum.id] };
    }
    case 'unlink an album': {
      return { ...before, albums: before.albums.filter((id) => id !== c.spaceAlbum.id) };
    }
    case 'create a folder': {
      return { ...before, folders: [...before.folders, 'Trips'] };
    }
    case 'delete the Space': {
      return { space: undefined, members: [], assets: [], albums: [], folders: [] };
    }
    case 'hide from own timeline': {
      return members((m) => m.map((row) => (row.userId === actorId ? { ...row, showInTimeline: false } : row)));
    }
    default: {
      return before;
    }
  }
};

/** The audit entry an allowed write leaves when only the super-administrator role allowed it. */
const auditEntry = (c: Case, operation: Operation) => {
  const entry = (name: string, details: object) => [
    { operation: name, ownerId: c.creator.id, targetId: c.space.id, details },
  ];
  switch (operation) {
    case 'rename': {
      return entry('sharedSpace.update', {
        fields: ['name'],
        changes: { name: { from: SPACE_NAME, to: 'Renamed' } },
      });
    }
    case 'turn on face recognition': {
      return entry('sharedSpace.update', {
        fields: ['faceRecognitionEnabled'],
        changes: { faceRecognitionEnabled: { from: false, to: true } },
      });
    }
    case 'add a member': {
      return entry('sharedSpace.member.add', { userId: c.outsider.id, role: SharedSpaceRole.Viewer });
    }
    case 'make a member an editor': {
      return entry('sharedSpace.member.update', {
        userId: c.target.id,
        role: SharedSpaceRole.Editor,
        previousRole: SharedSpaceRole.Viewer,
      });
    }
    case 'remove a member': {
      return entry('sharedSpace.member.remove', { userId: c.target.id });
    }
    case 'add own photo': {
      return entry('sharedSpace.asset.add', { count: 1 });
    }
    case 'remove a photo': {
      return entry('sharedSpace.asset.remove', { count: 1 });
    }
    case 'link own album': {
      return entry('sharedSpace.album.link', { albumId: c.ownAlbum.id });
    }
    case 'unlink an album': {
      return entry('sharedSpace.album.unlink', { albumId: c.spaceAlbum.id });
    }
    case 'create a folder': {
      return entry('sharedSpace.folder.create', { name: 'Trips' });
    }
    case 'delete the Space': {
      return entry('sharedSpace.delete', { name: SPACE_NAME });
    }
    default: {
      return [];
    }
  }
};

describe('super-administration in Spaces', () => {
  it('reads and manages any Space with owner authority only for a super-administrator, and records each change', async () => {
    const { sut, ctx } = setup();
    const grid: string[] = [];
    for (const editorsManage of [false, true]) {
      await setServerConfig(ctx, editorsManage);
      for (const actor of actors) {
        for (const operation of operations) {
          const c = await buildCase(ctx, actor);
          const label = `editors manage=${editorsManage} / ${actor}: ${operation}`;
          const before = await stateOf(c.space.id);

          let outcome: Outcome = 'allowed';
          try {
            await run(sut, c, operation);
          } catch (error) {
            expect(error, label).toBeInstanceOf(HttpException);
            outcome = 'denied';
          }

          expect(outcome, label).toBe(expected(actor, editorsManage, operation));
          grid.push(`${label} = ${outcome}`);

          const after = await stateOf(c.space.id);
          const audit = await auditOf(c.auth.user.id);
          if (outcome === 'denied') {
            expect(after, label).toEqual(before);
            expect(audit, label).toEqual([]);
            continue;
          }
          expect(normalized(after), label).toEqual(normalized(change(c, operation, before, c.auth.user.id)));
          // Only the role's own grants are recorded: an owner or editor acting on their membership leaves nothing,
          // and so does the viewer-member super-administrator's own timeline switch.
          const recorded =
            (actor === 'super-administrator' || actor === 'super-administrator who is a viewer') &&
            !reads.has(operation) &&
            operation !== 'hide from own timeline';
          expect(audit, label).toEqual(recorded ? auditEntry(c, operation) : []);
        }
      }
    }

    // The grid for the default setting, where the super-administrator's authority shows against the editor's.
    expect(
      grid
        .filter((line) => line.startsWith('editors manage=false / ') && line.endsWith('= allowed'))
        .filter((line) => / \/ (editor|super-administrator|super-administrator who is a viewer):/.test(line)),
    ).toMatchInlineSnapshot(`
      [
        "editors manage=false / editor: open the Space = allowed",
        "editors manage=false / editor: list members = allowed",
        "editors manage=false / editor: list albums = allowed",
        "editors manage=false / editor: rename = allowed",
        "editors manage=false / editor: add own photo = allowed",
        "editors manage=false / editor: remove a photo = allowed",
        "editors manage=false / editor: link own album = allowed",
        "editors manage=false / editor: unlink an album = allowed",
        "editors manage=false / editor: create a folder = allowed",
        "editors manage=false / editor: hide from own timeline = allowed",
        "editors manage=false / super-administrator: open the Space = allowed",
        "editors manage=false / super-administrator: list members = allowed",
        "editors manage=false / super-administrator: list albums = allowed",
        "editors manage=false / super-administrator: rename = allowed",
        "editors manage=false / super-administrator: turn on face recognition = allowed",
        "editors manage=false / super-administrator: add a member = allowed",
        "editors manage=false / super-administrator: make a member an editor = allowed",
        "editors manage=false / super-administrator: remove a member = allowed",
        "editors manage=false / super-administrator: add own photo = allowed",
        "editors manage=false / super-administrator: remove a photo = allowed",
        "editors manage=false / super-administrator: link own album = allowed",
        "editors manage=false / super-administrator: unlink an album = allowed",
        "editors manage=false / super-administrator: create a folder = allowed",
        "editors manage=false / super-administrator: delete the Space = allowed",
        "editors manage=false / super-administrator who is a viewer: open the Space = allowed",
        "editors manage=false / super-administrator who is a viewer: list members = allowed",
        "editors manage=false / super-administrator who is a viewer: list albums = allowed",
        "editors manage=false / super-administrator who is a viewer: rename = allowed",
        "editors manage=false / super-administrator who is a viewer: turn on face recognition = allowed",
        "editors manage=false / super-administrator who is a viewer: add a member = allowed",
        "editors manage=false / super-administrator who is a viewer: make a member an editor = allowed",
        "editors manage=false / super-administrator who is a viewer: remove a member = allowed",
        "editors manage=false / super-administrator who is a viewer: add own photo = allowed",
        "editors manage=false / super-administrator who is a viewer: remove a photo = allowed",
        "editors manage=false / super-administrator who is a viewer: link own album = allowed",
        "editors manage=false / super-administrator who is a viewer: unlink an album = allowed",
        "editors manage=false / super-administrator who is a viewer: create a folder = allowed",
        "editors manage=false / super-administrator who is a viewer: delete the Space = allowed",
        "editors manage=false / super-administrator who is a viewer: hide from own timeline = allowed",
      ]
    `);
    expect(grid.filter((line) => line.endsWith('= allowed')).length).toMatchInlineSnapshot(`118`);
  }, 120_000);
});
