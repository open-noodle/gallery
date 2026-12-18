/**
Mobile notification settings: ACTOR × SPACE SETTING × OPERATION matrix (rule 7).

The access and RBAC oracles do not reach the gates these writes go through: `requireMembership` / `requireRole` in
SharedSpaceService, and the caller's own user id in NotificationSettingsService. This file is the RBAC guarantee for
the settings half of specs/2026-12-14-mobile-notifications-design.md ("Server storage", "API contract"):

  - a member sets their own per-space notification settings (on/off, muted until) through the caller-only member
    preferences path, whatever their role;
  - nobody sets another member's, in particular not an owner or editor through updateMember, which writes another
    member's row;
  - a member's own per-space settings appear on their own member row and on nobody else's view of it;
  - per-kind settings are the caller's own: reading and changing them touches only the caller's rows.

Every combination is enumerated:
  actors     every SharedSpaceRole + a removed member + a non-member user + a non-member server admin (no bypass)
  setting    the space's editorsCanChangeRoles {false, true}: whether updateMember lets an editor through at all
  operations setOwnSpace(off + muted), setOwnSpace(unmute), updateMember(other, + notify fields), getMembers,
             getPreferences, updatePreferences(memory=daily)

The expected outcome and post-state come from `expectedOutcome` / `expectedAfter`, which restate the design's rules
and import nothing from the production code. Per case: the outcome matches; the whole shared_space_member table and
notification_preference table equal the expected post-state (a refused call leaves both as they were). The grid is
snapshotted, so any change to who may do what is a reviewed snapshot diff (`-u`).

Mutation-checked once: removing requireMembership from updateMemberPreferences, and passing updateMember's whole DTO
to the repository, each fail this spec.
*/
import { BadRequestException, ForbiddenException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { SharedSpaceRole } from 'src/enum.js';
import { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import { NotificationSettingsService } from 'src/gallery/services/notification-settings.service.js';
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

/** Every SharedSpaceRole maps to an actor who holds it; a new role fails the coverage test below. */
const ACTOR_FOR_ROLE: Record<SharedSpaceRole, Actor> = {
  [SharedSpaceRole.Owner]: 'owner',
  [SharedSpaceRole.Editor]: 'editor',
  [SharedSpaceRole.Viewer]: 'viewer',
};
const EXTRA_ACTORS = ['removed-member', 'non-member', 'non-member-admin'] as const;
type Actor = 'owner' | 'editor' | 'viewer' | (typeof EXTRA_ACTORS)[number];
const ACTORS: Actor[] = [...Object.values(SharedSpaceRole).map((role) => ACTOR_FOR_ROLE[role]), ...EXTRA_ACTORS];
const ROLE_OF: Partial<Record<Actor, SharedSpaceRole>> = {
  owner: SharedSpaceRole.Owner,
  editor: SharedSpaceRole.Editor,
  viewer: SharedSpaceRole.Viewer,
};

const SETTINGS = [false, true];

const MUTED_UNTIL = '2030-01-01T00:00:00.000Z';

type Op =
  | 'setOwnSpace(off,muted)'
  | 'setOwnSpace(unmute)'
  | 'updateMember(other,+notify)'
  | 'getMembers'
  | 'getPreferences'
  | 'updatePreferences(memory=daily)';
const OPS: Op[] = [
  'setOwnSpace(off,muted)',
  'setOwnSpace(unmute)',
  'updateMember(other,+notify)',
  'getMembers',
  'getPreferences',
  'updatePreferences(memory=daily)',
];

// ---------------------------------------------------------------------------------------------------------------
// Truth table: the design's rules, restated independently of the production code
// ---------------------------------------------------------------------------------------------------------------

type Outcome = 'ok' | 'forbidden';

const expectedOutcome = (actor: Actor, editorsCanChangeRoles: boolean, op: Op): Outcome => {
  const role = ROLE_OF[actor];
  switch (op) {
    case 'setOwnSpace(off,muted)':
    case 'setOwnSpace(unmute)':
    case 'getMembers': {
      // Any member, any role; a removed member and a server admin who is not a member are not members.
      return role ? 'ok' : 'forbidden';
    }
    case 'updateMember(other,+notify)': {
      // Unchanged role gate: an owner, or an editor where the space lets editors change roles.
      if (role === SharedSpaceRole.Owner) {
        return 'ok';
      }
      return role === SharedSpaceRole.Editor && editorsCanChangeRoles ? 'ok' : 'forbidden';
    }
    case 'getPreferences':
    case 'updatePreferences(memory=daily)': {
      // The caller's own account settings: everyone signed in.
      return 'ok';
    }
  }
};

/** A member row's notification columns, as the state the matrix compares. */
type MemberNotify = { notifyNewAssets: boolean; notifyMutedUntil: string | null };
/** The case's starting state: every member on and unmuted, except the actor's row for the unmute operation. */
const startOf = (actor: Actor, op: Op, user: Actor): MemberNotify =>
  op === 'setOwnSpace(unmute)' && user === actor
    ? { notifyNewAssets: false, notifyMutedUntil: MUTED_UNTIL }
    : { notifyNewAssets: true, notifyMutedUntil: null };

/** After an allowed call: only the actor's own member row and preference rows change, and only for their own op. */
const expectedAfter = (
  actor: Actor,
  op: Op,
  outcome: Outcome,
  user: Actor,
): { notify: MemberNotify; memory: string | null } => {
  const notify = startOf(actor, op, user);
  if (outcome !== 'ok' || user !== actor) {
    return { notify, memory: null };
  }
  if (op === 'setOwnSpace(off,muted)') {
    return { notify: { notifyNewAssets: false, notifyMutedUntil: MUTED_UNTIL }, memory: null };
  }
  if (op === 'setOwnSpace(unmute)') {
    // Partial: notifyNewAssets was not sent and stays as it was.
    return { notify: { notifyNewAssets: false, notifyMutedUntil: null }, memory: null };
  }
  if (op === 'updatePreferences(memory=daily)') {
    return { notify, memory: 'daily' };
  }
  return { notify, memory: null };
};

// ---------------------------------------------------------------------------------------------------------------
// World
// ---------------------------------------------------------------------------------------------------------------

const MEMBER_ACTORS: Actor[] = ['owner', 'editor', 'viewer'];

const setup = async () => {
  const { sut: spaces, ctx } = newMediumService(SharedSpaceService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      ConfigRepository,
      DatabaseRepository,
      NotificationSettingsRepository,
      PartnerRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [ResourceRepository, EventRepository, LoggingRepository, JobRepository, StorageRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue(void 0);
  ctx.getMock(JobRepository).queueAll.mockResolvedValue(void 0);
  const notifications = ctx.getService(NotificationSettingsService);

  const users = {} as Record<Actor | 'bystander', { id: string; email: string; isAdmin: boolean }>;
  for (const fixture of [...ACTORS, 'bystander'] as const) {
    const { user } = await ctx.newUser({ isAdmin: fixture === 'non-member-admin' });
    users[fixture] = { id: user.id, email: user.email, isAdmin: user.isAdmin };
  }

  const { space } = await ctx.newSharedSpace({ createdById: users.owner.id, faceRecognitionEnabled: false });
  for (const actor of MEMBER_ACTORS) {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users[actor].id, role: ROLE_OF[actor] });
  }
  // updateMember's target: a viewer nobody acts as.
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.bystander.id, role: SharedSpaceRole.Viewer });
  // A former member: joined, then removed through the service.
  await ctx.newSharedSpaceMember({
    spaceId: space.id,
    userId: users['removed-member'].id,
    role: SharedSpaceRole.Viewer,
  });
  await spaces.removeMember(authOf(users.owner), space.id, users['removed-member'].id);

  return { spaces, notifications, ctx, users, spaceId: space.id };
};

