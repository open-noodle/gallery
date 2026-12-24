import { BadRequestException, ForbiddenException, HttpException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { randomUUID } from 'node:crypto';
import { AssetJobName } from 'src/dtos/asset.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { UserAdminUpdateDto } from 'src/dtos/user.dto.js';
import {
  AlbumUserRole,
  AssetStatus,
  AssetVisibility,
  Permission,
  SharedLinkType,
  SharedSpaceRole,
  UserStatus,
} from 'src/enum.js';
import { GalleryDuplicateRepository } from 'src/gallery/repositories/gallery-duplicate.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { SuperAdministratorRepository } from 'src/gallery/repositories/super-administrator.repository.js';
import { SuperAdministratorService } from 'src/gallery/services/super-administrator.service.js';
import { peekAssetEditAccess, requireSpaceShareAccess } from 'src/gallery/utils/access-grants.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { DuplicateRepository } from 'src/repositories/duplicate.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { OcrRepository } from 'src/repositories/ocr.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedLinkAssetRepository } from 'src/repositories/shared-link-asset.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { TrashRepository } from 'src/repositories/trash.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { BaseService } from 'src/services/base.service.js';
import { PersonService } from 'src/services/person.service.js';
import { SharedLinkService } from 'src/services/shared-link.service.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { TagService } from 'src/services/tag.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { TrashService } from 'src/services/trash.service.js';
import { UserAdminService } from 'src/services/user-admin.service.js';
import { checkAccess } from 'src/utils/access.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

afterAll(async () => database?.destroy());

const newContext = () => {
  const { ctx } = newMediumService(BaseService, {
    database,
    real: [
      AccessRepository,
      AlbumRepository,
      AssetEditRepository,
      AssetFavoriteRepository,
      AssetJobRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      DuplicateRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      GalleryDuplicateRepository,
      PartnerRepository,
      PersonRepository,
      SharedLinkAssetRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SpaceAlbumRepository,
      StackRepository,
      SuperAdministratorRepository,
      SystemMetadataRepository,
      TagRepository,
      TrashRepository,
      UserRepository,
    ],
    mock: [
      EventRepository,
      JobRepository,
      LoggingRepository,
      MapRepository,
      OcrRepository,
      ResourceRepository,
      StorageRepository,
      WebsocketRepository,
    ],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  ctx.getMock(WebsocketRepository).clientSend.mockReturnValue();
  return ctx;
};

type Context = ReturnType<typeof newContext>;

const audit = (actorId: string) =>
  // Each operation commits in its own transaction, so createdAt (the transaction start) orders them.
  database
    .selectFrom('super_administrator_activity')
    .selectAll()
    .where('actorId', '=', actorId)
    .orderBy('createdAt')
    .execute();

const contentAudit = (actorId: string) =>
  audit(actorId).then((rows) => rows.filter(({ operation }) => !operation.startsWith('role.')));

const holders = async () => {
  const rows = await database.selectFrom('super_administrator').select('userId').execute();
  return rows.map(({ userId }) => userId).toSorted();
};

const operations = (actorId: string) => audit(actorId).then((rows) => rows.map(({ operation }) => operation));

const requesters = [
  'super-administrator',
  'super-administrator / api key',
  'super-administrator / shared link',
  'revoked super-administrator',
  'demoted super-administrator',
  'deactivated super-administrator',
  'ordinary administrator',
  'normal user',
] as const;
type Requester = (typeof requesters)[number];

const newRequester = async (ctx: Context, requester: Requester): Promise<AuthDto> => {
  const repository = ctx.get(SuperAdministratorRepository);
  const isAdmin = requester !== 'normal user';
  const { user } = await ctx.newUser({ isAdmin });
  if (requester.includes('super-administrator')) {
    await repository.grantFromOperator(user.id);
  }
  switch (requester) {
    case 'revoked super-administrator': {
      await repository.revokeFromOperator(user.id);

      break;
    }
    case 'demoted super-administrator': {
      await database.updateTable('user').set({ isAdmin: false }).where('id', '=', user.id).execute();

      break;
    }
    case 'deactivated super-administrator': {
      await database.updateTable('user').set({ status: UserStatus.Deleted }).where('id', '=', user.id).execute();

      break;
    }
    // No default
  }
  const demoted = requester === 'demoted super-administrator';
  switch (requester) {
    case 'super-administrator / api key': {
      return factory.auth({ user: { id: user.id, isAdmin }, apiKey: {} });
    }
    case 'super-administrator / shared link': {
      return factory.auth({ user: { id: user.id, isAdmin }, sharedLink: { allowUpload: true, allowDownload: true } });
    }
    default: {
      return factory.auth({ user: { id: user.id, isAdmin: isAdmin && !demoted }, session: {} });
    }
  }
};

const assetState = (id: string) =>
  database
    .selectFrom('asset')
    .leftJoin('asset_exif', 'asset_exif.assetId', 'asset.id')
    .select(['asset.ownerId', 'asset.visibility', 'asset.deletedAt', 'asset.status', 'asset_exif.description'])
    .select((eb) => [
      eb
        .selectFrom('tag_asset')
        .whereRef('tag_asset.assetId', '=', 'asset.id')
        .select((eb) => eb.fn.countAll<number>().as('count'))
        .as('tagCount'),
      eb
        .selectFrom('asset_face')
        .whereRef('asset_face.assetId', '=', 'asset.id')
        .select((eb) => eb.fn.countAll<number>().as('count'))
        .as('faceCount'),
      eb
        .selectFrom('asset_metadata')
        .whereRef('asset_metadata.assetId', '=', 'asset.id')
        .select((eb) => eb.fn.countAll<number>().as('count'))
        .as('metadataCount'),
    ])
    .where('asset.id', '=', id)
    .executeTakeFirstOrThrow();

type Outcome = 'allowed' | 'denied';

const attempt = async (action: () => Promise<unknown>): Promise<Outcome> => {
  try {
    await action();
    return 'allowed';
  } catch (error) {
    expect(error).toBeInstanceOf(HttpException);
    return 'denied';
  }
};

const faceBox = { imageWidth: 200, imageHeight: 200, x: 10, y: 10, width: 50, height: 50 };

const newPhoto = async (ctx: Context, dto: { ownerId: string; visibility?: AssetVisibility }) => {
  const { asset } = await ctx.newAsset({ ...dto, width: 200, height: 200 });
  await ctx.newExif({ assetId: asset.id, description: 'original', exifImageWidth: 200, exifImageHeight: 200 });
  return asset;
};

describe('super-administrator access to other users content', () => {
  const states = ['timeline', 'archive', 'hidden', 'locked'] as const;
  const contentOperations = [
    'read',
    'download',
    'edit',
    'tag',
    'draw a face',
    'set metadata',
    'run a job',
    'archive',
    'move to locked',
    'add to album',
    'trash',
    'delete permanently',
  ] as const;
  type ContentOperation = (typeof contentOperations)[number];

  // Truth table, written independently of the grants: only an active super-administrator signed in with a session
  // reaches another user's content, never Locked content, and never to lock it or delete it permanently.
  const superAdministratorOperations = new Set<ContentOperation>([
    'read',
    'download',
    'edit',
    'tag',
    'draw a face',
    'set metadata',
    'run a job',
    'archive',
    'add to album',
    'trash',
  ]);
  const expected = (requester: Requester, state: (typeof states)[number], operation: ContentOperation): Outcome =>
    requester === 'super-administrator' && state !== 'locked' && superAdministratorOperations.has(operation)
      ? 'allowed'
      : 'denied';

  // The audit entry each allowed write leaves, with the fields an edit set.
  // An edit records each value before and after; archiving an asset already archived changes no value.
  const auditOperations = (
    state: string,
  ): Partial<Record<ContentOperation, { operation: string; details: object | null }>> => ({
    edit: {
      operation: Permission.AssetUpdate,
      details: {
        fields: ['description'],
        changes: { description: { from: 'original', to: 'edited by an administrator' } },
      },
    },
    tag: {
      operation: Permission.AssetUpdate,
      details: { fields: ['tags'], changes: { tags: { from: null, to: 'holiday' } } },
    },
    'draw a face': { operation: Permission.AssetUpdate, details: null },
    'set metadata': { operation: Permission.AssetUpdate, details: null },
    'run a job': { operation: Permission.AssetUpdate, details: null },
    archive: {
      operation: Permission.AssetUpdate,
      details:
        state === AssetVisibility.Archive
          ? { fields: ['visibility'] }
          : { fields: ['visibility'], changes: { visibility: { from: state, to: AssetVisibility.Archive } } },
    },
    'add to album': { operation: Permission.AssetShare, details: null },
    trash: { operation: 'asset.trash', details: null },
  });

  it('grants each operation exactly as the truth table says and leaves denied assets unchanged', async () => {
    const grid: string[] = [];
    for (const requester of requesters) {
      for (const state of states) {
        const ctx = newContext();
        const { user: owner } = await ctx.newUser();
        const auth = await newRequester(ctx, requester);
        const assets = ctx.getService(AssetService);
        const access = ctx.get(AccessRepository);
        const { tag } = await ctx.newTag({ userId: auth.user.id, value: 'holiday' });
        const { person } = await ctx.newPerson({ ownerId: auth.user.id });
        const queued = () => ctx.getMock(JobRepository).queueAll.mock.calls.length;
        const run: Record<ContentOperation, (id: string) => Promise<unknown>> = {
          read: (id) => assets.get(auth, id),
          download: (id) => checkAccessOrFail(access, auth, Permission.AssetDownload, id),
          edit: (id) => assets.update(auth, id, { description: 'edited by an administrator' }),
          // Tagging skips the photos the caller may not edit instead of failing.
          tag: async (id) => {
            const { count } = await ctx
              .getService(TagService)
              .bulkTagAssets(auth, { tagIds: [tag.id], assetIds: [id] });
            if (count === 0) {
              throw new BadRequestException('Nothing was tagged');
            }
          },
          'draw a face': (id) =>
            ctx.getService(PersonService).createFace(auth, { assetId: id, personId: person.personGroupId, ...faceBox }),
          'set metadata': (id) => assets.upsertMetadata(auth, id, { items: [{ key: 'test', value: { a: 1 } }] }),
          'run a job': (id) => assets.run(auth, { assetIds: [id], name: AssetJobName.REFRESH_METADATA }),
          archive: (id) => assets.updateAll(auth, { ids: [id], visibility: AssetVisibility.Archive }),
          'move to locked': (id) => assets.updateAll(auth, { ids: [id], visibility: AssetVisibility.Locked }),
          'add to album': (id) => checkAccessOrFail(access, auth, Permission.AssetShare, id),
          trash: (id) => assets.deleteAll(auth, { ids: [id] }),
          'delete permanently': (id) => assets.deleteAll(auth, { ids: [id], force: true }),
        };

        for (const operation of contentOperations) {
          const asset = await newPhoto(ctx, { ownerId: owner.id, visibility: state as AssetVisibility });
          const before = await assetState(asset.id);
          const queuedBefore = queued();
          const priorAudit = await contentAudit(auth.user.id);

          const outcome = await attempt(() => run[operation](asset.id));
          const label = `${requester} / ${state}: ${operation}`;
          expect(outcome, label).toBe(expected(requester, state, operation));
          grid.push(`${label} = ${outcome}`);

          const after = await assetState(asset.id);
          const allAudit = await contentAudit(auth.user.id);
          const newAudit = allAudit.slice(priorAudit.length);
          expect(after.ownerId, label).toBe(owner.id);
          if (outcome === 'denied') {
            expect(after, label).toEqual(before);
            expect(newAudit, label).toEqual([]);
            expect(queued(), label).toBe(queuedBefore);
            continue;
          }
          switch (operation) {
            case 'edit': {
              expect(after.description, label).toBe('edited by an administrator');
              break;
            }
            case 'tag': {
              expect(after.tagCount, label).toBe(1);
              break;
            }
            case 'draw a face': {
              expect(after.faceCount, label).toBe(1);
              break;
            }
            case 'set metadata': {
              expect(after.metadataCount, label).toBe(1);
              break;
            }
            case 'run a job': {
              expect(queued(), label).toBe(queuedBefore + 1);
              break;
            }
            case 'archive': {
              expect(after.visibility, label).toBe(AssetVisibility.Archive);
              break;
            }
            case 'trash': {
              expect(after.status, label).toBe(AssetStatus.Trashed);
              expect(after.deletedAt, label).not.toBeNull();
              break;
            }
            default: {
              expect(after, label).toEqual(before);
            }
          }
          const entry = auditOperations(state)[operation];
          expect(
            newAudit.map(({ operation, ownerId, targetId, details }) => ({ operation, ownerId, targetId, details })),
            label,
          ).toEqual(entry ? [{ ...entry, ownerId: owner.id, targetId: asset.id }] : []);
        }
      }
    }
    expect(grid.filter((line) => line.endsWith('= allowed'))).toMatchInlineSnapshot(`
      [
        "super-administrator / timeline: read = allowed",
        "super-administrator / timeline: download = allowed",
        "super-administrator / timeline: edit = allowed",
        "super-administrator / timeline: tag = allowed",
        "super-administrator / timeline: draw a face = allowed",
        "super-administrator / timeline: set metadata = allowed",
        "super-administrator / timeline: run a job = allowed",
        "super-administrator / timeline: archive = allowed",
        "super-administrator / timeline: add to album = allowed",
        "super-administrator / timeline: trash = allowed",
        "super-administrator / archive: read = allowed",
        "super-administrator / archive: download = allowed",
        "super-administrator / archive: edit = allowed",
        "super-administrator / archive: tag = allowed",
        "super-administrator / archive: draw a face = allowed",
        "super-administrator / archive: set metadata = allowed",
        "super-administrator / archive: run a job = allowed",
        "super-administrator / archive: archive = allowed",
        "super-administrator / archive: add to album = allowed",
        "super-administrator / archive: trash = allowed",
        "super-administrator / hidden: read = allowed",
        "super-administrator / hidden: download = allowed",
        "super-administrator / hidden: edit = allowed",
        "super-administrator / hidden: tag = allowed",
        "super-administrator / hidden: draw a face = allowed",
        "super-administrator / hidden: set metadata = allowed",
        "super-administrator / hidden: run a job = allowed",
        "super-administrator / hidden: archive = allowed",
        "super-administrator / hidden: add to album = allowed",
        "super-administrator / hidden: trash = allowed",
      ]
    `);
  }, 60_000);

  it('records only the photos a tagging changed, with their tags before and after, and tells each owner once', async () => {
    const ctx = newContext();
    const auth = await newRequester(ctx, 'super-administrator');
    const { user: alice } = await ctx.newUser();
    const { user: bob } = await ctx.newUser();
    const [first, second, tagged, locked, bobs, own] = [
      await newPhoto(ctx, { ownerId: alice.id }),
      await newPhoto(ctx, { ownerId: alice.id }),
      await newPhoto(ctx, { ownerId: alice.id }),
      await newPhoto(ctx, { ownerId: alice.id, visibility: AssetVisibility.Locked }),
      await newPhoto(ctx, { ownerId: bob.id }),
      await newPhoto(ctx, { ownerId: auth.user.id }),
    ];
    const { tag: beach } = await ctx.newTag({ userId: auth.user.id, value: 'beach' });
    const { tag: summer } = await ctx.newTag({ userId: auth.user.id, value: 'summer' });
    const { tag: alices } = await ctx.newTag({ userId: alice.id, value: 'family' });
    await ctx.newTagAsset({ tagIds: [alices.id, beach.id], assetIds: [first.id] });
    await ctx.newTagAsset({ tagIds: [beach.id, summer.id], assetIds: [tagged.id] });
    const tags = ctx.getService(TagService);
    const assetIds = [first, second, tagged, locked, bobs, own].map(({ id }) => id);

    // The owner's own tag on the photo stays out of the log. Someone else's tag links nothing, so there is nothing to record.
    await expect(tags.bulkTagAssets(auth, { tagIds: [alices.id], assetIds })).resolves.toMatchObject({ count: 0 });
    expect(await contentAudit(auth.user.id)).toEqual([]);

    const request = { tagIds: [beach.id, summer.id], assetIds };
    await expect(tags.bulkTagAssets(auth, request)).resolves.toMatchObject({ count: 4, skippedAssetIds: [locked.id] });
    // Everything is tagged now: tagging again changes and records nothing.
    await expect(tags.bulkTagAssets(auth, request)).resolves.toMatchObject({ count: 0 });

    const entries = await contentAudit(auth.user.id);
    const recorded = new Map(entries.map(({ targetId, ownerId, details }) => [targetId, { ownerId, details }]));
    const fromNone = { fields: ['tags'], changes: { tags: { from: null, to: 'beach, summer' } } };
    const fromBeach = { fields: ['tags'], changes: { tags: { from: 'beach', to: 'beach, summer' } } };
    expect(entries.length).toBe(3);
    expect(recorded).toEqual(
      new Map([
        [first.id, { ownerId: alice.id, details: fromBeach }],
        [second.id, { ownerId: alice.id, details: fromNone }],
        [bobs.id, { ownerId: bob.id, details: fromNone }],
      ]),
    );
    expect(await ownerNotifications(alice.id)).toEqual([
      expect.objectContaining({ description: expect.stringMatching(/ edited 2 photos of yours\.$/) }),
    ]);
    expect(await ownerNotifications(bob.id)).toEqual([
      expect.objectContaining({ description: expect.stringMatching(/ edited a photo of yours\.$/) }),
    ]);
  });

  it('records nothing when a face is refused because the person is not the caller’s', async () => {
    const ctx = newContext();
    const auth = await newRequester(ctx, 'super-administrator');
    const { user: owner } = await ctx.newUser();
    const asset = await newPhoto(ctx, { ownerId: owner.id });
    const { person } = await ctx.newPerson({ ownerId: owner.id });
    await expect(
      ctx.getService(PersonService).createFace(auth, { assetId: asset.id, personId: person.personGroupId, ...faceBox }),
    ).rejects.toBeInstanceOf(BadRequestException);
    // A check still running when the request was refused would write its entry a moment later.
    await new Promise((resolve) => setTimeout(resolve, 500));
    expect(await assetState(asset.id)).toMatchObject({ faceCount: 0 });
    expect(await contentAudit(auth.user.id)).toEqual([]);
    expect(await ownerNotifications(owner.id)).toEqual([]);
  });

  it('refuses the motion video of a live photo whose photo is locked', async () => {
    const ctx = newContext();
    const auth = await newRequester(ctx, 'super-administrator');
    const access = ctx.get(AccessRepository);
    const { user: owner } = await ctx.newUser();
    const permissions = [
      Permission.AssetRead,
      Permission.AssetView,
      Permission.AssetDownload,
      Permission.AssetEditCreate,
      Permission.AssetShare,
    ];
    for (const state of states) {
      // The motion video is Hidden and stays so when its photo is locked.
      const { asset: motion } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
      const { asset: still } = await ctx.newAsset({
        ownerId: owner.id,
        visibility: state as AssetVisibility,
        livePhotoVideoId: motion.id,
      });
      const ids = [still.id, motion.id];
      const expected = new Set(state === 'locked' ? [] : ids);
      for (const permission of permissions) {
        expect(await checkAccess(access, { auth, permission, ids }), `${state}: ${permission}`).toEqual(expected);
      }
      const editable = await peekAssetEditAccess(access, { auth, ids });
      expect(editable, `${state}: edit`).toEqual(expected);
    }
  });

  it('reaches another user’s albums, Spaces and timeline only as an active super-administrator', async () => {
    const collectionOperations = [
      'browse timeline',
      'read album',
      'update album',
      'add photo to album',
      'read Space',
      'add photo to own Space',
    ] as const;
    type CollectionOperation = (typeof collectionOperations)[number];
    const grid: string[] = [];
    for (const requester of requesters) {
      const ctx = newContext();
      const access = ctx.get(AccessRepository);
      const { user: owner } = await ctx.newUser();
      const auth = await newRequester(ctx, requester);
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
      await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Locked });
      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      const { space: ownerSpace } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: ownerSpace.id, userId: owner.id, role: SharedSpaceRole.Owner });
      const { space: ownSpace } = await ctx.newSharedSpace({ createdById: auth.user.id });
      await ctx.newSharedSpaceMember({ spaceId: ownSpace.id, userId: auth.user.id, role: SharedSpaceRole.Owner });

      const run: Record<CollectionOperation, () => Promise<unknown>> = {
        'browse timeline': async () => {
          const buckets = await ctx.getService(TimelineService).getTimeBuckets(auth, { userId: owner.id });
          // The partner-style view lists the owner's timeline photos only: no archive, no Locked.
          expect(buckets.reduce((sum, { count }) => sum + count, 0)).toBe(1);
        },
        'read album': () => checkAccessOrFail(access, auth, Permission.AlbumRead, album.id),
        'update album': () => checkAccessOrFail(access, auth, Permission.AlbumUpdate, album.id),
        'add photo to album': () => checkAccessOrFail(access, auth, Permission.AlbumAssetCreate, album.id),
        'read Space': () => checkAccessOrFail(access, auth, Permission.SharedSpaceRead, ownerSpace.id),
        'add photo to own Space': () => requireSpaceShareAccess(access, auth, [asset.id]),
      };
      for (const operation of collectionOperations) {
        const outcome = await attempt(run[operation]);
        const label = `${requester}: ${operation}`;
        expect(outcome, label).toBe(requester === 'super-administrator' ? 'allowed' : 'denied');
        grid.push(`${label} = ${outcome}`);
      }
    }
    expect(grid.filter((line) => line.endsWith('= allowed'))).toMatchInlineSnapshot(`
      [
        "super-administrator: browse timeline = allowed",
        "super-administrator: read album = allowed",
        "super-administrator: update album = allowed",
        "super-administrator: add photo to album = allowed",
        "super-administrator: read Space = allowed",
        "super-administrator: add photo to own Space = allowed",
      ]
    `);
  });

  it('never reaches the content of a deactivated or deleted owner', async () => {
    const ctx = newContext();
    const auth = await newRequester(ctx, 'super-administrator');
    const access = ctx.get(AccessRepository);
    for (const ownerState of [{ status: UserStatus.Deleted }, { deletedAt: new Date() }]) {
      const { user: owner } = await ctx.newUser(ownerState);
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      await expect(checkAccessOrFail(access, auth, Permission.AssetRead, asset.id)).rejects.toBeInstanceOf(
        BadRequestException,
      );
      await expect(checkAccessOrFail(access, auth, Permission.AlbumRead, album.id)).rejects.toBeInstanceOf(
        BadRequestException,
      );
      await expect(checkAccessOrFail(access, auth, Permission.TimelineRead, owner.id)).rejects.toBeInstanceOf(
        BadRequestException,
      );
    }
  });

  it('restores what it moved to trash, refuses a permanent delete that mixes in another user’s photo, and audits', async () => {
    const ctx = newContext();
    const auth = await newRequester(ctx, 'super-administrator');
    const { user: owner } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    const { asset: own } = await ctx.newAsset({ ownerId: auth.user.id });
    const assets = ctx.getService(AssetService);

    await assets.deleteAll(auth, { ids: [asset.id] });
    expect(await assetState(asset.id)).toMatchObject({ status: AssetStatus.Trashed });
    await expect(ctx.getService(TrashService).restoreAssets(auth, { ids: [asset.id] })).resolves.toEqual({ count: 1 });
    expect(await assetState(asset.id)).toMatchObject({
      status: AssetStatus.Active,
      deletedAt: null,
      ownerId: owner.id,
    });

    await expect(assets.deleteAll(auth, { ids: [own.id, asset.id], force: true })).rejects.toBeInstanceOf(
      BadRequestException,
    );
    expect(await assetState(own.id)).toMatchObject({ status: AssetStatus.Active, deletedAt: null });
    expect(await assetState(asset.id)).toMatchObject({ status: AssetStatus.Active, deletedAt: null });
    expect(
      await contentAudit(auth.user.id).then((rows) =>
        rows.map(({ operation, ownerId, targetId }) => [operation, ownerId, targetId]),
      ),
    ).toEqual([
      ['asset.trash', owner.id, asset.id],
      ['asset.restore', owner.id, asset.id],
    ]);
  });
});

