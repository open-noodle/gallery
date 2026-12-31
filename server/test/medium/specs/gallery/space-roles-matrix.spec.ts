/**
Proof of concept for configurable space roles: who may act on a photo another member owns.

The expected column is written out from the design, not computed from `rolePresets`:
  - the caller's role in a space must hold the capability, AND
  - the photo's owner, as a member of that same space, must have delegated it.
*/
import { BadRequestException, ForbiddenException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { AssetStatus, AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { GalleryDuplicateRepository } from 'src/gallery/repositories/gallery-duplicate.repository.js';
import { SpaceCapability as Can, type DelegableCapability } from 'src/gallery/utils/space-roles.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TrashRepository } from 'src/repositories/trash.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { BaseService } from 'src/services/base.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TrashService } from 'src/services/trash.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;
beforeAll(async () => {
  database = await getKyselyDB();
});

const auth = (user: { id: string }) => factory.auth({ user: { id: user.id } });

const setup = async () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AssetFavoriteRepository,
      AssetJobRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      GalleryDuplicateRepository,
      SharedSpaceRepository,
      StackRepository,
      SystemMetadataRepository,
      TrashRepository,
      UserRepository,
    ],
    mock: [
      ResourceRepository,
      EventRepository,
      JobRepository,
      LoggingRepository,
      StorageRepository,
      WebsocketRepository,
    ],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const { user: host } = await ctx.newUser();
  const { user: member } = await ctx.newUser();
  const { user: actor } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: host.id, faceRecognitionEnabled: false });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: host.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
  const { asset } = await ctx.newAsset({ ownerId: member.id });
  await ctx.newExif({ assetId: asset.id, exifImageHeight: 100, exifImageWidth: 100 });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: member.id });

  const spaces = ctx.getService(SharedSpaceService);
  const read = () =>
    database
      .selectFrom('asset')
      .select(['status', 'deletedAt', 'visibility'])
      .where('id', '=', asset.id)
      .executeTakeFirstOrThrow();
  const custom = async (user: { id: string }, capabilities: Can[]) => {
    const role = await spaces.saveRole(auth(host), space.id, { name: 'Custom', capabilities });
    await spaces.assignRole(auth(host), space.id, user.id, role.id);
    return role;
  };
  return {
    ctx,
    auth,
    host,
    member,
    actor,
    space,
    asset,
    spaces,
    read,
    custom,
    assets: ctx.getService(AssetService),
    trash: ctx.getService(TrashService),
  };
};

type Actor =
  'owner' | 'editor' | 'viewer' | 'custom:archive' | 'custom:trash' | 'custom:edit' | 'non-member' | 'admin non-member';
const actors: Actor[] = [
  'owner',
  'editor',
  'viewer',
  'custom:archive',
  'custom:trash',
  'custom:edit',
  'non-member',
  'admin non-member',
];
const delegations: DelegableCapability[][] = [
  [],
  [Can.AssetEdit],
  [Can.AssetArchive],
  [Can.AssetTrash],
  [Can.AssetEdit, Can.AssetArchive, Can.AssetTrash],
];

// Which roles hold the right; it then also needs the photo owner's delegation.
const mayEdit = new Set<Actor>(['owner', 'editor', 'custom:edit']);
const mayArchive = new Set<Actor>(['owner', 'custom:archive']);
const mayTrash = new Set<Actor>(['owner', 'custom:trash']);

const attempt = async (promise: Promise<unknown>) => {
  try {
    await promise;
    return 'allowed';
  } catch (error) {
    // Any other error is a broken test, not a refusal.
    if (error instanceof ForbiddenException || error instanceof BadRequestException) {
      return 'denied';
    }
    throw error;
  }
};

describe('acting on another member’s photo', () => {
  const cases = actors.flatMap((who) => delegations.map((delegates) => ({ who, delegates })));

  it.each(cases)('$who, owner delegates $delegates', async ({ who, delegates }) => {
    const {
      ctx,
      auth,
      host,
      member,
      actor: outsider,
      space,
      asset,
      spaces,
      assets,
      trash,
      custom,
      read,
    } = await setup();
    const actor = who === 'owner' ? host : outsider;
    if (who === 'editor' || who === 'viewer') {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: who });
    } else if (who.startsWith('custom')) {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: SharedSpaceRole.Viewer });
      await custom(actor, [who.replace('custom:', 'asset.') as Can]);
    }
    await spaces.updateDelegation(auth(member), space.id, delegates);
    const caller = factory.auth({ user: { id: actor.id, isAdmin: who === 'admin non-member' } });

    const edit = mayEdit.has(who) && delegates.includes(Can.AssetEdit) ? 'allowed' : 'denied';
    const archive = mayArchive.has(who) && delegates.includes(Can.AssetArchive) ? 'allowed' : 'denied';
    const bin = mayTrash.has(who) && delegates.includes(Can.AssetTrash) ? 'allowed' : 'denied';

    expect(await attempt(assets.updateAll(caller, { ids: [asset.id], description: 'x' }))).toBe(edit);
    const { Archive, Timeline, Hidden, Locked } = AssetVisibility;
    expect(await attempt(assets.updateAll(caller, { ids: [asset.id], visibility: Archive }))).toBe(archive);
    expect(await read()).toMatchObject({ visibility: archive === 'allowed' ? Archive : Timeline });
    expect(await attempt(assets.update(caller, asset.id, { visibility: Timeline }))).toBe(archive);
    // A second field in the same request needs its own right.
    const both = archive === 'allowed' && edit === 'allowed' ? 'allowed' : 'denied';
    const mixed = { ids: [asset.id], visibility: Timeline, description: 'y' };
    expect(await attempt(assets.updateAll(caller, mixed))).toBe(both);

    // Owner-only whatever the role: hiding, locking, and deleting for good.
    for (const visibility of [Hidden, Locked]) {
      expect(await attempt(assets.updateAll(caller, { ids: [asset.id], visibility }))).toBe('denied');
      expect(await attempt(assets.update(caller, asset.id, { visibility }))).toBe('denied');
    }
    expect(await attempt(assets.deleteAll(caller, { ids: [asset.id], force: true }))).toBe('denied');
    expect(await read()).toMatchObject({ status: AssetStatus.Active, deletedAt: null, visibility: 'timeline' });

    expect(await attempt(assets.deleteAll(caller, { ids: [asset.id] }))).toBe(bin);
    expect(await read()).toMatchObject({ status: bin === 'allowed' ? AssetStatus.Trashed : AssetStatus.Active });
    if (bin === 'denied') {
      return;
    }
    expect(await attempt(trash.restoreAssets(caller, { ids: [asset.id] }))).toBe('allowed');
    expect(await read()).toMatchObject({ status: AssetStatus.Active, deletedAt: null });
  });
});

