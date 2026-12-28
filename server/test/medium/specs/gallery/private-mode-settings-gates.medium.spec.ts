/**
Two gates on `PUT /private-mode` (`PrivateModeService.update`) that the role matrix does not vary
(specs/2026-12-27-private-mode-design.md, "Settings and API"):

| Request                                            | Answer       | Stored settings            |
| -------------------------------------------------- | ------------ | -------------------------- |
| turn on, the user has no PIN                       | refused      | unchanged (off)            |
| turn on, the user has a PIN (control)              | done         | on                         |
| "unlock for" past the admin's cap, while unlocked  | refused      | unchanged                  |
| "unlock for" "until I lock" under a cap            | refused      | unchanged                  |
| "unlock for" within the cap, while unlocked (ctrl) | done         | the new value              |
| turn off and "unlock for" past the cap, unlocked   | refused      | unchanged, still unlocked  |
| turn off and "unlock for" another value, unlocked  | done         | off, the new value, locked |
| turn off, with another session unlocked            | done         | off, every session locked  |

Each refusal is checked in the database afterwards: nothing is written, the unlock included.

Mutation-checked: with the PIN check taken out, the first row fails; with the cap check taken out, the two cap
rows fail; with the lock moved back before the checks, the two combined rows fail; with `lockAll` replaced by a lock
of the calling session only, the last row fails.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { SystemMetadataKey } from 'src/enum.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { CryptoRepository } from 'src/repositories/crypto.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { clearConfigCache } from 'src/utils/config.js';
import { unlockSessions } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = async ({ pin, cap }: { pin: boolean; cap: number | null }) => {
  const { sut, ctx } = newMediumService(PrivateModeService, {
    database: defaultDatabase,
    real: [ConfigRepository, CryptoRepository, PrivateModeRepository, SystemMetadataRepository, UserRepository],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
  });
  await ctx.get(SystemMetadataRepository).set(SystemMetadataKey.SystemConfig, {
    server: { privateModeMaxUnlockMinutes: cap },
  } as never);
  clearConfigCache();

  const pinCode = pin ? await ctx.get(CryptoRepository).hashBcrypt('123456', 10) : null;
  const { user } = await ctx.newUser({ pinCode });
  const { session } = await ctx.newSession({ userId: user.id });
  const auth = factory.auth({ user: { id: user.id }, session: { id: session.id } });
  const stored = () =>
    ctx.database
      .selectFrom('user_private_mode')
      .select(['enabled', 'unlockMinutes'])
      .where('userId', '=', user.id)
      .executeTakeFirst();
  const turnOnUnlocked = async () => {
    await ctx.database.insertInto('user_private_mode').values({ userId: user.id, enabled: true }).execute();
    await unlockSessions(ctx.database, session.id);
  };
  const unlockedSessions = async () => {
    const rows = await ctx.database
      .selectFrom('session_private_unlock')
      .innerJoin('session', 'session.id', 'session_private_unlock.sessionId')
      .select('session.id')
      .where('session.userId', '=', user.id)
      .execute();
    return rows.map(({ id }) => id);
  };
  return { sut, ctx, user, session, auth, stored, turnOnUnlocked, unlockedSessions };
};

describe('turning private mode on', () => {
  it('is refused without a PIN, and writes nothing', async () => {
    const { sut, auth, stored } = await setup({ pin: false, cap: null });

    await expect(sut.update(auth, { enabled: true })).rejects.toBeInstanceOf(BadRequestException);

    expect(await stored()).toBeUndefined();
  });

  it('works with a PIN', async () => {
    const { sut, auth, stored } = await setup({ pin: true, cap: null });

    await sut.update(auth, { enabled: true });

    expect(await stored()).toMatchObject({ enabled: true });
  });
});

describe("the admin's cap on unlock for", () => {
  it.each([
    ['past the cap', 30],
    ['"until I lock"', null],
  ])('%s is refused, and writes nothing', async (_label, unlockMinutes) => {
    const { sut, auth, stored, turnOnUnlocked } = await setup({ pin: true, cap: 15 });
    await turnOnUnlocked();
    const before = await stored();

    await expect(sut.update(auth, { unlockMinutes })).rejects.toThrow('at most 15 minutes');

    expect(await stored()).toEqual(before);
  });

  it('within the cap is saved', async () => {
    const { sut, auth, stored, turnOnUnlocked } = await setup({ pin: true, cap: 15 });
    await turnOnUnlocked();

    await sut.update(auth, { unlockMinutes: 15 });

    expect(await stored()).toMatchObject({ unlockMinutes: 15 });
  });
});

describe('turning private mode off', () => {
  it('with "unlock for" past the cap is refused, and keeps the session unlocked', async () => {
    const { sut, auth, session, stored, turnOnUnlocked, unlockedSessions } = await setup({ pin: true, cap: 15 });
    await turnOnUnlocked();
    const before = await stored();

    await expect(sut.update(auth, { enabled: false, unlockMinutes: 60 })).rejects.toThrow('at most 15 minutes');

    expect(await stored()).toEqual(before);
    expect(await unlockedSessions()).toEqual([session.id]);
  });

  it('with "unlock for" another value saves both, then locks', async () => {
    const { sut, auth, stored, turnOnUnlocked, unlockedSessions } = await setup({ pin: true, cap: null });
    await turnOnUnlocked();

    await sut.update(auth, { enabled: false, unlockMinutes: 60 });

    expect(await stored()).toEqual({ enabled: false, unlockMinutes: 60 });
    expect(await unlockedSessions()).toEqual([]);
  });

  it("locks every session of the user, and nobody else's", async () => {
    const { sut, ctx, user, auth, turnOnUnlocked, unlockedSessions } = await setup({ pin: true, cap: null });
    await turnOnUnlocked();
    const { session: other } = await ctx.newSession({ userId: user.id });
    const { user: stranger } = await ctx.newUser();
    const { session: strangers } = await ctx.newSession({ userId: stranger.id });
    await ctx.database
      .insertInto('session_private_unlock')
      .values([
        { sessionId: other.id, expiresAt: null },
        { sessionId: strangers.id, expiresAt: null },
      ])
      .execute();

    await sut.update(auth, { enabled: false });

    expect(await unlockedSessions()).toEqual([]);
    const kept = await ctx.database
      .selectFrom('session_private_unlock')
      .select('sessionId')
      .where('sessionId', '=', strangers.id)
      .execute();
    expect(kept).toHaveLength(1);
  });
});