describe('super-administrator share links', () => {
  // A link is public, is not in its subject's list of links and outlives the role, so the role never publishes one.
  // Truth table: only what the caller could link without the role, which is their own content or, for an album, one
  // whose owner made them an editor.
  const linkOperations = [
    'link a photo',
    'add a photo to a link',
    'link an album',
    'link a photo through a Space',
    'link an album through a Space',
    'link own photo',
    'link an album shared as editor',
  ] as const;
  type LinkOperation = (typeof linkOperations)[number];
  const ownAuthority = new Set<LinkOperation>(['link own photo', 'link an album shared as editor']);
  const signedIn = requesters.filter((requester) => requester !== 'super-administrator / shared link');

  it('publishes only what the caller could share without the role', async () => {
    const grid: string[] = [];
    for (const requester of signedIn) {
      const ctx = newContext();
      const auth = await newRequester(ctx, requester);
      const links = ctx.getService(SharedLinkService);
      const { user: owner } = await ctx.newUser();
      const { asset } = await ctx.newAsset({ ownerId: owner.id });
      const { asset: own } = await ctx.newAsset({ ownerId: auth.user.id });
      for (const { id } of [asset, own]) {
        await ctx.newExif({ assetId: id, description: 'original' });
      }
      const { album } = await ctx.newAlbum({ ownerId: owner.id });
      const { album: edited } = await ctx.newAlbum({ ownerId: owner.id });
      await ctx.newAlbumUser({ albumId: edited.id, userId: auth.user.id, role: AlbumUserRole.Editor });
      const { space } = await ctx.newSharedSpace({ createdById: owner.id });
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });
      const ownLink = await links.create(auth, { type: SharedLinkType.Individual, assetIds: [own.id] });

      const individual = SharedLinkType.Individual;
      const run: Record<LinkOperation, () => Promise<unknown>> = {
        'link a photo': () => links.create(auth, { type: individual, assetIds: [asset.id] }),
        'add a photo to a link': async () => {
          const [result] = await links.addAssets(auth, ownLink.id, { assetIds: [asset.id] });
          if (!result.success) {
            throw new BadRequestException(result.error);
          }
        },
        'link an album': () => links.create(auth, { type: SharedLinkType.Album, albumId: album.id }),
        'link a photo through a Space': () =>
          links.create(auth, { type: individual, assetIds: [asset.id], spaceId: space.id }),
        'link an album through a Space': () =>
          links.create(auth, { type: SharedLinkType.Album, albumId: album.id, spaceId: space.id }),
        'link own photo': () => links.create(auth, { type: individual, assetIds: [own.id] }),
        'link an album shared as editor': () => links.create(auth, { type: SharedLinkType.Album, albumId: edited.id }),
      };
      const published = () =>
        database
          .selectFrom('shared_link')
          .leftJoin('shared_link_asset', 'shared_link_asset.sharedLinkId', 'shared_link.id')
          .select(['shared_link.id', 'shared_link.albumId', 'shared_link_asset.assetId'])
          .where('shared_link.userId', '=', auth.user.id)
          .execute();

      for (const operation of linkOperations) {
        const label = `${requester}: ${operation}`;
        const before = await published();
        const outcome = await attempt(run[operation]);
        expect(outcome, label).toBe(ownAuthority.has(operation) ? 'allowed' : 'denied');
        grid.push(`${label} = ${outcome}`);
        const after = await published();
        expect(after.length, label).toBe(before.length + (outcome === 'allowed' ? 1 : 0));
      }
      // Refused links leave no entry, and links made without the role never had one.
      expect(await contentAudit(auth.user.id), requester).toEqual([]);
      expect(await ownerNotifications(owner.id), requester).toEqual([]);
    }
    expect(grid.filter((line) => line.endsWith('= allowed'))).toMatchInlineSnapshot(`
      [
        "super-administrator: link own photo = allowed",
        "super-administrator: link an album shared as editor = allowed",
        "super-administrator / api key: link own photo = allowed",
        "super-administrator / api key: link an album shared as editor = allowed",
        "revoked super-administrator: link own photo = allowed",
        "revoked super-administrator: link an album shared as editor = allowed",
        "demoted super-administrator: link own photo = allowed",
        "demoted super-administrator: link an album shared as editor = allowed",
        "deactivated super-administrator: link own photo = allowed",
        "deactivated super-administrator: link an album shared as editor = allowed",
        "ordinary administrator: link own photo = allowed",
        "ordinary administrator: link an album shared as editor = allowed",
        "normal user: link own photo = allowed",
        "normal user: link an album shared as editor = allowed",
      ]
    `);
  }, 60_000);
});