describe('boundaries', () => {
  it('does not combine a role in one space with a delegation in another', async () => {
    const { ctx, auth, member, actor, space, asset, spaces, assets, custom, host } = await setup();
    // Space 1: the actor may trash, the photo owner has not delegated it.
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: SharedSpaceRole.Viewer });
    await custom(actor, [Can.AssetTrash]);
    // Space 2: delegated, but the actor is only a viewer.
    const { space: second } = await ctx.newSharedSpace({ createdById: host.id });
    await ctx.newSharedSpaceMember({ spaceId: second.id, userId: member.id });
    await ctx.newSharedSpaceMember({ spaceId: second.id, userId: actor.id });
    await ctx.newSharedSpaceAsset({ spaceId: second.id, assetId: asset.id, addedById: member.id });
    await spaces.updateDelegation(auth(member), second.id, [Can.AssetTrash]);

    expect(await attempt(assets.deleteAll(auth(actor), { ids: [asset.id] }))).toBe('denied');
  });

  it('cannot restore what the owner trashed, also after an earlier delegated trash', async () => {
    const { auth, host, member, space, asset, spaces, assets, trash } = await setup();
    await spaces.updateDelegation(auth(member), space.id, [Can.AssetTrash]);
    await assets.deleteAll(auth(host), { ids: [asset.id] });
    await trash.restoreAssets(auth(member), { ids: [asset.id] });
    await assets.deleteAll(auth(member), { ids: [asset.id] });

    expect(await attempt(trash.restoreAssets(auth(host), { ids: [asset.id] }))).toBe('denied');
    expect(await attempt(trash.restoreAssets(auth(member), { ids: [asset.id] }))).toBe('allowed');
  });

  it('lets a role manager hand out only rights they hold, and not to themselves', async () => {
    const { ctx, auth, actor, member, space, spaces, custom } = await setup();
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: SharedSpaceRole.Viewer });
    const own = await custom(actor, [Can.RoleManage, Can.AssetAdd]);
    const as = auth(actor);

    const allowed = await spaces.saveRole(as, space.id, { name: 'Adder', capabilities: [Can.AssetAdd] });
    expect(await attempt(spaces.assignRole(as, space.id, member.id, allowed.id))).toBe('allowed');
    expect(await attempt(spaces.saveRole(as, space.id, { name: 'Up', capabilities: [Can.AssetTrash] }))).toBe('denied');
    expect(await attempt(spaces.saveRole(as, space.id, { id: own.id, name: 'Up', capabilities: [] }))).toBe('denied');
    expect(await attempt(spaces.assignRole(as, space.id, actor.id, allowed.id))).toBe('denied');
  });

  it('splits what "editor" bundles: a contributor adds photos but edits and removes nothing', async () => {
    const { ctx, auth, actor, space, asset, spaces, assets, custom } = await setup();
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: SharedSpaceRole.Viewer });
    await custom(actor, [Can.AssetAdd]);
    const { asset: mine } = await ctx.newAsset({ ownerId: actor.id });
    const as = auth(actor);

    expect(await attempt(spaces.addAssets(as, space.id, { assetIds: [mine.id] }))).toBe('allowed');
    expect(await attempt(spaces.removeAssets(as, space.id, { assetIds: [asset.id] }))).toBe('denied');
    expect(await attempt(assets.updateAll(as, { ids: [asset.id], description: 'x' }))).toBe('denied');
    // Checks not converted to capabilities read the projected role, so they stay closed.
    expect(await attempt(spaces.update(as, space.id, { name: 'x' }))).toBe('denied');
  });

  it('follows a change to the role at once, and re-projects the role older apps read', async () => {
    const { ctx, auth, host, actor, space, spaces, custom } = await setup();
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: actor.id, role: SharedSpaceRole.Viewer });
    const role = await custom(actor, [Can.AssetAdd]);
    const projected = async () => {
      const member = await ctx.get(SharedSpaceRepository).getMember(space.id, actor.id);
      return member?.role;
    };

    expect(await projected()).toBe('viewer');
    const full = [Can.AssetAdd, Can.AssetRemove, Can.AssetEdit];
    await spaces.saveRole(auth(host), space.id, { id: role.id, name: 'Full', capabilities: full });
    expect(await projected()).toBe('editor');
  });
});
