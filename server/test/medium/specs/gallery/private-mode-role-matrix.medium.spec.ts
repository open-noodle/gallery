/**
Private mode's endpoint gates, ACTOR × MODE × OPERATION (specs/2026-12-27-private-mode-design.md, "Truth table for the
endpoints"; CLAUDE.md rule 7). Every call goes through the real PrivateModeService on a real database.

World, seeded fresh for every cell: O owns three photos, `fresh` (not private), `earlier` (marked an hour ago) and
`just` (marked now), all in a Space and in O's album. The Space belongs to S, with O as editor and E and V as editor
and viewer; O's album is shared with A as editor and W as viewer; O shares their timeline with partner P; N is in
neither, and M is an admin who is in neither. Everyone has the PIN 123456. "Mode" is the actor's own private mode
setting. O acts from a locked session, an unlocked session and an API key; the others from a session that is unlocked
when their mode is on (locked for "unlock, right PIN", so that cell shows the row written); the link visitor from a
shared link of O's album, whose auth carries O as its user.

Expectations come from the table below, not from the service. After each call the database is compared with what the
table says the call does (`effect`); a refusal must leave it exactly as it was. The outcome grid is snapshotted.

Mutation-checked once: with the owner check in `setPrivate` removed, every other actor's mark and unmark cell turned
from refused to done; with the unlock check in `requireUnmarkAllowed` removed, O locked's "unmark earlier" turned too.
*/
import { Kysely } from 'kysely';
import { AlbumUserRole, SharedLinkType, SharedSpaceRole } from 'src/enum.js';
import { PrivateModeReleaseTarget } from 'src/gallery/dtos/private-mode.dto.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const PIN = '123456';

const OWNER_ACTORS = ['ownerLocked', 'ownerUnlocked', 'ownerApiKey'] as const;
const OTHER_ACTORS = [
  'partner',
  'spaceOwner',
  'spaceEditor',
  'spaceViewer',
  'albumEditor',
  'albumViewer',
  'nonMember',
  'adminNotMember',
] as const;
const ACTORS = [...OWNER_ACTORS, ...OTHER_ACTORS, 'sharedLink'] as const;
const OPERATIONS = [
  'mark',
  'unmarkEarlier',
  'unmarkJust',
  'unlockRightPin',
  'unlockWrongPin',
  'lock',
  'releaseAll',
  'turnOff',
] as const;
const MODES = ['on', 'off'] as const;

type Actor = (typeof ACTORS)[number];
type Operation = (typeof OPERATIONS)[number];
type Mode = (typeof MODES)[number];
type Photo = 'fresh' | 'earlier' | 'just';

// The truth table, one string per actor and mode, in OPERATIONS order: y = done, n = refused.
//                        mark unmarkEarlier unmarkJust unlockRight unlockWrong lock release turnOff
const TABLE: Record<Actor, Record<Mode, string>> = {
  ownerLocked: { on: 'ynyynynn', off: 'nnnnnyny' },
  ownerUnlocked: { on: 'yyyynyyn', off: 'nnnnnyny' },
  ownerApiKey: { on: 'ynnnnnnn', off: 'nnnnnnny' },
  partner: { on: 'nnnynyyy', off: 'nnnnnyny' },
  spaceOwner: { on: 'nnnynyyy', off: 'nnnnnyny' },
  spaceEditor: { on: 'nnnynyyy', off: 'nnnnnyny' },
  spaceViewer: { on: 'nnnynyyy', off: 'nnnnnyny' },
  albumEditor: { on: 'nnnynyyy', off: 'nnnnnyny' },
  albumViewer: { on: 'nnnynyyy', off: 'nnnnnyny' },
  nonMember: { on: 'nnnynyyy', off: 'nnnnnyny' },
  adminNotMember: { on: 'nnnynyyy', off: 'nnnnnyny' },
  sharedLink: { on: 'nnnnnnnn', off: 'nnnnnnnn' },
};

const allowed = (actor: Actor, mode: Mode, operation: Operation) =>
  TABLE[actor][mode][OPERATIONS.indexOf(operation)] === 'y';

