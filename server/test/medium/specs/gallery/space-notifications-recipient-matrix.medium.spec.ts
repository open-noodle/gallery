/**
Space notifications: RECIPIENT × SETTING × EVENT matrix (rule 7).

Who receives a notification row is an authorization decision the access and RBAC oracles do not reach: the producers
pick recipients themselves (the space's member rows, the invitee) and write rows into their bell. This file is the
guarantee for the space half of specs/2026-12-14-mobile-notifications-design.md ("Producers", "Control"):

  - new photos reach the space's current members other than the person who added them, only when that member has an
    eligible phone (allowed or provisional, checked in within 30 days), the kind on, the space on and not muted;
  - a library scan into a library-linked space reaches nobody;
  - an invite reaches the invitee only, when they have an eligible phone and the kind on; the per-space switch is not
    theirs yet and does not apply;
  - nobody outside the space, a removed member and a server admin who is not a member included, ever gets a row.

Every combination is enumerated:
  recipients the actor, a member of each SharedSpaceRole, a removed member, a non-member, a non-member server admin
  settings   all on; the event's kind off; the space off; the space muted; no device; a device with notifications
             denied; a device last seen 31 days ago
  events     add assets, link an album, a library scan, an invite (the role recipients are the ones invited)

The expected rows come from `expectedRow`, which restates the design's rules and imports nothing from the production
code. Per case it compares every notification row of the world's users and every member's watermark, so a denied
recipient has neither a row nor a moved watermark. The grid is snapshotted (`-u` to accept a reviewed change).

Mutation-checked once: removing the space filter from SpaceNotificationRepository.getNewAssetsRecipients and from
advanceNotifiedUpTo (every user who is a member of any space becomes a recipient) fails this spec for the removed
member, the non-member and the admin, who are members of another space. Removing it from the recipient query alone
writes nothing more, because the watermark update finds no member row of this space and the pass stops there.
*/
import { Kysely, sql } from 'kysely';
import { JobName, NotificationDevicePermission, NotificationDevicePlatform, SharedSpaceRole } from 'src/enum.js';
import { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import { SpaceNotificationRepository } from 'src/gallery/repositories/space-notification.repository.js';
import { SpaceNotificationService } from 'src/gallery/services/space-notification.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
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

// ---------------------------------------------------------------------------------------------------------------
// Dimensions
// ---------------------------------------------------------------------------------------------------------------

/** Every SharedSpaceRole maps to a recipient who holds it; a new role fails the coverage test below. */
const RECIPIENT_FOR_ROLE: Record<SharedSpaceRole, Recipient> = {
  [SharedSpaceRole.Owner]: 'owner',
  [SharedSpaceRole.Editor]: 'editor',
  [SharedSpaceRole.Viewer]: 'viewer',
};
const ROLE_OF: Partial<Record<Recipient, SharedSpaceRole>> = {
  owner: SharedSpaceRole.Owner,
  editor: SharedSpaceRole.Editor,
  viewer: SharedSpaceRole.Viewer,
};
const EXTRA_RECIPIENTS = ['actor', 'removed-member', 'non-member', 'non-member-admin'] as const;
type Recipient = 'owner' | 'editor' | 'viewer' | (typeof EXTRA_RECIPIENTS)[number];
const RECIPIENTS: Recipient[] = [
  ...Object.values(SharedSpaceRole).map((role) => RECIPIENT_FOR_ROLE[role]),
  ...EXTRA_RECIPIENTS,
];
const ROLE_RECIPIENTS: Recipient[] = ['owner', 'editor', 'viewer'];

const SETTINGS = [
  'all-on',
  'kind-off',
  'space-off',
  'space-muted',
  'no-device',
  'device-denied',
  'device-stale',
] as const;
type Setting = (typeof SETTINGS)[number];

const EVENTS = ['addAssets', 'linkAlbum', 'libraryScan', 'invite'] as const;
type Event = (typeof EVENTS)[number];

const kindOf = (event: Event) => (event === 'invite' ? 'spaceInvite' : 'spaceNewAssets');

// ---------------------------------------------------------------------------------------------------------------
// Truth table: the design's rules, restated independently of the production code
// ---------------------------------------------------------------------------------------------------------------

const DEVICE_SETTINGS = new Set<Setting>(['no-device', 'device-denied', 'device-stale']);

/** The kind of the one row the recipient should have after the event, or null for none. */
const expectedRow = (recipient: Recipient, setting: Setting, event: Event): string | null => {
  // Account-level gates, whatever the event.
  if (setting === 'kind-off' || DEVICE_SETTINGS.has(setting)) {
    return null;
  }
  switch (event) {
    case 'addAssets':
    case 'linkAlbum': {
      // Current members other than the actor, with the space on and not muted.
      if (!ROLE_OF[recipient]) {
        return null;
      }
      return setting === 'space-off' || setting === 'space-muted' ? null : 'spaceNewAssets';
    }
    case 'libraryScan': {
      // No human actor: nobody.
      return null;
    }
    case 'invite': {
      // Only the invitee; the per-space switch is not theirs until they are in.
      return ROLE_OF[recipient] ? 'spaceInvite' : null;
    }
  }
};

// ---------------------------------------------------------------------------------------------------------------
// World
// ---------------------------------------------------------------------------------------------------------------

const setup = () => {
  const { sut, ctx } = newMediumService(SpaceNotificationService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      NotificationRepository,
      NotificationSettingsRepository,
      PartnerRepository,
      SharedSpaceRepository,
      SpaceNotificationRepository,
      SystemMetadataRepository,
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
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  ctx.getMock(JobRepository).queueAll.mockResolvedValue(void 0);
  ctx.getMock(EventRepository).emit.mockResolvedValue(void 0);
  return { sut, ctx, spaces: ctx.getService(SharedSpaceService) };
};

type Ctx = ReturnType<typeof setup>['ctx'];
type User = { id: string; email: string; name: string; isAdmin: boolean };

const authOf = (user: User) =>
  factory.auth({ user: { id: user.id, email: user.email, name: user.name, isAdmin: user.isAdmin } });

/** A fresh world for one (setting, event) case: every recipient with the setting applied. */
const buildWorld = async (ctx: Ctx, spaces: SharedSpaceService, setting: Setting, event: Event) => {
  const db = ctx.database;
  const settings = ctx.get(NotificationSettingsRepository);
  const users = {} as Record<Recipient, User>;
  for (const recipient of RECIPIENTS) {
    const { user } = await ctx.newUser({ name: recipient, isAdmin: recipient === 'non-member-admin' });
    users[recipient] = { id: user.id, email: user.email, name: user.name, isAdmin: user.isAdmin };

    if (setting !== 'no-device') {
      const { session } = await ctx.newSession({ userId: user.id });
      const permission =
        setting === 'device-denied' ? NotificationDevicePermission.Denied : NotificationDevicePermission.Allowed;
      await settings.checkIn(session.id as string, NotificationDevicePlatform.Android, permission);
      if (setting === 'device-stale') {
        await db
          .updateTable('notification_device')
          .set({ lastSeenAt: sql`now() - interval '31 days'` } as any)
          .where('sessionId', '=', session.id as string)
          .execute();
      }
    }
    if (setting === 'kind-off') {
      await settings.updatePreferences(user.id, [{ kind: kindOf(event), value: 'off' }], []);
    }
  }

  const { space } = await ctx.newSharedSpace({ name: 'Family', createdById: users.actor.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.actor.id, role: SharedSpaceRole.Owner });
  // For an invite, the role recipients are not in yet: the event adds them.
  if (event !== 'invite') {
    for (const recipient of ROLE_RECIPIENTS) {
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users[recipient].id, role: ROLE_OF[recipient] });
    }
  }
  await ctx.newSharedSpaceMember({
    spaceId: space.id,
    userId: users['removed-member'].id,
    role: SharedSpaceRole.Editor,
  });
  await spaces.removeMember(authOf(users.actor), space.id, users['removed-member'].id);

  // The outsiders are members of another space, so a recipient query that forgot the space would reach them.
  const { space: elsewhere } = await ctx.newSharedSpace({ name: 'Elsewhere', createdById: users['non-member'].id });
  for (const outsider of ['removed-member', 'non-member', 'non-member-admin'] as const) {
    await ctx.newSharedSpaceMember({ spaceId: elsewhere.id, userId: users[outsider].id, role: SharedSpaceRole.Viewer });
  }

  // The per-space switches, on every member row of the space.
  if (setting === 'space-off' || setting === 'space-muted') {
    await db
      .updateTable('shared_space_member')
      .set(setting === 'space-off' ? { notifyNewAssets: false } : { notifyMutedUntil: sql`now() + interval '7 days'` })
      .where('spaceId', '=', space.id)
      .execute();
  }
  // Everyone joined an hour ago, so what the event adds is new to them.
  await db
    .updateTable('shared_space_member')
    .set({ joinedAt: sql`now() - interval '1 hour'` } as any)
    .where('spaceId', 'in', [space.id, elsewhere.id])
    .execute();

  return { users, spaceId: space.id };
};

