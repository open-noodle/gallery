/**
Stacks and private mode (specs/2026-12-27-private-mode-design.md, "Counts and covers"). The stored primary is never
changed; a viewer who can't see it gets a stand-in, the first member they can see by `fileCreatedAt` then id, with a
count of only what they see; one left is a plain photo, none and the stack is gone. The unlocked owner gets Immich's.

The truth table (the stacks are the owner's; `p` the stored primary, `m1`, `m2` the members after it in that order):

| Stack           | Private  | Unlocked owner | Locked owner, partner, phones |
| --------------- | -------- | -------------- | ----------------------------- |
| `primary`       | p        | p, 3           | m1, 2                         |
| `member`        | m1       | p, 3           | p, 2                          |
| `allButOne`     | p, m1    | p, 3           | m2 as a plain photo           |
| `all`           | p, m1    | p, 2           | nothing                       |

Mutation-checked once: with the stand-in turned off (`shownStackPrimary` and `shownStack` returning the stored primary
unchanged), every locked case below failed.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import type { AssetResponseDto } from 'src/dtos/asset-response.dto.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { StackResponseDto } from 'src/dtos/stack.dto.js';
import type { TimeBucketDto } from 'src/dtos/time-bucket.dto.js';
import {
  AssetStatus,
  AssetVisibility,
  SharedSpaceRole,
  SyncEntityType,
  SyncRequestType,
  TimeBucketSize,
} from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { GalleryAssetRepository } from 'src/gallery/repositories/gallery-asset.repository.js';
import { GalleryPersonRepository } from 'src/gallery/repositories/gallery-person.repository.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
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
import { StackRepository } from 'src/repositories/stack.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AssetService } from 'src/services/asset.service.js';
import { BaseService } from 'src/services/base.service.js';
import { StackService } from 'src/services/stack.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { insertPrivate, unlockSessions } from 'test/gallery/private-mode.js';
import { MediumTestContext, SyncTestContext, newMediumService } from 'test/medium.factory.js';
import { factory, newUuid } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

type Case = 'primary' | 'member' | 'allButOne' | 'all';
const PRIVATE: Record<Case, Array<'p' | 'm1' | 'm2'>> = {
  primary: ['p'],
  member: ['m1'],
  allButOne: ['p', 'm1'],
  all: ['p', 'm1'],
};
/** What each viewer sees of each stack: the shown photo and its count, `plain` for no stack, null for nothing. */
type Seen = { shows: 'p' | 'm1' | 'm2'; count: number | 'plain' } | null;
const UNLOCKED: Record<Case, Seen> = {
  primary: { shows: 'p', count: 3 },
  member: { shows: 'p', count: 3 },
  allButOne: { shows: 'p', count: 3 },
  all: { shows: 'p', count: 2 },
};
const LOCKED: Record<Case, Seen> = {
  primary: { shows: 'm1', count: 2 },
  member: { shows: 'p', count: 2 },
  allButOne: { shows: 'm2', count: 'plain' },
  all: null,
};
const CASES = Object.keys(PRIVATE) as Case[];

/** Seeds the four stacks for `ownerId`, members one hour apart, and marks the photos of each case. */
const seedStacks = async (ctx: MediumTestContext, ownerId: string) => {
  const stacks = {} as Record<Case, { id: string; members: Record<'p' | 'm1' | 'm2', string> }>;
  const labels = new Map<string, { stack: Case; member: 'p' | 'm1' | 'm2' }>();
  let hour = 0;
  for (const stack of CASES) {
    const names = stack === 'all' ? (['p', 'm1'] as const) : (['p', 'm1', 'm2'] as const);
    const members = {} as Record<'p' | 'm1' | 'm2', string>;
    for (const member of names) {
      const id = newUuid();
      const taken = new Date(Date.UTC(2024, 2, 15, hour++));
      await ctx.newAsset({ id, ownerId, fileCreatedAt: taken, localDateTime: taken });
      await ctx.newExif({ assetId: id, make: 'Canon' });
      members[member] = id;
      labels.set(id, { stack, member });
    }
    const { stack: row } = await ctx.newStack(
      { ownerId },
      names.map((name) => members[name]),
    );
    stacks[stack] = { id: row.id, members };
    const marked = PRIVATE[stack].filter((member) => members[member]).map((member) => ({ assetId: members[member] }));
    await ctx.database.insertInto('asset_private').values(marked).execute();
  }
  return { stacks, labels };
};