const isOwner = (actor: Actor) => (OWNER_ACTORS as readonly string[]).includes(actor) || actor === 'sharedLink';

/** What the database holds that private mode writes. */
type State = { private: Photo[]; unlocked: string[]; enabled: string[] };

/** What a call the table allows does to the state: the meaning of each operation, written out. */
const without = <T>(list: T[], item: T) => list.filter((value) => value !== item);

const effect = (actor: Actor, operation: Operation, before: State): State => {
  switch (operation) {
    case 'mark': {
      return { ...before, private: [...new Set([...before.private, 'fresh' as Photo])].toSorted() };
    }
    case 'unmarkEarlier': {
      return { ...before, private: without(before.private, 'earlier') };
    }
    case 'unmarkJust': {
      return { ...before, private: without(before.private, 'just') };
    }
    case 'unlockRightPin': {
      return { ...before, unlocked: [...new Set([...before.unlocked, actor])].toSorted() };
    }
    case 'unlockWrongPin': {
      return before;
    }
    case 'lock': {
      return { ...before, unlocked: without(before.unlocked, actor) };
    }
    case 'releaseAll': {
      // The actor's own private photos become ordinary; nobody else's.
      return isOwner(actor) ? { ...before, private: [] } : before;
    }
    case 'turnOff': {
      // Turning it off from on also locks this session.
      const user = isOwner(actor) ? 'owner' : actor;
      const wasOn = before.enabled.includes(user);
      return {
        ...before,
        enabled: without(before.enabled, user),
        unlocked: wasOn ? without(before.unlocked, actor) : before.unlocked,
      };
    }
  }
};