const runEvent = async (
  ctx: Ctx,
  spaces: SharedSpaceService,
  event: Event,
  users: Record<Recipient, User>,
  spaceId: string,
) => {
  const actor = users.actor;
  switch (event) {
    case 'addAssets': {
      const { asset } = await ctx.newAsset({ ownerId: actor.id });
      await spaces.addAssets(authOf(actor), spaceId, { assetIds: [asset.id] });
      break;
    }
    case 'linkAlbum': {
      const { asset } = await ctx.newAsset({ ownerId: actor.id });
      const { album } = await ctx.newAlbum({ ownerId: actor.id, albumName: 'Summer' }, [asset.id]);
      await spaces.linkAlbum(authOf(actor), spaceId, album.id);
      break;
    }
    case 'libraryScan': {
      // What a scan leaves behind: a library linked to the space, and new assets in it. Nothing calls the space.
      const { library } = await ctx.newLibrary({ ownerId: actor.id });
      await ctx.newSharedSpaceLibrary({ spaceId, libraryId: library.id, addedById: actor.id });
      await ctx.newAsset({ ownerId: actor.id, libraryId: library.id });
      break;
    }
    case 'invite': {
      for (const recipient of ROLE_RECIPIENTS) {
        await spaces.addMember(authOf(actor), spaceId, { userId: users[recipient].id, role: ROLE_OF[recipient] });
      }
      break;
    }
  }
};