describe('super-administrator bulk changes', () => {
  // Postgres binds at most 65535 parameters per statement, and a log entry takes five.
  const count = 14_000;

  const newLibrary = async (ctx: Context) => {
    const { user: owner } = await ctx.newUser();
    const { asset: first } = await ctx.newAsset({ ownerId: owner.id });
    await ctx.newExif({ assetId: first.id, description: 'original' });
    const {
      id: _,
      checksum: __,
      ...row
    } = await database
      .selectFrom('asset')
      .select(['id', 'checksum', 'ownerId', 'type', 'originalPath', 'originalFileName', 'checksumAlgorithm'])
      .select(['fileCreatedAt', 'fileModifiedAt', 'localDateTime'])
      .where('id', '=', first.id)
      .executeTakeFirstOrThrow();
    const ids = [first.id];
    while (ids.length < count) {
      const rows = Array.from({ length: Math.min(2000, count - ids.length) }, () => ({ ...row, id: randomUUID() }));
      await database
        .insertInto('asset')
        .values(rows.map((asset) => ({ ...asset, checksum: Buffer.from(asset.id) })))
        .execute();
      await database
        .insertInto('asset_exif')
        .values(rows.map(({ id }) => ({ assetId: id })))
        .execute();
      ids.push(...rows.map(({ id }) => id));
    }
    return { owner, ids };
  };

  it('rates, trashes and restores as many photos at once as their owner can, with one entry each', async () => {
    const ctx = newContext();
    const auth = await newRequester(ctx, 'super-administrator');
    const { owner, ids } = await newLibrary(ctx);
    const assets = ctx.getService(AssetService);

    await assets.updateAll(auth, { ids, rating: 4 });
    await assets.deleteAll(auth, { ids });
    await expect(ctx.getService(TrashService).restoreAssets(auth, { ids })).resolves.toEqual({ count });

    const entries = await contentAudit(auth.user.id);
    for (const operation of [Permission.AssetUpdate, 'asset.trash', 'asset.restore']) {
      const written = entries.filter((entry) => entry.operation === operation);
      expect(new Set(written.map(({ targetId }) => targetId)), operation).toEqual(new Set(ids));
      expect(written.length, operation).toBe(count);
      // One change, one time: the log pages by (createdAt, id).
      expect(new Set(written.map(({ createdAt }) => createdAt.getTime())).size, operation).toBe(1);
    }
    expect(entries.find(({ operation }) => operation === Permission.AssetUpdate)?.details).toEqual({
      fields: ['rating'],
      changes: { rating: { from: null, to: 4 } },
    });
    const notifications = await ownerNotifications(owner.id);
    const { name } = await database
      .selectFrom('user')
      .select('name')
      .where('id', '=', auth.user.id)
      .executeTakeFirstOrThrow();
    expect(new Set(notifications.map(({ description }) => description))).toEqual(
      new Set([
        `${name} edited ${count} photos of yours.`,
        `${name} moved ${count} photos of yours to the trash.`,
        `${name} restored ${count} photos of yours from the trash.`,
      ]),
    );
    expect(notifications.length).toBe(3);
  }, 180_000);

  it('records every entry of a change or none', async () => {
    const ctx = newContext();
    const auth = await newRequester(ctx, 'super-administrator');
    const { user: owner } = await ctx.newUser();
    const targets = new Map(Array.from({ length: count }, () => [randomUUID() as string, owner.id]));
    // The last entry cannot be stored, after an earlier batch was written.
    targets.set('not-a-uuid', owner.id);
    await expect(
      ctx.get(AccessRepository).superAdministrator.audit(auth.user.id, 'asset.trash', targets),
    ).rejects.toThrow();
    expect(await contentAudit(auth.user.id)).toEqual([]);
    expect(await ownerNotifications(owner.id)).toEqual([]);
  }, 60_000);

  it('reads the values before an edit of more photos than one statement can name', async () => {
    const ctx = newContext();
    const { user: owner } = await ctx.newUser();
    const { asset } = await ctx.newAsset({ ownerId: owner.id });
    const ids = new Set([...Array.from({ length: 70_000 }, () => randomUUID() as string), asset.id]);
    const values = await ctx.get(AccessRepository).superAdministrator.getAssetValues(ids);
    expect(values.map(({ id }) => id)).toEqual([asset.id]);
  }, 60_000);
});

