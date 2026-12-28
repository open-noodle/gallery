/**
What locks private mode again (specs/2026-12-27-private-mode-design.md, "Unlock"; docs/docs/features/private-mode.md:
"Signing out, changing your password and changing or resetting your PIN also lock it").

- Signing out deletes the session, and the unlock goes with it (the foreign key cascades).
- Changing the password signs out the user's other sessions (upstream, `SessionService.onAuthChangePassword`) and
  locks the session that changed it (`PrivateModeService.onAuthChangePassword`).
- Setting, changing or removing the PIN locks every session of the user (the `user_pin_code_private_lock` trigger).
- Lowering the admin's cap shortens the unlocks already granted to what the new cap allows, counted from when each
  began; one past that ends now (`PrivateModeService.onConfigUpdate`). Raising it changes none.

- A child session (`session.parentId`, e.g. casting) does not inherit its parent's unlock: the check reads the
  unlock of the session that asks, so a private photo stays hidden from it (it fails closed).
- Session cleanup and a user's hard deletion remove the unlock through the same cascade.

Each test has a control that must stay unlocked: another user's session, or a change that is not one of these.
Mutation-checked: with the unlock lookup (`privateUnlocked`, asset-private.ts) also accepting the parent session's
unlock, the child-session test fails.
*/
import { Reflector } from '@nestjs/core';
import { Kysely } from 'kysely';
import { defaults } from 'src/dtos/config.dto.js';
import { MetadataKey } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { notPrivateFor } from 'src/gallery/utils/asset-private.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { insertPrivate, unlockSessions } from 'test/gallery/private-mode.js';
import { mediumFactory, newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () =>
  newMediumService(PrivateModeService, {
    database: defaultDatabase,
    real: [CryptoRepository, PrivateModeRepository, SessionRepository, UserRepository],
    mock: [EventRepository, LoggingRepository, ResourceRepository],
  });

/** Two users; the first with two unlocked sessions, the second (the control) with one. */
const seed = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const pinCode = await ctx.get(CryptoRepository).hashBcrypt('123456', 10);
  const { user } = await ctx.newUser({ pinCode });
  const { user: other } = await ctx.newUser({ pinCode });
  const { session: current } = await ctx.newSession({ userId: user.id });
  const { session: second } = await ctx.newSession({ userId: user.id });
  const { session: control } = await ctx.newSession({ userId: other.id });
  await unlockSessions(ctx.database, current.id, second.id, control.id);
  return { user, other, current, second, control };
};

/** The unlocked sessions among the users' own (the database is shared with other tests). */
const unlockedSessions = async (ctx: ReturnType<typeof setup>['ctx'], userIds: string[]) => {
  const rows = await ctx.database
    .selectFrom('session_private_unlock')
    .innerJoin('session', 'session.id', 'session_private_unlock.sessionId')
    .select('sessionId')
    .where('session.userId', 'in', userIds)
    .execute();
  return new Set(rows.map(({ sessionId }) => sessionId));
};

describe('what locks private mode', () => {
  it('signing out locks that session only', async () => {
    const { ctx } = setup();
    const { user, other, current, second, control } = await seed(ctx);

    await ctx.get(SessionRepository).delete(current.id);

    expect(await unlockedSessions(ctx, [user.id, other.id])).toEqual(new Set([second.id, control.id]));
  });

  it('changing the password locks the session that changed it, and signs out the others', async () => {
    const { sut, ctx } = setup();
    const { user, other, current, control } = await seed(ctx);

    // What AuthService.changePassword's event runs: upstream's handler, then this one.
    await ctx.get(SessionRepository).invalidateAll({ userId: user.id, excludeId: current.id });
    await sut.onAuthChangePassword({ userId: user.id, currentSessionId: current.id });

    expect(await unlockedSessions(ctx, [user.id, other.id])).toEqual(new Set([control.id]));
    // The session that changed the password stays signed in, only locked.
    const sessions = await ctx.database.selectFrom('session').select('id').where('userId', '=', user.id).execute();
    expect(sessions.map(({ id }) => id)).toEqual([current.id]);
  });

  it('runs the password handler on the AuthChangePassword event', () => {
    const config = new Reflector().get(MetadataKey.EventConfig, PrivateModeService.prototype.onAuthChangePassword);
    expect(config).toEqual({ name: 'AuthChangePassword' });
  });

  it('a password change from a session that was not unlocked changes nothing', async () => {
    const { sut, ctx } = setup();
    const { user, other, current, second, control } = await seed(ctx);
    const { session: lockedSession } = await ctx.newSession({ userId: other.id });

    await sut.onAuthChangePassword({ userId: other.id, currentSessionId: lockedSession.id });
    await sut.onAuthChangePassword({ userId: user.id });

    expect(await unlockedSessions(ctx, [user.id, other.id])).toEqual(new Set([current.id, second.id, control.id]));
    expect(ctx.getMock(ResourceRepository).send).not.toHaveBeenCalled();
  });

  it.each([
    ['changing the PIN', 'new'],
    ['removing the PIN', null],
  ])('%s locks every session of the user', async (_, pin) => {
    const { ctx } = setup();
    const { user, other, control } = await seed(ctx);
    const pinCode = pin === null ? null : await ctx.get(CryptoRepository).hashBcrypt('654321', 10);

    await ctx.get(UserRepository).update(user.id, { pinCode });

    expect(await unlockedSessions(ctx, [user.id, other.id])).toEqual(new Set([control.id]));
  });

  it('another change to the user keeps the unlock', async () => {
    const { ctx } = setup();
    const { user, other, current, second, control } = await seed(ctx);

    await ctx.get(UserRepository).update(user.id, { name: 'renamed' });

    expect(await unlockedSessions(ctx, [user.id, other.id])).toEqual(new Set([current.id, second.id, control.id]));
  });
});