const seed = async () => {
  const { ctx } = newMediumService(BaseService, {
    database,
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
      StackRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const { user: owner } = await ctx.newUser();
  const { user: partner } = await ctx.newUser();
  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id, inTimeline: true });
  const world = await seedStacks(ctx, owner.id);

  const { session: locked } = await ctx.newSession({ userId: owner.id });
  const { session: unlocked } = await ctx.newSession({ userId: owner.id });
  await unlockSessions(ctx.database, unlocked.id);
  const { session: partnerSession } = await ctx.newSession({ userId: partner.id });
  const auths: Record<'ownerUnlocked' | 'ownerLocked' | 'ownerStockClient' | 'partner', AuthDto> = {
    ownerUnlocked: factory.auth({ user: { id: owner.id }, session: { id: unlocked.id } }),
    ownerLocked: factory.auth({ user: { id: owner.id }, session: { id: locked.id } }),
    ownerStockClient: {
      ...factory.auth({ user: { id: owner.id }, session: { id: locked.id } }),
      stockClient: true,
    } as AuthDto,
    partner: factory.auth({ user: { id: partner.id }, session: { id: partnerSession.id } }),
  };
  return { ctx, owner, partner, auths, ...world };
};

type World = Awaited<ReturnType<typeof seed>>;
type Actor = keyof World['auths'];
const expectedFor = (actor: Actor) => (actor === 'ownerUnlocked' ? UNLOCKED : LOCKED);

/** Every row of the timeline `request` gives `auth`: the photo shown and its stack count, null for no stack. */
const timelineRows = async (timeline: TimelineService, auth: AuthDto, request: TimeBucketDto) => {
  const rows: Array<{ id: string; count: string | null }> = [];
  for (const { timeBucket } of await timeline.getTimeBuckets(auth, request)) {
    const bucket = JSON.parse(await timeline.getTimeBucket(auth, { ...request, timeBucket })) as {
      id: string[];
      stack: Array<[string, string] | null>;
    };
    for (const [index, id] of bucket.id.entries()) {
      rows.push({ id, count: bucket.stack[index]?.[1] ?? null });
    }
  }
  return rows;
};

/** A stack by id, or null when it is not found for the viewer; any other error fails the test. */
const stackOrNull = (request: Promise<StackResponseDto>) =>
  request.catch((error: unknown) => {
    if (error instanceof BadRequestException) {
      return null;
    }
    throw error;
  });

