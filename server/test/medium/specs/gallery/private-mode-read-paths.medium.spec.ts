/**
Private mode on a representative set of read paths (specs/2026-12-27-private-mode-design.md, "Where it applies" and
the truth table under Tests). Expectations come from the truth table, not from the check:

| Viewer                          | Not private | Private | Private, in an album | Private, video half |
| ------------------------------- | ----------- | ------- | -------------------- | ------------------- |
| Owner, locked (another session) | shown       | hidden  | hidden               | hidden              |
| Owner, unlocked (this session)  | shown       | shown   | shown                | through the still   |
| Owner, API key                  | shown       | hidden  | hidden               | hidden              |
| Partner                         | shown       | hidden  | hidden               | hidden              |
| Album viewer                    | shown       | hidden  | hidden               | hidden              |

World: A owns `open` (not private), `secret` (private), the Live Photo `liveStill` + hidden video half `liveVideo`,
both marked as the mark endpoint does, and a second Live Photo `orphanStill` whose video half `orphanVideo` has no row
of its own: the by-id check must refuse it through its still. Lists do not judge a video half through its still (they
rely on both rows), so they leave `orphanVideo` out of their comparison. A's album holds `open`, `secret` and both
stills; C is an album viewer. A shares their timeline with partner B. Search returns hidden video halves (upstream's
default excludes only Locked), which is why `liveVideo` shows in the unlocked owner's search.

Mutation-checked once: with `notPrivateFor` returning `true`, every "hidden" expectation below fails.
*/
import { Kysely } from 'kysely';
import type { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import { AlbumUserRole, AssetVisibility, Permission, TimeBucketSize } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { SmartFacetRepository } from 'src/gallery/repositories/smart-facet.repository.js';
import { SpaceAlbumRepository } from 'src/gallery/repositories/space-album.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetEditRepository } from 'src/repositories/asset-edit.repository.js';
import { AssetFavoriteRepository } from 'src/repositories/asset-favorite.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MapRepository } from 'src/repositories/map.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { BaseService } from 'src/services/base.service.js';
import { SearchService } from 'src/services/search.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { checkAccess } from 'src/utils/access.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

const TAKEN = new Date('2024-03-15T12:00:00.000Z');

type Label = 'open' | 'secret' | 'liveStill' | 'liveVideo' | 'orphanStill' | 'orphanVideo';
type Actor = 'ownerLocked' | 'ownerUnlocked' | 'ownerApiKey' | 'partner' | 'albumViewer';

const actors: Actor[] = ['ownerLocked', 'ownerUnlocked', 'ownerApiKey', 'partner', 'albumViewer'];

/** The truth table, per surface: the labels each actor gets. */
const ALL_STILLS: Label[] = ['liveStill', 'open', 'orphanStill', 'secret'];
const EVERYTHING: Label[] = ['liveStill', 'liveVideo', 'open', 'orphanStill', 'orphanVideo', 'secret'];
const expected: Record<string, Record<Actor, Label[]>> = {
  // Each actor's own timeline with partners; the video half is hidden, so it is never in a grid.
  timeline: {
    ownerLocked: ['open'],
    ownerUnlocked: ALL_STILLS,
    ownerApiKey: ['open'],
    partner: ['open'],
    albumViewer: [],
  },
  albumGrid: {
    ownerLocked: ['open'],
    ownerUnlocked: ALL_STILLS,
    ownerApiKey: ['open'],
    partner: [],
    albumViewer: ['open'],
  },
  searchMetadata: {
    ownerLocked: ['open'],
    ownerUnlocked: ['liveStill', 'liveVideo', 'open', 'orphanStill', 'secret'],
    ownerApiKey: ['open'],
    partner: ['open'],
    albumViewer: [],
  },
  searchV3: {
    ownerLocked: ['open'],
    ownerUnlocked: ['liveStill', 'liveVideo', 'open', 'orphanStill', 'secret'],
    ownerApiKey: ['open'],
    partner: ['open'],
    albumViewer: [],
  },
  // By id: the unlocked owner reaches the video half through its still; everyone else gets neither.
  assetView: {
    ownerLocked: ['open'],
    ownerUnlocked: EVERYTHING,
    ownerApiKey: ['open'],
    partner: ['open'],
    albumViewer: ['open'],
  },
  assetShare: {
    ownerLocked: ['open'],
    ownerUnlocked: EVERYTHING,
    ownerApiKey: ['open'],
    partner: ['open'],
    albumViewer: ['open'],
  },
};

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetEditRepository,
      AssetFavoriteRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FilterSuggestionRepository,
      GalleryAssetRepository,
      GalleryPersonRepository,
      MapRepository,
      PartnerRepository,
      PersonRepository,
      SearchRepository,
      SessionRepository,
      SharedSpaceRepository,
      SmartFacetRepository,
      SpaceAlbumRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const { user: a } = await ctx.newUser();
  const { user: b } = await ctx.newUser();
  const { user: c } = await ctx.newUser();
  await ctx.newPartner({ sharedById: a.id, sharedWithId: b.id, inTimeline: true });

  const labels = new Map<string, Label>();
  const ids = {} as Record<Label, string>;
  const newAsset = async (label: Label, extra: { visibility?: AssetVisibility; livePhotoVideoId?: string } = {}) => {
    const id = newUuid();
    await ctx.newAsset({
      id,
      ownerId: a.id,
      fileCreatedAt: TAKEN,
      fileModifiedAt: TAKEN,
      localDateTime: TAKEN,
      ...extra,
    });
    await ctx.newExif({ assetId: id, city: `city-${label}` });
    labels.set(id, label);
    ids[label] = id;
    return id;
  };

  await newAsset('open');
  await newAsset('secret');
  await newAsset('liveVideo', { visibility: AssetVisibility.Hidden });
  await newAsset('liveStill', { livePhotoVideoId: ids.liveVideo });
  await newAsset('orphanVideo', { visibility: AssetVisibility.Hidden });
  await newAsset('orphanStill', { livePhotoVideoId: ids.orphanVideo });

  // `orphanVideo` is not marked: by id it must be judged through its still.
  await ctx.database
    .insertInto('asset_private')
    .values(['secret', 'liveStill', 'liveVideo', 'orphanStill'].map((label) => ({ assetId: ids[label as Label] })))
    .execute();

  const { album } = await ctx.newAlbum({ ownerId: a.id, albumName: 'X' }, [
    ids.open,
    ids.secret,
    ids.liveStill,
    ids.orphanStill,
  ]);
  await ctx.newAlbumUser({ albumId: album.id, userId: c.id, role: AlbumUserRole.Viewer });

  const { session: lockedSession } = await ctx.newSession({ userId: a.id });
  const { session: unlockedSession } = await ctx.newSession({ userId: a.id });
  await ctx.database
    .insertInto('session_private_unlock')
    .values({ sessionId: unlockedSession.id, expiresAt: null })
    .execute();
  const { session: bSession } = await ctx.newSession({ userId: b.id });
  const { session: cSession } = await ctx.newSession({ userId: c.id });

  const auths: Record<Actor, ReturnType<typeof factory.auth>> = {
    ownerLocked: factory.auth({ user: { id: a.id }, session: { id: lockedSession.id } }),
    ownerUnlocked: factory.auth({ user: { id: a.id }, session: { id: unlockedSession.id } }),
    ownerApiKey: factory.auth({ user: { id: a.id }, apiKey: {} }),
    partner: factory.auth({ user: { id: b.id }, session: { id: bSession.id } }),
    albumViewer: factory.auth({ user: { id: c.id }, session: { id: cSession.id } }),
  };

  return { ctx, labels, ids, albumId: album.id, auths };
};