const checkAccessOrFail = async (access: AccessRepository, auth: AuthDto, permission: Permission, id: string) => {
  const granted = await checkAccess(access, { auth, permission, ids: [id] });
  if (!granted.has(id)) {
    throw new BadRequestException(`Not found or no ${permission} access`);
  }
};

const roleSetup = () => {
  const ctx = newContext();
  return { ctx, sut: ctx.getService(SuperAdministratorService), repository: ctx.get(SuperAdministratorRepository) };
};
const session = (id: string) => factory.auth({ user: { id, isAdmin: true }, session: {} });
const ownerAuth = (id: string) => factory.auth({ user: { id, isAdmin: false }, session: {} });
const ownerNotifications = (userId: string) =>
  database.selectFrom('notification').select(['title', 'description', 'data']).where('userId', '=', userId).execute();

describe('super-administrator role management', () => {
  it('lets only the super-administrator who granted a role revoke it, and the CLI revoke an operator grant', async () => {
    const { ctx, sut, repository } = roleSetup();
    const { user: alice } = await ctx.newUser({ isAdmin: true });
    const { user: bob } = await ctx.newUser({ isAdmin: true });
    const { user: carol } = await ctx.newUser({ isAdmin: true });
    await repository.grantFromOperator(alice.id);
    await expect(sut.grant(session(alice.id), bob.id)).resolves.toEqual({ changed: true });
    await expect(sut.grant(session(bob.id), carol.id)).resolves.toEqual({ changed: true });

    const attempts = [
      ['bob', 'alice', bob.id, alice.id],
      ['carol', 'alice', carol.id, alice.id],
      ['carol', 'bob', carol.id, bob.id],
      ['alice', 'carol', alice.id, carol.id],
      ['alice', 'alice', alice.id, alice.id],
    ] as const;
    const refused: string[] = [];
    for (const [actor, target, actorId, targetId] of attempts) {
      try {
        await sut.revoke(session(actorId), targetId);
        refused.push(`${actor} → ${target}: revoked`);
      } catch (error) {
        refused.push(`${actor} → ${target}: ${(error as Error).constructor.name}: ${(error as Error).message}`);
      }
    }
    expect(refused).toEqual([
      'bob → alice: ForbiddenException: The server operator granted this role. Revoke it with the server CLI.',
      'carol → alice: ForbiddenException: The server operator granted this role. Revoke it with the server CLI.',
      'carol → bob: ForbiddenException: Only the super-administrator who granted this role can revoke it',
      'alice → carol: ForbiddenException: Only the super-administrator who granted this role can revoke it',
      'alice → alice: BadRequestException: The super-administrator who granted your role or the server operator must revoke it',
    ]);
    expect(await holders()).toEqual(expect.arrayContaining([alice.id, bob.id, carol.id]));

    const roles = await sut.listRoles(session(bob.id));
    const view = Object.fromEntries(
      roles.holders.map(({ id, canRevoke, grantedByOperator }) => [id, { canRevoke, grantedByOperator }]),
    );
    expect(view[alice.id]).toEqual({ canRevoke: false, grantedByOperator: true });
    expect(view[bob.id]).toEqual({ canRevoke: false, grantedByOperator: false });
    expect(view[carol.id]).toEqual({ canRevoke: true, grantedByOperator: false });

    await expect(sut.revoke(session(bob.id), carol.id)).resolves.toEqual({ changed: true });
    await expect(sut.revoke(session(alice.id), bob.id)).resolves.toEqual({ changed: true });
    await expect(sut.revokeFromOperator(alice.email)).resolves.toBe(true);
    expect(await holders()).not.toEqual(expect.arrayContaining([alice.id]));
    expect(await operations(alice.id)).toEqual([
      'role.grant.operator',
      'role.grant',
      'role.revoke',
      'role.revoke.operator',
    ]);
    expect(await operations(bob.id)).toEqual(['role.grant', 'role.revoke']);
  });

  it('refuses role management to anyone who is not an active super-administrator signed in with a session', async () => {
    const { ctx, sut, repository } = roleSetup();
    const { user: candidate } = await ctx.newUser({ isAdmin: true });
    const grid: string[] = [];
    for (const requester of requesters) {
      const auth = await newRequester(ctx, requester);
      const { user: granted } = await ctx.newUser({ isAdmin: true });
      await repository.grantFromOperator(granted.id);
      await database
        .updateTable('super_administrator')
        .set({ grantedById: auth.user.id })
        .where('userId', '=', granted.id)
        .execute();
      const before = await holders();
      const outcomes = [
        `status=${await sut.status(auth).then(({ available }) => available)}`,
        `list=${await attempt(() => sut.listRoles(auth))}`,
        `spaces=${await attempt(() => sut.listSpaces(auth))}`,
        `activity=${await attempt(() => sut.listActivity(auth, {}))}`,
        `grant=${await attempt(() => sut.grant(auth, candidate.id))}`,
        `revoke=${await attempt(() => sut.revoke(auth, granted.id))}`,
      ];
      if (requester === 'super-administrator') {
        await repository.revokeFromOperator(candidate.id);
      } else {
        expect(await holders(), requester).toEqual(before);
      }
      grid.push(`${requester}: ${outcomes.join(' ')}`);
    }
    expect(grid).toMatchInlineSnapshot(`
      [
        "super-administrator: status=true list=allowed spaces=allowed activity=allowed grant=allowed revoke=allowed",
        "super-administrator / api key: status=false list=denied spaces=denied activity=denied grant=denied revoke=denied",
        "super-administrator / shared link: status=false list=denied spaces=denied activity=denied grant=denied revoke=denied",
        "revoked super-administrator: status=false list=denied spaces=denied activity=denied grant=denied revoke=denied",
        "demoted super-administrator: status=false list=denied spaces=denied activity=denied grant=denied revoke=denied",
        "deactivated super-administrator: status=false list=denied spaces=denied activity=denied grant=denied revoke=denied",
        "ordinary administrator: status=false list=denied spaces=denied activity=denied grant=denied revoke=denied",
        "normal user: status=false list=denied spaces=denied activity=denied grant=denied revoke=denied",
      ]
    `);
  });

  it('grants only to active administrators and refuses self-revocation', async () => {
    const { ctx, sut, repository } = roleSetup();
    const { user: actor } = await ctx.newUser({ isAdmin: true });
    const { user: normal } = await ctx.newUser({ isAdmin: false });
    const { user: deletedAdmin } = await ctx.newUser({
      isAdmin: true,
      status: UserStatus.Deleted,
      deletedAt: new Date(),
    });
    const { user: candidate } = await ctx.newUser({ isAdmin: true });
    await repository.grantFromOperator(actor.id);
    const auth = session(actor.id);
    for (const target of [normal.id, deletedAdmin.id, randomUUID()]) {
      await expect(sut.grant(auth, target)).rejects.toBeInstanceOf(BadRequestException);
    }
    await expect(sut.revoke(auth, actor.id)).rejects.toBeInstanceOf(BadRequestException);
    await expect(sut.grant(auth, candidate.id)).resolves.toEqual({ changed: true });
    await expect(sut.grant(auth, candidate.id)).resolves.toEqual({ changed: false });
    const roles = await sut.listRoles(auth);
    expect(roles.holders).toContainEqual(expect.objectContaining({ id: candidate.id, grantedByName: actor.name }));
    expect(roles.candidates).not.toContainEqual(expect.objectContaining({ id: candidate.id }));
    expect(await holders()).toContain(actor.id);
    await expect(sut.listRoles(session(normal.id))).rejects.toBeInstanceOf(ForbiddenException);
  });

  it('shows each owner only the changes to their own items, and notifies them once per action', async () => {
    const { ctx, sut, repository } = roleSetup();
    const { user: alice } = await ctx.newUser({ isAdmin: true, name: 'Alice' });
    const { user: olivia } = await ctx.newUser({ name: 'Olivia' });
    const { user: bob } = await ctx.newUser({ name: 'Bob' });
    await repository.grantFromOperator(alice.id);
    const auth = session(alice.id);
    const { asset: first } = await ctx.newAsset({ ownerId: olivia.id, originalFileName: 'one.jpg' });
    const { asset: second } = await ctx.newAsset({ ownerId: olivia.id, originalFileName: 'two.jpg' });
    const { asset: bobs } = await ctx.newAsset({ ownerId: bob.id, originalFileName: 'bob.jpg' });
    const { asset: alices } = await ctx.newAsset({ ownerId: alice.id, originalFileName: 'alice.jpg' });
    for (const { id } of [first, second, bobs, alices]) {
      await ctx.newExif({ assetId: id, description: 'original' });
    }

    // One bulk edit across two owners, plus Alice's own photo, which needs no role and records nothing.
    await ctx.getService(AssetService).updateAll(auth, {
      ids: [first.id, second.id, bobs.id, alices.id],
      description: 'fixed',
    });

    const changes = await sut.listChanges(ownerAuth(olivia.id), {});
    expect(changes.map(({ targetName, actorName }) => `${targetName} by ${actorName}`).toSorted()).toEqual([
      'one.jpg by Alice',
      'two.jpg by Alice',
    ]);
    const bobsChanges = await sut.listChanges(ownerAuth(bob.id), {});
    expect(bobsChanges.map(({ targetName }) => targetName)).toEqual(['bob.jpg']);
    expect(await sut.listChanges(ownerAuth(alice.id), {})).toEqual([
      expect.objectContaining({ operation: 'role.grant.operator' }),
    ]);

    expect(await ownerNotifications(olivia.id)).toEqual([
      {
        title: 'Changed by a super-administrator',
        description: 'Alice edited 2 photos of yours.',
        data: JSON.stringify({ superAdministration: 'changes' }),
      },
    ]);
    expect(await ownerNotifications(bob.id)).toEqual([
      expect.objectContaining({ description: 'Alice edited a photo of yours.' }),
    ]);
    expect(await ownerNotifications(alice.id)).toEqual([]);

    // Granting the role tells the account; the operator granting it to themselves does not.
    const { user: carol } = await ctx.newUser({ isAdmin: true, name: 'Carol' });
    await sut.grant(auth, carol.id);
    expect(await ownerNotifications(carol.id)).toEqual([
      expect.objectContaining({ description: 'Alice made you a super-administrator.' }),
    ]);
  });

  it('reports whether anyone holds the role, to every administrator', async () => {
    const { ctx, sut, repository } = roleSetup();
    await database.deleteFrom('super_administrator').execute();
    const { user: admin } = await ctx.newUser({ isAdmin: true });
    await expect(sut.status(session(admin.id))).resolves.toEqual({ available: false, configured: false });
    await repository.grantFromOperator(admin.id);
    const { user: other } = await ctx.newUser({ isAdmin: true });
    await expect(sut.status(session(other.id))).resolves.toEqual({ available: false, configured: true });
    await expect(sut.status(session(admin.id))).resolves.toEqual({ available: true, configured: true });
  });

  it('lists every Space and the activity log with the names it refers to, newest first, paged by entry', async () => {
    const { ctx, sut, repository } = roleSetup();
    const { user: alice } = await ctx.newUser({ isAdmin: true, name: 'Alice' });
    const { user: carol } = await ctx.newUser({ isAdmin: true, name: 'Carol' });
    const { user: olivia } = await ctx.newUser({ name: 'Olivia' });
    const { user: bob } = await ctx.newUser({ name: 'Bob' });
    await repository.grantFromOperator(alice.id);
    const auth = session(alice.id);
    const { asset } = await ctx.newAsset({ ownerId: olivia.id, originalFileName: 'beach.jpg' });
    await ctx.newExif({ assetId: asset.id, description: 'original' });
    const { space } = await ctx.newSharedSpace({ name: 'Family', createdById: bob.id });
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: bob.id, role: SharedSpaceRole.Owner });

    await ctx.getService(AssetService).update(auth, asset.id, { description: 'fixed', dateTimeOriginal: '2020-01-01' });
    await ctx.getService(SharedSpaceService).update(auth, space.id, { name: 'Family photos' });
    await sut.grant(auth, carol.id);

    const spaces = await sut.listSpaces(auth);
    expect(spaces).toContainEqual(
      expect.objectContaining({ id: space.id, name: 'Family photos', ownerName: 'Bob', isMember: false }),
    );
    expect(Number(spaces.find(({ id }) => id === space.id)?.memberCount)).toBe(1);

    const page = await sut.listActivity(auth, { limit: 4 });
    expect(
      page.map(({ operation, actorName, ownerName, memberName, targetType, targetName, details }) => ({
        operation,
        actorName,
        ownerName,
        memberName,
        targetType,
        targetName,
        details,
      })),
    ).toEqual([
      {
        operation: 'role.grant',
        actorName: 'Alice',
        ownerName: 'Carol',
        memberName: null,
        targetType: null,
        targetName: null,
        details: null,
      },
      {
        operation: 'sharedSpace.update',
        actorName: 'Alice',
        ownerName: 'Bob',
        memberName: null,
        targetType: 'space',
        targetName: 'Family photos',
        details: { fields: ['name'], changes: { name: { from: 'Family', to: 'Family photos' } } },
      },
      {
        operation: Permission.AssetUpdate,
        actorName: 'Alice',
        ownerName: 'Olivia',
        memberName: null,
        targetType: 'asset',
        targetName: 'beach.jpg',
        details: {
          fields: ['dateTimeOriginal', 'description'],
          changes: {
            description: { from: 'original', to: 'fixed' },
            dateTimeOriginal: { from: null, to: '2020-01-01' },
          },
        },
      },
      {
        operation: 'role.grant.operator',
        actorName: 'Alice',
        ownerName: 'Alice',
        memberName: null,
        targetType: null,
        targetName: null,
        details: null,
      },
    ]);

    // Paging continues from an entry, including inside one timestamp.
    const first = await sut.listActivity(auth, { limit: 2 });
    const second = await sut.listActivity(auth, { limit: 2, before: first[1].id });
    expect([...first, ...second].map(({ id }) => id)).toEqual(page.map(({ id }) => id));

    await expect(sut.listActivity(session(olivia.id), {})).rejects.toBeInstanceOf(ForbiddenException);
    await repository.revokeFromOperator(alice.id);
    await expect(sut.listActivity(auth, {})).rejects.toBeInstanceOf(ForbiddenException);
    await expect(sut.listSpaces(auth)).rejects.toBeInstanceOf(ForbiddenException);
  });

  it('bootstraps and recovers the role through the operator commands', async () => {
    const { ctx, sut } = roleSetup();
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
            mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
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
  }, 60_000);
});