describe('stack stand-ins', () => {
  let world: World;

  beforeAll(async () => {
    world = await seed();
  });

  const name = (id: string | undefined | null) => (id ? world.labels.get(id)?.member : undefined);

  describe.each(['ownerUnlocked', 'ownerLocked', 'ownerStockClient', 'partner'] as Actor[])('%s', (actor) => {
    it('timeline: one row per stack, the shown photo with its count', async () => {
      const timeline = world.ctx.getService(TimelineService);
      const auth = world.auths[actor];
      const request = {
        bucketSize: TimeBucketSize.Month,
        userId: auth.user.id,
        withPartners: actor === 'partner',
        withStacked: true,
        visibility: AssetVisibility.Timeline,
      };
      const seen = Object.fromEntries(CASES.map((stack) => [stack, null])) as Record<Case, Seen>;
      for (const { id, count } of await timelineRows(timeline, auth, request)) {
        const label = world.labels.get(id);
        if (!label) {
          continue;
        }
        expect(seen[label.stack]).toBeNull();
        seen[label.stack] = { shows: label.member, count: count === null ? 'plain' : Number(count) };
      }
      expect(seen).toEqual(expectedFor(actor));
    });

    it("asset detail: the stack's shown primary and count", async () => {
      const assets = world.ctx.getService(AssetService);
      for (const stack of CASES) {
        const expected = expectedFor(actor)[stack];
        if (!expected) {
          await expect(assets.get(world.auths[actor], world.stacks[stack].members.p)).rejects.toThrow(
            'Not found or no asset.read access',
          );
          continue;
        }
        const detail = (await assets.get(
          world.auths[actor],
          world.stacks[stack].members[expected.shows],
        )) as AssetResponseDto;
        const shown = detail.stack
          ? { shows: name(detail.stack.primaryAssetId), count: detail.stack.assetCount }
          : null;
        expect({ stack, shown }).toEqual({
          stack,
          shown: expected.count === 'plain' ? null : expected,
        });
      }
    });
  });

  describe.each(['ownerUnlocked', 'ownerLocked'] as Actor[])('%s', (actor) => {
    it('stacks by id and search: the shown primary first, only the members they see', async () => {
      const stacks = world.ctx.getService(StackService);
      const auth = world.auths[actor];
      const found = await stacks.search(auth, {});
      for (const stack of CASES) {
        const expected = expectedFor(actor)[stack];
        const inSearch = found.find(({ id }) => id === world.stacks[stack].id);
        const byId = await stackOrNull(stacks.get(auth, world.stacks[stack].id));
        for (const response of [inSearch, byId]) {
          const shown = response
            ? { shows: name(response.primaryAssetId), count: response.assets.length as number | 'plain' }
            : null;
          expect({ stack, shown }).toEqual({
            stack,
            shown: expected && expected.count !== 'plain' ? expected : null,
          });
          if (response) {
            expect(name(response.assets[0].id)).toBe(name(response.primaryAssetId));
          }
        }
      }
    });
  });

  it('unstacking, while locked, still acts on the whole stack', async () => {
    const stacks = world.ctx.getService(StackService);
    const { id, members } = world.stacks.primary;
    await stacks.delete(world.auths.ownerLocked, id);
    const rows = await database
      .selectFrom('asset')
      .select('stackId')
      .where('id', 'in', Object.values(members))
      .execute();
    expect(rows.map(({ stackId }) => stackId)).toEqual([null, null, null]);
  });
});

describe('stack writes and search by primary', () => {
  let world: World;

  beforeAll(async () => {
    world = await seed();
  });

  const name = (id: string | undefined | null) => (id ? world.labels.get(id)?.member : undefined);
  const stored = () =>
    Promise.all([
      database.selectFrom('stack').select(['id', 'primaryAssetId', 'updatedAt']).orderBy('id').execute(),
      database
        .selectFrom('asset')
        .select(['id', 'stackId', 'updatedAt'])
        .where('ownerId', '=', world.owner.id)
        .orderBy('id')
        .execute(),
    ]);

  it.each(['allButOne', 'all'] as Case[])(
    'PUT /stacks/:id on a stack that is %s private is not found for the locked owner, and writes nothing',
    async (stack) => {
      const stacks = world.ctx.getService(StackService);
      const { id, members } = world.stacks[stack];
      const before = await stored();
      for (const primaryAssetId of [undefined, ...Object.values(members)]) {
        await expect(stacks.update(world.auths.ownerLocked, id, { primaryAssetId })).rejects.toThrow(
          'Asset stack not found',
        );
      }
      await expect(stored()).resolves.toEqual(before);
    },
  );

  const storedPrimary = (id: string) =>
    database
      .selectFrom('stack')
      .select('primaryAssetId')
      .where('id', '=', id)
      .executeTakeFirstOrThrow()
      .then(({ primaryAssetId }) => name(primaryAssetId));

  it('PUT /stacks/:id refuses a private primary for the locked owner, and writes nothing', async () => {
    const stacks = world.ctx.getService(StackService);
    const { id, members } = world.stacks.member;
    const before = await stored();
    await expect(stacks.update(world.auths.ownerLocked, id, { primaryAssetId: members.m1 })).rejects.toThrow(
      'Primary asset must be in the stack',
    );
    await expect(stored()).resolves.toEqual(before);

    // Control: the unlocked owner may make it the primary. Put back after.
    await stacks.update(world.auths.ownerUnlocked, id, { primaryAssetId: members.m1 });
    await expect(storedPrimary(id)).resolves.toBe('m1');
    await stacks.update(world.auths.ownerUnlocked, id, { primaryAssetId: members.p });
  });

  it('PUT /stacks/:id returns the stand-in view to the locked owner, and keeps the stored primary', async () => {
    const stacks = world.ctx.getService(StackService);
    const { id } = world.stacks.primary;
    const response = await stacks.update(world.auths.ownerLocked, id, {});
    expect({ shows: name(response.primaryAssetId), assets: response.assets.map((asset) => name(asset.id)) }).toEqual({
      shows: 'm1',
      assets: ['m1', 'm2'],
    });
    await expect(storedPrimary(id)).resolves.toBe('p');
  });

  it.each([
    ['ownerLocked', 'p', []],
    ['ownerLocked', 'm1', ['m1']],
    ['ownerLocked', 'm2', []],
    ['ownerUnlocked', 'p', ['p']],
    ['ownerUnlocked', 'm1', []],
  ] as Array<[Actor, 'p' | 'm1' | 'm2', string[]]>)(
    'GET /stacks?primaryAssetId= for %s, asking for %s, finds the stack shown with that primary',
    async (actor, asked, expected) => {
      const stacks = world.ctx.getService(StackService);
      const found = await stacks.search(world.auths[actor], { primaryAssetId: world.stacks.primary.members[asked] });
      expect(found.map((stack) => name(stack.primaryAssetId))).toEqual(expected);
    },
  );
});