type World = Awaited<ReturnType<typeof seed>>;
type Auth = World['auths'][Actor];

const surfaces = (world: World): Record<keyof typeof expected, (auth: Auth) => Promise<Label[]>> => {
  const { ctx, labels, ids } = world;
  const toAllLabels = (assetIds: Iterable<string>) =>
    [...assetIds].map((id) => labels.get(id) ?? (`unknown:${id}` as Label)).toSorted();
  const toLabels = (assetIds: Iterable<string>) => toAllLabels(assetIds).filter((label) => label !== 'orphanVideo');
  const timeline = ctx.getService(TimelineService);
  const search = ctx.getService(SearchService);
  const access = ctx.get(AccessRepository);

  const readBuckets = async (auth: Auth, dto: Record<string, unknown>) => {
    const request = { bucketSize: TimeBucketSize.Month, ...dto };
    const found: string[] = [];
    for (const { timeBucket } of await timeline.getTimeBuckets(auth, request)) {
      const bucket = JSON.parse(await timeline.getTimeBucket(auth, { ...request, timeBucket })) as { id: string[] };
      found.push(...bucket.id);
    }
    return toLabels(found);
  };

  return {
    timeline: (auth) =>
      readBuckets(auth, { userId: auth.user.id, withPartners: true, visibility: AssetVisibility.Timeline }),
    albumGrid: async (auth) => {
      try {
        return await readBuckets(auth, { albumId: world.albumId });
      } catch {
        // no AlbumRead: the partner is not in the album
        return [];
      }
    },
    searchMetadata: async (auth) => {
      const { assets } = await search.searchMetadata(auth, { size: 1000 });
      return toLabels(assets.items.map(({ id }) => id));
    },
    searchV3: async (auth) => {
      const { assets } = await search.searchMetadata(auth, { size: 1000, filter: {} });
      return toLabels(assets.items.map(({ id }) => id));
    },
    assetView: async (auth) =>
      toAllLabels(await checkAccess(access, { auth, permission: Permission.AssetView, ids: Object.values(ids) })),
    assetShare: async (auth) =>
      toAllLabels(await checkAccess(access, { auth, permission: Permission.AssetShare, ids: Object.values(ids) })),
  };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('private mode read paths', () => {
  let world: World;

  beforeAll(async () => {
    world = await seed();
  });

  describe.each(Object.keys(expected))('%s', (surface) => {
    it.each(actors)('matches the truth table for %s', async (actor) => {
      const run = surfaces(world)[surface];
      await expect(run(world.auths[actor])).resolves.toEqual(expected[surface][actor]);
    });
  });

  // The badge column (`isPrivate` in a time bucket): a viewer on a session gets it, true only on their own private
  // photos, which only the unlocked owner is served; anyone else gets the upstream bucket, without it.
  it.each([
    ['ownerUnlocked', { liveStill: true, open: false, orphanStill: true, secret: true }],
    ['ownerLocked', { open: false }],
    ['partner', { open: false }],
    ['ownerApiKey', undefined],
  ] as const)('marks the private photos in the buckets for %s', async (actor, badges) => {
    const { ctx, auths, labels } = world;
    const timeline = ctx.getService(TimelineService);
    const auth = auths[actor];
    const request = {
      bucketSize: TimeBucketSize.Month,
      userId: auth.user.id,
      withPartners: true,
      visibility: AssetVisibility.Timeline,
    };
    const found: Record<string, boolean> = {};
    let hasColumn = false;
    for (const { timeBucket } of await timeline.getTimeBuckets(auth, request)) {
      const bucket = JSON.parse(await timeline.getTimeBucket(auth, { ...request, timeBucket })) as {
        id: string[];
        isPrivate?: boolean[];
      };
      hasColumn ||= bucket.isPrivate !== undefined;
      for (const [index, id] of bucket.id.entries()) {
        found[labels.get(id)!] = bucket.isPrivate?.[index] ?? false;
      }
    }
    expect(hasColumn ? found : undefined).toEqual(badges);
  });

  it('tells only the owner that a photo is private, on its detail', async () => {
    const { ctx, auths, ids } = world;
    const assets = ctx.getService(AssetService);
    const get = async (actor: Actor, label: Label) =>
      ((await assets.get(auths[actor], ids[label])) as AssetResponseDto).isPrivate;
    await expect(get('ownerUnlocked', 'secret')).resolves.toBe(true);
    await expect(get('ownerUnlocked', 'open')).resolves.toBe(false);
    await expect(get('ownerLocked', 'open')).resolves.toBe(false);
    await expect(get('partner', 'open')).resolves.toBeUndefined();
  });

  it('locks again when the unlock expires', async () => {
    const { ctx, auths } = world;
    const sessionId = auths.ownerUnlocked.session!.id;
    await ctx.database
      .updateTable('session_private_unlock')
      .set({ expiresAt: new Date(Date.now() - 1000) })
      .where('sessionId', '=', sessionId)
      .execute();
    try {
      await expect(surfaces(world).timeline(auths.ownerUnlocked)).resolves.toEqual(['open']);
      await expect(surfaces(world).assetView(auths.ownerUnlocked)).resolves.toEqual(['open']);
    } finally {
      await ctx.database
        .updateTable('session_private_unlock')
        .set({ expiresAt: null })
        .where('sessionId', '=', sessionId)
        .execute();
    }
  });
});