const withCap = (privateModeMaxUnlockMinutes: number | null) => ({
  ...defaults,
  server: { ...defaults.server, privateModeMaxUnlockMinutes },
});
const minutesAgo = (minutes: number) => new Date(Date.now() - minutes * 60_000);

/** One session per case, each unlocked `startedAgo` minutes ago until `expiresAt`. */
const unlocks = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user } = await ctx.newUser();
  const cases = {
    longAgoUntilLocked: { startedAgo: 30, expiresAt: null },
    justNowForAnHour: { startedAgo: 1, expiresAt: minutesAgo(-59) },
    shortAlready: { startedAgo: 1, expiresAt: minutesAgo(-4) },
  };
  const ids = {} as Record<keyof typeof cases, string>;
  for (const [name, { startedAgo, expiresAt }] of Object.entries(cases)) {
    const { session } = await ctx.newSession({ userId: user.id });
    await ctx.database
      .insertInto('session_private_unlock')
      .values({ sessionId: session.id, expiresAt, createdAt: minutesAgo(startedAgo) })
      .execute();
    ids[name as keyof typeof cases] = session.id;
  }
  /** Minutes left on each unlock (rounded, 0 once ended), `null` for "until locked". */
  const left = async () => {
    const rows = await ctx.database
      .selectFrom('session_private_unlock')
      .select(['sessionId', 'expiresAt'])
      .where('sessionId', 'in', Object.values(ids))
      .execute();
    const byId = new Map(rows.map(({ sessionId, expiresAt }) => [sessionId, expiresAt]));
    return Object.fromEntries(
      Object.entries(ids).map(([name, id]) => {
        const expiresAt = byId.get(id);
        return [
          name,
          expiresAt ? Math.max(0, Math.round((new Date(expiresAt).getTime() - Date.now()) / 60_000)) : null,
        ];
      }),
    );
  };
  return { left };
};

describe('lowering the admin cap', () => {
  it('shortens each unlock to what the new cap allows from its start, and ends one already past it', async () => {
    const { sut, ctx } = setup();
    const { left } = await unlocks(ctx);

    await sut.onConfigUpdate({ oldConfig: withCap(null), newConfig: withCap(15) });

    await expect(left()).resolves.toEqual({ longAgoUntilLocked: 0, justNowForAnHour: 14, shortAlready: 4 });
  });

  it('leaves them as they are when the cap is raised or removed', async () => {
    const { sut, ctx } = setup();
    const { left } = await unlocks(ctx);
    const before = await left();

    await sut.onConfigUpdate({ oldConfig: withCap(15), newConfig: withCap(60) });
    await sut.onConfigUpdate({ oldConfig: withCap(60), newConfig: withCap(null) });

    await expect(left()).resolves.toEqual(before);
    expect(before).toEqual({ longAgoUntilLocked: null, justNowForAnHour: 59, shortAlready: 4 });
  });
});

/** A private photo of `userId`, and whether the check lets `sessionId` see it. */
const privatePhoto = async (ctx: ReturnType<typeof setup>['ctx'], userId: string) => {
  const asset = mediumFactory.assetInsert({ ownerId: userId });
  await ctx.database.insertInto('asset').values(asset).execute();
  await insertPrivate(ctx.database, asset.id);
  return (sessionId: string) =>
    ctx.database
      .selectFrom('asset')
      .select('id')
      .where('id', '=', asset.id)
      .where((eb) => notPrivateFor(eb, { userId, sessionId }))
      .execute()
      .then((rows) => rows.length > 0);
};

describe('sessions that end or never had the unlock', () => {
  it("a child session (casting) does not inherit its parent's unlock", async () => {
    const { ctx } = setup();
    const { user, current } = await seed(ctx);
    const { session: child } = await ctx.newSession({ userId: user.id, parentId: current.id });
    const sees = await privatePhoto(ctx, user.id);

    expect(await sees(current.id)).toBe(true);
    expect(await sees(child.id)).toBe(false);
  });

  it('session cleanup removes the unlock of the sessions it ends', async () => {
    const { ctx } = setup();
    const { user, other, current, second, control } = await seed(ctx);
    await ctx.database
      .updateTable('session')
      // The other condition, an old updatedAt, is reset by the table's update trigger.
      .set({ expiresAt: new Date(Date.now() - 60_000) })
      .where('id', '=', current.id)
      .execute();

    await ctx.get(SessionRepository).cleanup();

    expect(await unlockedSessions(ctx, [user.id, other.id])).toEqual(new Set([second.id, control.id]));
  });

  it("deleting a user removes their unlocks, and no one else's", async () => {
    const { ctx } = setup();
    const { user, control } = await seed(ctx);

    await ctx.get(UserRepository).delete(user, true);

    const rows = await ctx.database
      .selectFrom('session_private_unlock')
      .select('sessionId')
      .where('sessionId', 'in', [control.id])
      .execute();
    expect(rows).toHaveLength(1);
    const gone = await ctx.database
      .selectFrom('session')
      .innerJoin('session_private_unlock', 'session_private_unlock.sessionId', 'session.id')
      .select('session.id')
      .where('session.userId', '=', user.id)
      .execute();
    expect(gone).toEqual([]);
  });
});
