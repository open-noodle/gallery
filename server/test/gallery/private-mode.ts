import { Kysely } from 'kysely';
import { DB } from 'src/schema/index.js';
import { MediumTestContext } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';

/** Marks the photos private with the row alone, skipping the rest of `PrivateModeRepository.markPrivate`. */
export const insertPrivate = (db: Kysely<DB>, ...assetIds: string[]) =>
  db
    .insertInto('asset_private')
    .values(assetIds.map((assetId) => ({ assetId })))
    .execute();

/** Unlocks the sessions until they are locked again (no expiry). */
export const unlockSessions = (db: Kysely<DB>, ...sessionIds: string[]) =>
  db
    .insertInto('session_private_unlock')
    .values(sessionIds.map((sessionId) => ({ sessionId, expiresAt: null })))
    .execute();

/** A new session of the user, unlocked when asked, as an auth. */
export const sessionAuth = async (ctx: MediumTestContext, userId: string, { unlocked = false } = {}) => {
  const { session } = await ctx.newSession({ userId });
  if (unlocked) {
    await unlockSessions(ctx.database, session.id);
  }
  return factory.auth({ user: { id: userId }, session: { id: session.id } });
};