/** A fresh owner and partner with the four stacks, for the phone streams, and what a phone draws from them. */
const sync = async () => {
  const ctx = new SyncTestContext(database);
  const { auth: ownerAuth, user: owner } = await ctx.newSyncAuthUser();
  const { auth: partnerAuth, user: partner } = await ctx.newSyncAuthUser();
  await ctx.newPartner({ sharedById: owner.id, sharedWithId: partner.id });
  const world = await seedStacks(ctx, owner.id);
  // A Space holding every member of every stack, with a member who is neither owner nor partner.
  const { auth: memberAuth, user: member } = await ctx.newSyncAuthUser();
  const { space } = await ctx.newSharedSpace({ createdById: owner.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Viewer });
  for (const assetId of world.labels.keys()) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId });
  }
  const name = (id: string | null | undefined) => (id ? world.labels.get(id)?.member : undefined);

  /** Per stack, what a phone draws from the rows it got: the photo with no stack or the stack's primary. */
  const drawn = async (
    auth: typeof ownerAuth,
    types: SyncRequestType[],
    stackTypes: SyncEntityType[],
    assetTypes: SyncEntityType[] = [SyncEntityType.AssetV2, SyncEntityType.PartnerAssetV2],
  ) => {
    const response = await ctx.syncStream(auth, types);
    const stackRows = response.filter(({ type }) => stackTypes.includes(type)).map(({ data }) => data as never);
    const primaries = new Map(
      stackRows.map(({ id, primaryAssetId }: { id: string; primaryAssetId: string }) => [id, primaryAssetId]),
    );
    const assets = response
      .filter(({ type }) => assetTypes.includes(type))
      .map(({ data }) => data as { id: string; stackId: string | null; visibility?: AssetVisibility });
    const seen = Object.fromEntries(CASES.map((stack) => [stack, null])) as Record<Case, Seen>;
    for (const asset of assets) {
      const label = world.labels.get(asset.id);
      if (!label || (asset.visibility && asset.visibility !== AssetVisibility.Timeline)) {
        continue;
      }
      if (!asset.stackId) {
        expect(seen[label.stack]).toBeNull();
        seen[label.stack] = { shows: label.member, count: 'plain' };
      } else if (primaries.get(asset.stackId) === asset.id) {
        const count = assets.filter(
          (other) =>
            other.stackId === asset.stackId && (!other.visibility || other.visibility === AssetVisibility.Timeline),
        ).length;
        seen[label.stack] = { shows: label.member, count };
      }
    }
    // Every stack row names a photo the phone has.
    for (const primary of primaries.values()) {
      expect(assets.some(({ id }) => id === primary)).toBe(true);
    }
    return { seen, response };
  };
  return { ctx, ownerAuth, partnerAuth, memberAuth, world, name, drawn };
};

