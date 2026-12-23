/**
Memory and cleanup notifications: RECIPIENT × SETTING × PRODUCER matrix (rule 7).

Who receives a notification row is an authorization decision the access and RBAC oracles do not reach: the daily
producers read a user's memories and cleanup queues and write a row into a bell. This file is the guarantee for the
memory and cleanup half of specs/2026-12-14-mobile-notifications-design.md ("Producers"):

  - a memory row names one of the recipient's own memories, and a cleanup row counts the recipient's own library;
  - so a user who can see another user's photos (their partner, a member of a space holding them, a server admin)
    never receives a row about that user's memories or cleanup queues;
  - and nobody receives one with the kind off.

Every combination is enumerated:
  recipients the owner of the memory and the photos, their partner (sharing into the timeline), a member of a space
             holding the photos, a stranger, a server admin
  settings   the kind on for everyone (memory daily, cleanup on); the kind off for everyone
  producers  new memory (one memory showing today); cleanup reminder (a baseline, then three new screenshots)

Every recipient has an eligible phone; only the owner has memories or photos. The expected rows come from
`expectedRow`, which restates the design's rules and imports nothing from the production code. Per case it compares
every notification row of the world's users and every user's memory watermark, so a denied recipient has neither a row
nor a moved watermark. The grid is snapshotted (`-u` to accept a reviewed change).

Mutation-checked once: removing the owner filter from NotificationProducerRepository.getMemoriesShowingOn (every
user's memories show for each recipient) fails `memory / kind-on` and the snapshot, the recipients other than the owner
getting a row about the owner's memory; removing the owner filter from the cleanup queue scope (withCleanupScope)
fails `cleanup / kind-on` and the snapshot the same way.
*/
import { Kysely } from 'kysely';
import {
  AssetVisibility,
  MemoryType,
  NotificationDevicePermission,
  NotificationDevicePlatform,
  SharedSpaceRole,
} from 'src/enum.js';
import { CleanupRepository } from 'src/gallery/repositories/cleanup.repository.js';
import { NotificationProducerRepository } from 'src/gallery/repositories/notification-producer.repository.js';
import { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import { NotificationProducerService } from 'src/gallery/services/notification-producer.service.js';
import { NotificationSettingsService } from 'src/gallery/services/notification-settings.service.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

afterAll(async () => {
  await defaultDatabase.destroy();
});

afterEach(() => {
  vi.useRealTimers();
});

// ---------------------------------------------------------------------------------------------------------------
// Dimensions
// ---------------------------------------------------------------------------------------------------------------

const RECIPIENTS = ['owner', 'partner', 'space-member', 'stranger', 'admin'] as const;
type Recipient = (typeof RECIPIENTS)[number];
const SETTINGS = ['kind-on', 'kind-off'] as const;
type Setting = (typeof SETTINGS)[number];
const PRODUCERS = ['memory', 'cleanup'] as const;
type Producer = (typeof PRODUCERS)[number];

// ---------------------------------------------------------------------------------------------------------------
// Truth table, from the design: a row is about the recipient's own memories or library, and only with the kind on.
// ---------------------------------------------------------------------------------------------------------------

const expectedRow = (recipient: Recipient, setting: Setting): boolean => recipient === 'owner' && setting === 'kind-on';

// ---------------------------------------------------------------------------------------------------------------
// World
// ---------------------------------------------------------------------------------------------------------------

const setup = () =>
  newMediumService(NotificationProducerService, {
    database: defaultDatabase,
    real: [
      AssetRepository,
      CleanupRepository,
      ConfigRepository,
      DatabaseRepository,
      MemoryRepository,
      NotificationProducerRepository,
      NotificationRepository,
      NotificationSettingsRepository,
      PartnerRepository,
      SessionRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [ResourceRepository, EventRepository, JobRepository, LoggingRepository, WebsocketRepository],
  });

type Ctx = ReturnType<typeof setup>['ctx'];

const DAY_MS = 24 * 60 * 60 * 1000;
const today = new Date(new Date().toISOString().slice(0, 10) + 'T00:00:00.000Z');
const onDay = (offset: number) => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(today.getTime() + offset * DAY_MS + 3 * 60 * 60 * 1000));
};

let assetsMade = 0;