// ---------------------------------------------------------------------------------------------------------------
// The matrix
// ---------------------------------------------------------------------------------------------------------------

describe('space notifications: recipient × setting × event', () => {
  it('maps every SharedSpaceRole to a recipient', () => {
    for (const role of Object.values(SharedSpaceRole)) {
      expect(RECIPIENT_FOR_ROLE[role]).toBeDefined();
    }
  });

  it('writes exactly the rows of the truth table, and moves only the notified members’ watermarks', async () => {
    const { sut, ctx, spaces } = setup();
    const db = ctx.database;
    const grid: Record<string, string> = {};
    const mismatches: string[] = [];

    for (const setting of SETTINGS) {
      for (const event of EVENTS) {
        const job = ctx.getMock(JobRepository);
        const { users, spaceId } = await buildWorld(ctx, spaces, setting, event);
        job.queue.mockClear();
        job.queueAll.mockClear();

        await runEvent(ctx, spaces, event, users, spaceId);
        // The job runs for every event, so a library scan is shown to count nothing even if another add fires it.
        const queued = [
          ...job.queue.mock.calls.map(([item]) => item),
          ...job.queueAll.mock.calls.flatMap(([items]) => items),
        ].some((item) => item.name === JobName.SpaceNewAssetsNotify);
        const shouldQueue = event === 'addAssets' || event === 'linkAlbum';
        if (queued !== shouldQueue) {
          mismatches.push(`${setting}|${event}: queued=${queued}, expected ${shouldQueue}`);
        }
        await sut.handleSpaceNewAssets({ spaceId });

        const userIds = RECIPIENTS.map((recipient) => users[recipient].id);
        const rows = await db
          .selectFrom('notification')
          .select(['userId', 'data', 'readAt'])
          .where('userId', 'in', userIds)
          .execute();
        const watermarks = await db
          .selectFrom('shared_space_member')
          .select(['userId', 'notifiedUpTo'])
          .where('spaceId', '=', spaceId)
          .execute();

        for (const recipient of RECIPIENTS) {
          const key = `${recipient}|${setting}|${event}`;
          const fail = (why: string) => {
            mismatches.push(`${key}: ${why}`);
          };
          const own = rows.filter((row) => row.userId === users[recipient].id);
          const kinds = own.map((row) => (row.data as { gallery?: { kind?: string } })?.gallery?.kind ?? 'other');
          const expected = expectedRow(recipient, setting, event);

          if (JSON.stringify(kinds) !== JSON.stringify(expected ? [expected] : [])) {
            fail(`rows ${JSON.stringify(kinds)}, expected ${JSON.stringify(expected ? [expected] : [])}`);
          }
          for (const row of own) {
            const gallery = (row.data as { gallery: Record<string, unknown> }).gallery;
            if (gallery.spaceId !== spaceId || row.readAt !== null) {
              fail(`row about ${String(gallery.spaceId)} readAt ${String(row.readAt)}`);
            }
            if (gallery.kind === 'spaceNewAssets' && (gallery.count !== 1 || gallery.actorCount !== 1)) {
              fail(`count ${String(gallery.count)} actorCount ${String(gallery.actorCount)}`);
            }
          }

          const watermark = watermarks.find((member) => member.userId === users[recipient].id)?.notifiedUpTo ?? null;
          if ((watermark !== null) !== (expected === 'spaceNewAssets')) {
            fail(`watermark ${String(watermark)}`);
          }

          grid[key] = expected === null && kinds.length === 0 ? '-' : kinds.join(',');
        }
      }
    }

    expect(mismatches).toEqual([]);
    expect(Object.keys(grid)).toHaveLength(RECIPIENTS.length * SETTINGS.length * EVENTS.length);

    const counts: Record<string, number> = {};
    for (const value of Object.values(grid)) {
      counts[value] = (counts[value] ?? 0) + 1;
    }
    const sorted = Object.fromEntries(Object.entries(grid).toSorted(([a], [b]) => a.localeCompare(b)));
    expect({ counts, grid: sorted }).toMatchSnapshot();
  }, 120_000);
});