describe('stack stand-ins on phones', () => {
  it("the owner's phone gets the stand-in", async () => {
    const { ownerAuth, drawn } = await sync();
    const { seen } = await drawn(
      ownerAuth,
      [SyncRequestType.AssetsV2, SyncRequestType.StacksV1],
      [SyncEntityType.StackV1],
    );
    expect(seen).toEqual(LOCKED);
  });

  it("a partner's phone gets the stand-in", async () => {
    const { partnerAuth, drawn } = await sync();
    const { seen } = await drawn(
      partnerAuth,
      [SyncRequestType.PartnerAssetsV2, SyncRequestType.PartnerStacksV1],
      [SyncEntityType.PartnerStackV1],
    );
    expect(seen).toEqual(LOCKED);
  });

  const SPACE_TYPES = [SyncRequestType.SharedSpaceAssetsV1, SyncRequestType.SharedSpaceStacksV1];
  const SPACE_STACKS = [SyncEntityType.SharedSpaceStackV1, SyncEntityType.SharedSpaceStackBackfillV1];
  const SPACE_ASSETS = [
    SyncEntityType.SharedSpaceAssetCreateV1,
    SyncEntityType.SharedSpaceAssetUpdateV1,
    SyncEntityType.SharedSpaceAssetBackfillV1,
  ];

  it("a Space member's phone gets the stand-in", async () => {
    const { memberAuth, drawn } = await sync();
    const { seen } = await drawn(memberAuth, SPACE_TYPES, SPACE_STACKS, SPACE_ASSETS);
    expect(seen).toEqual(LOCKED);
  });

  it("a Space member's phone follows a mark: the stack folds and its last photo comes back plain", async () => {
    const { ctx, memberAuth, world, drawn } = await sync();
    const first = await drawn(memberAuth, SPACE_TYPES, SPACE_STACKS, SPACE_ASSETS);
    await ctx.syncAckAll(memberAuth, first.response);
    const { members } = world.stacks.member;
    await ctx.get(PrivateModeRepository).markPrivate([members.p]);
    const { response } = await drawn(memberAuth, SPACE_TYPES, SPACE_STACKS, SPACE_ASSETS);
    const m2 = response.find(
      ({ type, data }) => SPACE_ASSETS.includes(type) && (data as { id: string }).id === members.m2,
    );
    expect(m2?.data).toMatchObject({ stackId: null });
    expect(response.some(({ type }) => SPACE_STACKS.includes(type))).toBe(false);
  });

  // Mutation-checked: with `syncAlbumAssetColumns` the plain `columns.syncAlbumAsset`, this fails.
  it("the owner's album streams follow a mark too: the stack's last photo comes back plain", async () => {
    const { ctx, ownerAuth, world } = await sync();
    const { members } = world.stacks.member;
    await ctx.newAlbum({ ownerId: ownerAuth.user.id }, [members.p, members.m1, members.m2]);
    const types = [SyncRequestType.AssetsV2, SyncRequestType.StacksV1, SyncRequestType.AlbumAssetsV2];
    await ctx.syncAckAll(ownerAuth, await ctx.syncStream(ownerAuth, types));

    await ctx.get(PrivateModeRepository).markPrivate([members.p]);
    const response = await ctx.syncStream(ownerAuth, types);

    // The album stream writes the same asset row on the phone as AssetSync: if it sent the stack id of a stack the
    // phone no longer has, the photo would drop out of the phone's timeline.
    const ALBUM_ASSETS = new Set<string>([
      SyncEntityType.AlbumAssetCreateV2,
      SyncEntityType.AlbumAssetUpdateV2,
      SyncEntityType.AlbumAssetBackfillV2,
    ]);
    const albumRows = response.filter(
      ({ type, data }) => ALBUM_ASSETS.has(type) && (data as { id: string }).id === members.m2,
    );
    expect(albumRows.length).toBeGreaterThan(0);
    for (const { data } of albumRows) {
      expect(data).toMatchObject({ stackId: null });
    }
    expect(response.some(({ type }) => type === SyncEntityType.StackV1)).toBe(false);
  });

  it('marking and unmarking re-send the stack and its members, and leave the stored primary', async () => {
    const { ctx, ownerAuth, world, name } = await sync();
    const types = [SyncRequestType.AssetsV2, SyncRequestType.StacksV1];
    await ctx.syncAckAll(ownerAuth, await ctx.syncStream(ownerAuth, types));
    const { id, members } = world.stacks.member;
    const privateMode = ctx.get(PrivateModeRepository);

    await privateMode.markPrivate([members.p]);
    const afterMark = await ctx.syncStream(ownerAuth, types);
    const stackRow = afterMark.find(({ type }) => type === SyncEntityType.StackV1)?.data as
      { id: string; primaryAssetId: string } | undefined;
    // p and m1 are private now: m2 alone is shown, so the stack folds and m2 comes again without it.
    expect(stackRow).toBeUndefined();
    const m2 = afterMark.find(
      ({ type, data }) => type === SyncEntityType.AssetV2 && (data as { id: string }).id === members.m2,
    );
    expect(m2?.data).toMatchObject({ stackId: null });
    await ctx.syncAckAll(ownerAuth, afterMark);

    await privateMode.unmarkPrivate([members.m1]);
    const afterUnmark = await ctx.syncStream(ownerAuth, types);
    const back = afterUnmark.find(({ type }) => type === SyncEntityType.StackV1)?.data as
      { id: string; primaryAssetId: string } | undefined;
    expect({ id: back?.id, shows: name(back?.primaryAssetId) }).toEqual({ id, shows: 'm1' });
    const m2Again = afterUnmark.find(
      ({ type, data }) => type === SyncEntityType.AssetV2 && (data as { id: string }).id === members.m2,
    );
    expect(m2Again?.data).toMatchObject({ stackId: id });

    const stored = await database
      .selectFrom('stack')
      .select('primaryAssetId')
      .where('id', '=', id)
      .executeTakeFirstOrThrow();
    expect(name(stored.primaryAssetId)).toBe('p');
  });
});