const newWorld = async (ctx: Ctx, setting: Setting) => {
  const settings = ctx.getService(NotificationSettingsService);
  const users = {} as Record<Recipient, string>;
  for (const recipient of RECIPIENTS) {
    const { user } = await ctx.newUser({ isAdmin: recipient === 'admin' });
    const { session } = await ctx.newSession({ userId: user.id });
    const auth = factory.auth({ user: { id: user.id, email: user.email }, session: { id: session.id as string } });
    await settings.checkIn(auth, {
      platform: NotificationDevicePlatform.Ios,
      permission: NotificationDevicePermission.Allowed,
    });
    await settings.updatePreferences(auth, {
      values: setting === 'kind-on' ? { memory: 'daily', cleanup: 'on' } : { memory: 'off', cleanup: 'off' },
    });
    users[recipient] = user.id;
  }

  const owner = users.owner;
  await ctx.newPartner({ sharedById: owner, sharedWithId: users.partner, inTimeline: true });
  const { space } = await ctx.newSharedSpace({ name: 'Family', createdById: owner, faceRecognitionEnabled: false });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users['space-member'], role: SharedSpaceRole.Viewer });

  /** The owner's photos, each in the space, so every other recipient but the stranger can see them. */
  const newPhotos = async (count: number, { screenshot }: { screenshot: boolean }) => {
    const ids: string[] = [];
    for (let i = 0; i < count; i++) {
      const takenAt = new Date(Date.UTC(2012, 0, 1) + ++assetsMade * DAY_MS);
      const { asset } = await ctx.newAsset({
        ownerId: owner,
        visibility: AssetVisibility.Timeline,
        localDateTime: takenAt,
        fileCreatedAt: takenAt,
      });
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner });
      if (screenshot) {
        await ctx.database
          .insertInto('asset_quality')
          .values({ assetId: asset.id, ownerId: owner, isScreenshot: true, version: 1, screenshotVersion: 1 } as any)
          .execute();
      }
      ids.push(asset.id);
    }
    return ids;
  };

  return { users, newPhotos };
};

const runProducer = async (
  ctx: Ctx,
  sut: NotificationProducerService,
  world: Awaited<ReturnType<typeof newWorld>>,
  producer: Producer,
) => {
  if (producer === 'memory') {
    const year = today.getUTCFullYear() - 5;
    const memoryAt = new Date(today);
    memoryAt.setUTCFullYear(year);
    const { memory } = await ctx.newMemory({
      ownerId: world.users.owner,
      type: MemoryType.OnThisDay,
      data: { year },
      memoryAt,
      showAt: today,
      hideAt: new Date(today.getTime() + DAY_MS - 1),
    });
    for (const assetId of await world.newPhotos(3, { screenshot: false })) {
      await ctx.newMemoryAsset({ memoryId: memory.id!, assetId });
    }
    onDay(0);
    await sut.handleMemoryNotify();
    return;
  }

  await world.newPhotos(2, { screenshot: true });
  onDay(0);
  await sut.handleCleanupNotify();
  await world.newPhotos(3, { screenshot: true });
  onDay(1);
  await sut.handleCleanupNotify();
};

const observe = async (ctx: Ctx, userId: string) => {
  const rows = await ctx.database.selectFrom('notification').select(['data']).where('userId', '=', userId).execute();
  const watermark = await ctx.database
    .selectFrom('notification_state')
    .select('watermark')
    .where('userId', '=', userId)
    .where('kind', '=', 'memory')
    .executeTakeFirst();
  return {
    kinds: rows.map((row) => (row.data as { gallery: { kind: string } }).gallery.kind),
    memoryWatermark: !!watermark?.watermark,
  };
};

// ---------------------------------------------------------------------------------------------------------------
// The matrix
// ---------------------------------------------------------------------------------------------------------------

describe('memory and cleanup notifications: recipient × setting × producer (rule 7)', () => {
  const grid: Record<string, Record<Recipient, string>> = {};

  for (const producer of PRODUCERS) {
    for (const setting of SETTINGS) {
      it(`${producer} / ${setting}`, async () => {
        const { sut, ctx } = setup();
        const world = await newWorld(ctx, setting);
        await runProducer(ctx, sut, world, producer);
        vi.useRealTimers();

        const row = {} as Record<Recipient, string>;
        for (const recipient of RECIPIENTS) {
          const observed = await observe(ctx, world.users[recipient]);
          const expected = expectedRow(recipient, setting);
          expect({ recipient, ...observed }, `${producer} / ${setting} / ${recipient}`).toEqual({
            recipient,
            kinds: expected ? [producer] : [],
            memoryWatermark: expected && producer === 'memory',
          });
          row[recipient] = observed.kinds.length > 0 ? 'row' : '-';
        }
        grid[`${producer} / ${setting}`] = row;
      });
    }
  }

  it('grid snapshot', () => {
    expect(Object.keys(grid)).toHaveLength(PRODUCERS.length * SETTINGS.length);
    expect(grid).toMatchSnapshot();
  });
});