const seed = async (actor: Actor, mode: Mode, operation: Operation) => {
  const { sut, ctx } = newMediumService(PrivateModeService, {
    database: defaultDatabase,
    real: [
      AlbumRepository,
      AssetRepository,
      ConfigRepository,
      CryptoRepository,
      PersonRepository,
      PrivateModeRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
  });
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();

  const pinCode = await ctx.get(CryptoRepository).hashBcrypt(PIN, 10);
  const users = {} as Record<string, string>;
  for (const name of ['owner', ...OTHER_ACTORS]) {
    const { user } = await ctx.newUser({ pinCode, isAdmin: name === 'adminNotMember' });
    users[name] = user.id;
  }
  const ownerId = users.owner;

  const photos = {} as Record<Photo, string>;
  for (const label of ['fresh', 'earlier', 'just'] as const) {
    const { asset } = await ctx.newAsset({ ownerId });
    photos[label] = asset.id;
  }
  await ctx.database
    .insertInto('asset_private')
    .values([{ assetId: photos.earlier, createdAt: new Date(Date.now() - 60 * 60 * 1000) }, { assetId: photos.just }])
    .execute();

  const { space } = await ctx.newSharedSpace({ createdById: users.spaceOwner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.spaceOwner, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: ownerId, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.spaceEditor, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: users.spaceViewer, role: SharedSpaceRole.Viewer });
  for (const assetId of Object.values(photos)) {
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId, addedById: ownerId });
  }
  const { album } = await ctx.newAlbum({ ownerId, albumName: 'O' }, Object.values(photos));
  await ctx.newAlbumUser({ albumId: album.id, userId: users.albumEditor, role: AlbumUserRole.Editor });
  await ctx.newAlbumUser({ albumId: album.id, userId: users.albumViewer, role: AlbumUserRole.Viewer });
  await ctx.newPartner({ sharedById: ownerId, sharedWithId: users.partner, inTimeline: true });

  // Each actor's private mode: the owner's for O's three ways in and the link, the actor's own otherwise.
  const actingUser = isOwner(actor) ? 'owner' : actor;
  for (const name of ['owner', ...OTHER_ACTORS]) {
    const enabled = name === actingUser ? mode === 'on' : name === 'owner';
    await ctx.database.insertInto('user_private_mode').values({ userId: users[name], enabled }).execute();
  }

  const sessions = {} as Record<string, string>;
  for (const name of ['ownerLocked', 'ownerUnlocked', ...OTHER_ACTORS]) {
    const { session } = await ctx.newSession({ userId: users[name.startsWith('owner') ? 'owner' : name] });
    sessions[name] = session.id;
  }
  const unlockedSessions = ['ownerUnlocked', ...(mode === 'on' && operation !== 'unlockRightPin' ? OTHER_ACTORS : [])];
  await ctx.database
    .insertInto('session_private_unlock')
    .values(unlockedSessions.map((name) => ({ sessionId: sessions[name], expiresAt: null })))
    .execute();

  const { sharedLink } = await ctx.newSharedLink({ userId: ownerId, type: SharedLinkType.Album, albumId: album.id });

  const auth =
    actor === 'ownerApiKey'
      ? factory.auth({ user: { id: ownerId }, apiKey: {} })
      : actor === 'sharedLink'
        ? factory.auth({ user: { id: ownerId }, sharedLink: { id: sharedLink.id } })
        : factory.auth({
            user: { id: users[isOwner(actor) ? 'owner' : actor] },
            session: { id: sessions[actor] },
          });

  const readState = async (): Promise<State> => {
    const labelOf = new Map(Object.entries(photos).map(([label, id]) => [id, label as Photo]));
    const nameOfSession = new Map(Object.entries(sessions).map(([name, id]) => [id, name]));
    const nameOfUser = new Map(Object.entries(users).map(([name, id]) => [id, name]));
    const marked = await ctx.database
      .selectFrom('asset_private')
      .select('assetId')
      .where('assetId', 'in', Object.values(photos))
      .execute();
    const unlocks = await ctx.database
      .selectFrom('session_private_unlock')
      .select('sessionId')
      .where('sessionId', 'in', Object.values(sessions))
      .execute();
    const modes = await ctx.database
      .selectFrom('user_private_mode')
      .select('userId')
      .where('userId', 'in', Object.values(users))
      .where('enabled', '=', true)
      .execute();
    return {
      private: marked.map(({ assetId }) => labelOf.get(assetId)!).toSorted(),
      unlocked: unlocks.map(({ sessionId }) => nameOfSession.get(sessionId)!).toSorted(),
      enabled: modes.map(({ userId }) => nameOfUser.get(userId)!).toSorted(),
    };
  };

  const run: Record<Operation, () => Promise<unknown>> = {
    mark: () => sut.setPrivate(auth, { ids: [photos.fresh], isPrivate: true }),
    unmarkEarlier: () => sut.setPrivate(auth, { ids: [photos.earlier], isPrivate: false }),
    unmarkJust: () => sut.setPrivate(auth, { ids: [photos.just], isPrivate: false }),
    unlockRightPin: () => sut.unlock(auth, { pinCode: PIN }),
    unlockWrongPin: () => sut.unlock(auth, { pinCode: '654321' }),
    lock: () => sut.lock(auth),
    releaseAll: () => sut.release(auth, { to: PrivateModeReleaseTarget.Ordinary }),
    turnOff: () => sut.update(auth, { enabled: false }),
  };

  return { run, readState };
};

const cells = ACTORS.flatMap((actor) =>
  MODES.flatMap((mode) => OPERATIONS.map((operation) => ({ actor, mode, operation }))),
);

const outcomes: Record<string, string> = {};

describe('private mode endpoint matrix', () => {
  it.each(cells)('$actor, mode $mode: $operation', async ({ actor, mode, operation }) => {
    const { run, readState } = await seed(actor, mode, operation);
    const before = await readState();

    let outcome = 'done';
    try {
      await run[operation]();
    } catch (error) {
      outcome = `refused: ${(error as Error).message}`;
    }
    outcomes[`${actor} | mode ${mode} | ${operation}`] = outcome;

    const expectAllowed = allowed(actor, mode, operation);
    expect(outcome === 'done', outcome).toBe(expectAllowed);
    expect(await readState()).toEqual(expectAllowed ? effect(actor, operation, before) : before);
  });

  it('matches the outcome grid', () => {
    expect(Object.keys(outcomes)).toHaveLength(cells.length);
    expect(outcomes).toMatchSnapshot();
  });
});