/*
The stand-in follows the stack: when a member's trash state, visibility or date changes in a stack holding a private
photo, phones get the stack again (the `asset_private_stand_in_update` trigger); the stand-in keeps the stack in the view
its stored primary is in; and stacking from a stand-in merges the whole stack, as stacking from a primary does in
Immich. Each mutation-checked once (trigger body emptied; visibility preference removed; `stackShownBy` reduced to
Immich's `primaryAssetId IN`): the case below failed and its control passed.
*/
/** A stack of p (stored primary, private) and members a, b, c, an hour apart, all the owner's. */
const seedOne = async (
  ctx: MediumTestContext,
  ownerId: string,
  visibility: Partial<Record<string, AssetVisibility>> = {},
) => {
  const ids: Record<'p' | 'a' | 'b' | 'c', string> = { p: newUuid(), a: newUuid(), b: newUuid(), c: newUuid() };
  let hour = 0;
  for (const [label, id] of Object.entries(ids)) {
    const taken = new Date(Date.UTC(2023, 5, 1, hour++));
    await ctx.newAsset({
      id,
      ownerId,
      fileCreatedAt: taken,
      localDateTime: taken,
      visibility: visibility[label] ?? AssetVisibility.Timeline,
    });
    await ctx.newExif({ assetId: id, make: 'Canon' });
  }
  const { stack } = await ctx.newStack({ ownerId }, [ids.p, ids.a, ids.b, ids.c]);
  return { stack, ids };
};