const authOf = (user: { id: string; email: string; isAdmin: boolean }) =>
  factory.auth({ user: { id: user.id, email: user.email, isAdmin: user.isAdmin } });

const classify = (error: unknown): Outcome | string => {
  if (error instanceof ForbiddenException) {
    return 'forbidden';
  }
  if (error instanceof BadRequestException) {
    return `bad-request:${error.message}`;
  }
  return `unexpected:${String(error)}`;
};

// ---------------------------------------------------------------------------------------------------------------
// The matrix
// ---------------------------------------------------------------------------------------------------------------

describe('notification settings: actor × setting × operation', () => {
  it('maps every SharedSpaceRole to an actor', () => {
    for (const role of Object.values(SharedSpaceRole)) {
      expect(ACTOR_FOR_ROLE[role]).toBeDefined();
    }
  });

  it('allows exactly the truth table, and only ever changes the actor’s own settings', async () => {
    const { spaces, notifications, ctx, users, spaceId } = await setup();
    const db = ctx.database;
    const everyone = [...MEMBER_ACTORS, 'bystander'] as const;

    const grid: Record<string, string> = {};
    const mismatches: string[] = [];

    for (const editorsCanChangeRoles of SETTINGS) {
      await db.updateTable('shared_space').set({ editorsCanChangeRoles }).where('id', '=', spaceId).execute();

      for (const actor of ACTORS) {
        for (const op of OPS) {
          const key = `${actor}|editorsCanChangeRoles=${editorsCanChangeRoles}|${op}`;
          const fail = (why: string) => {
            mismatches.push(`${key}: ${why}`);
          };

          // Reset: every member on and unmuted (the actor muted for the unmute op), no preference rows.
          for (const user of everyone) {
            const start = startOf(actor, op, user as Actor);
            await db
              .updateTable('shared_space_member')
              .set({ notifyNewAssets: start.notifyNewAssets, notifyMutedUntil: start.notifyMutedUntil })
              .where('spaceId', '=', spaceId)
              .where('userId', '=', users[user].id)
              .execute();
          }
          await db.deleteFrom('notification_preference').execute();

          const auth = authOf(users[actor]);
          let actual: Outcome | string = 'ok';
          let visibility = '';
          try {
            switch (op) {
              case 'setOwnSpace(off,muted)': {
                await spaces.updateMemberPreferences(auth, spaceId, {
                  notifyNewAssets: false,
                  notifyMutedUntil: new Date(MUTED_UNTIL),
                });
                break;
              }
              case 'setOwnSpace(unmute)': {
                await spaces.updateMemberPreferences(auth, spaceId, { notifyMutedUntil: null });
                break;
              }
              case 'updateMember(other,+notify)': {
                // The DTO has no notify fields; a payload that carries them anyway must not reach the row.
                await spaces.updateMember(auth, spaceId, users.bystander.id, {
                  role: SharedSpaceRole.Viewer,
                  notifyNewAssets: false,
                  notifyMutedUntil: new Date(MUTED_UNTIL),
                } as any);
                break;
              }
              case 'getMembers': {
                const members = await spaces.getMembers(auth, spaceId);
                // Who carries notify fields: only the caller's own row.
                visibility = members
                  .filter((member) => member.notifyNewAssets !== undefined || member.notifyMutedUntil !== undefined)
                  .map((member) => (member.userId === users[actor].id ? 'self' : 'other'))
                  .join(',');
                if (visibility !== 'self') {
                  fail(`notify fields on rows: "${visibility}", expected "self"`);
                }
                break;
              }
              case 'getPreferences': {
                const { kinds } = await notifications.getPreferences(auth);
                if (kinds.find((k) => k.kind === 'memory')?.value !== 'weekly') {
                  fail('memory is not the default');
                }
                break;
              }
              case 'updatePreferences(memory=daily)': {
                await notifications.updatePreferences(auth, { values: { memory: 'daily' } });
                break;
              }
            }
          } catch (error) {
            actual = classify(error);
          }

          const expected = expectedOutcome(actor, editorsCanChangeRoles, op);
          if (actual !== expected) {
            fail(`outcome ${actual}, expected ${expected}`);
          }

          // The whole member table and preference table after the call.
          const rows = await db
            .selectFrom('shared_space_member')
            .select(['userId', 'role', 'notifyNewAssets', 'notifyMutedUntil'])
            .where('spaceId', '=', spaceId)
            .execute();
          if (rows.length !== everyone.length) {
            fail(`${rows.length} member rows, expected ${everyone.length}`);
          }
          for (const user of everyone) {
            const row = rows.find((r) => r.userId === users[user].id);
            const want = expectedAfter(actor, op, actual === 'ok' ? 'ok' : 'forbidden', user as Actor).notify;
            const got = row && {
              notifyNewAssets: row.notifyNewAssets,
              notifyMutedUntil: row.notifyMutedUntil ? new Date(row.notifyMutedUntil).toISOString() : null,
            };
            if (JSON.stringify(got) !== JSON.stringify(want)) {
              fail(`${user} row ${JSON.stringify(got)}, expected ${JSON.stringify(want)}`);
            }
            const role = user === 'bystander' ? SharedSpaceRole.Viewer : ROLE_OF[user as Actor];
            if (row?.role !== role) {
              fail(`${user} role ${row?.role}, expected ${role}`);
            }
          }

          const prefs = await db.selectFrom('notification_preference').select(['userId', 'kind', 'value']).execute();
          const wantMemory = expectedAfter(actor, op, actual === 'ok' ? 'ok' : 'forbidden', actor).memory;
          const wantPrefs = wantMemory ? [{ userId: users[actor].id, kind: 'memory', value: wantMemory }] : [];
          if (JSON.stringify(prefs) !== JSON.stringify(wantPrefs)) {
            fail(`preference rows ${JSON.stringify(prefs)}, expected ${JSON.stringify(wantPrefs)}`);
          }

          grid[key] = visibility ? `${actual}[${visibility}]` : actual;
        }
      }
    }

    expect(mismatches).toEqual([]);
    expect(Object.keys(grid)).toHaveLength(ACTORS.length * SETTINGS.length * OPS.length);

    const counts: Record<string, number> = {};
    for (const value of Object.values(grid)) {
      counts[value] = (counts[value] ?? 0) + 1;
    }
    const sorted = Object.fromEntries(Object.entries(grid).toSorted(([a], [b]) => a.localeCompare(b)));
    expect({ counts, grid: sorted }).toMatchSnapshot();
  });
});
