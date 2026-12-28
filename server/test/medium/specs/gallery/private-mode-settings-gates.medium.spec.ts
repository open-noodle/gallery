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

Each refusal is checked in the database afterwards: nothing is written.

Mutation-checked: with the PIN check taken out, the first row fails; with the cap check taken out, the two cap
rows fail.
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
    await ctx.database
      .insertInto('session_private_unlock')
      .values({ sessionId: session.id, expiresAt: null })
      .execute();
  };
  return { sut, auth, stored, turnOnUnlocked };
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