describe('stack stand-ins follow changes', () => {
  it('a trashed stand-in sends the stack again with the next one; a stack with nothing private is not sent', async () => {
    const ctx = new SyncTestContext(database);
    const { auth, user } = await ctx.newSyncAuthUser();
    const { stack, ids } = await seedOne(ctx, user.id);
    const control = await seedOne(ctx, user.id);
    await insertPrivate(ctx.database, ids.p);
    const types = [SyncRequestType.AssetsV2, SyncRequestType.StacksV1];
    await ctx.syncAckAll(auth, await ctx.syncStream(auth, types));

    await ctx.database
      .updateTable('asset')
      .set({ deletedAt: new Date(), status: AssetStatus.Trashed })
      .where('id', 'in', [ids.a, control.ids.a])
      .execute();
    const events = await ctx.syncStream(auth, types);
    const stacks = events
      .filter(({ type }) => type === SyncEntityType.StackV1)
      .map(({ data }) => data as { id: string; primaryAssetId: string });
    expect(stacks).toEqual([expect.objectContaining({ id: stack.id, primaryAssetId: ids.b })]);
  });

  // Mutation-checked: with `stackFolded` not testing the stored primary, both stacks are sent, one with no primary.
  it('a stack whose private primary is trashed folds like any other: no stack row, and its last photo plain', async () => {
    const ctx = new SyncTestContext(database);
    const { auth, user } = await ctx.newSyncAuthUser();
    const partner = await ctx.newSyncAuthUser();
    await ctx.newPartner({ sharedById: user.id, sharedWithId: partner.user.id });
    const gone = await seedOne(ctx, user.id);
    const plain = await seedOne(ctx, user.id);
    const control = await seedOne(ctx, user.id);
    await ctx.database
      .insertInto('asset_private')
      .values([{ assetId: gone.ids.p }, { assetId: plain.ids.p }])
      .execute();
    await ctx.database
      .updateTable('asset')
      .set({ deletedAt: new Date(), status: AssetStatus.Trashed })
      .where('id', 'in', [
        ...Object.values(gone.ids),
        plain.ids.p,
        plain.ids.b,
        plain.ids.c,
        ...Object.values(control.ids),
      ])
      .execute();

    const streams = [
      { receiver: auth, types: [SyncRequestType.AssetsV2, SyncRequestType.StacksV1], stack: SyncEntityType.StackV1 },
      {
        receiver: partner.auth,
        types: [SyncRequestType.PartnerAssetsV2, SyncRequestType.PartnerStacksV1],
        stack: SyncEntityType.PartnerStackV1,
      },
    ];
    for (const { receiver, types, stack } of streams) {
      const events = await ctx.syncStream(receiver, types);
      const stacks = events
        .filter(({ type }) => type === stack)
        .map(({ data }) => data as { id: string; primaryAssetId: string | null });
      // Control: a stack with nothing private keeps Immich's row, its trashed primary included.
      expect(stacks).toEqual([expect.objectContaining({ id: control.stack.id, primaryAssetId: control.ids.p })]);
      const a = events.find(({ data }) => (data as { id?: string }).id === plain.ids.a);
      expect(a?.data).toMatchObject({ stackId: null });
    }
  });

  it("the stand-in keeps the stack in its stored primary's view: an archived member is not picked for the timeline", async () => {
    const world = await seed();
    const { stack, ids } = await seedOne(world.ctx, world.owner.id, { a: AssetVisibility.Archive });
    await insertPrivate(world.ctx.database, ids.p);
    const timeline = world.ctx.getService(TimelineService);
    const request = {
      bucketSize: TimeBucketSize.Month,
      userId: world.owner.id,
      withStacked: true,
      visibility: AssetVisibility.Timeline,
    };
    const rows = await timelineRows(timeline, world.auths.ownerLocked, request);
    const shown = rows.filter(({ id }) => Object.values(ids).includes(id));
    // b stands in (a is archived), with b and c to count.
    expect(shown).toEqual([{ id: ids.b, count: '2' }]);
    const byId = await world.ctx.getService(StackService).get(world.auths.ownerLocked, stack.id);
    expect(byId.primaryAssetId).toBe(ids.b);
  });

  it('stacking a stand-in while locked merges its whole stack; stacking a member while unlocked takes only it', async () => {
    const world = await seed();
    const stacks = world.ctx.getService(StackService);
    const members = async (stackId: string) =>
      world.ctx.database
        .selectFrom('asset')
        .select('id')
        .where('stackId', '=', stackId)
        .execute()
        .then((rows) => rows.map(({ id }) => id).toSorted());

    const locked = await seedOne(world.ctx, world.owner.id);
    await insertPrivate(world.ctx.database, locked.ids.p);
    const { asset: x } = await world.ctx.newAsset({ ownerId: world.owner.id });
    const merged = await stacks.create(world.auths.ownerLocked, { assetIds: [locked.ids.a, x.id] });
    expect(await members(merged.id)).toEqual([...Object.values(locked.ids), x.id].toSorted());
    await expect(members(locked.stack.id)).resolves.toEqual([]);

    // Control: p is not private, so a is an ordinary member, and Immich takes it alone into the new stack.
    const unlocked = await seedOne(world.ctx, world.owner.id);
    const { asset: y } = await world.ctx.newAsset({ ownerId: world.owner.id });
    const taken = await stacks.create(world.auths.ownerUnlocked, { assetIds: [unlocked.ids.a, y.id] });
    expect(await members(taken.id)).toEqual([unlocked.ids.a, y.id].toSorted());
    await expect(members(unlocked.stack.id)).resolves.toEqual(
      [unlocked.ids.p, unlocked.ids.b, unlocked.ids.c].toSorted(),
    );
  });
});
