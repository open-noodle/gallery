/**
Releasing every private photo at once (specs/2026-12-27-private-mode-design.md, "Switching back"): the owner's "mark all
as not private" or "move all to the Locked Folder" before turning private mode off, and `immich-admin private-photos`,
which does it for every user before a downgrade or a switch back by hand.

- To the Locked Folder: each still becomes Locked and leaves every album, as Immich's own move does, and every
  individual shared link, which Immich's move leaves in place; a Live Photo's video half stays hidden; every flag is
  removed.
- Ordinary: the flags go, nothing else changes (visibility, albums).
- For one user, nobody else's photos change.
- The command lists without changing anything, refuses both answers at once, and releases with either.
- `scripts/revert-to-immich.sql` has its own copy of the move (section 0b): the script runs on a database with no
  Gallery server to call. Run on the same photos, it leaves the same visibility, album and link rows as the service.
  One difference is deliberate and pinned here: the script also drops an individual link it leaves empty, as its other
  link prune does; the service leaves the owner's link to them.

Mutation-checked: with the album strip taken out of the script's move, the comparison fails; with the empty-link drop
taken out, the dropped link stays; with the link strip taken out of the service's release, the link comparison fails.
*/
import { Kysely, sql } from 'kysely';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { AssetVisibility, SharedLinkType } from 'src/enum.js';
import { PrivatePhotosCommand } from 'src/gallery/commands/private-photos.command.js';
import { PrivateModeReleaseTarget } from 'src/gallery/dtos/private-mode.dto.js';
import { PrivateModeRepository } from 'src/gallery/repositories/private-mode.repository.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () => {
  const { sut, ctx } = newMediumService(PrivateModeService, {
    database: defaultDatabase,
    real: [AlbumRepository, AssetRepository, PrivateModeRepository, SharedSpaceRepository, UserRepository],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository],
  });
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  return { sut, ctx };
};

/**
O: `inAlbum` (private, in O's album), `archived` (private, archived), `still` + `videoHalf` (a private Live Photo), and
`ordinary` (in the album, not private: the control). U: `othersPrivate`.
*/
const seed = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const { user: owner } = await ctx.newUser();
  const { user: other } = await ctx.newUser();
  const { asset: inAlbum } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: archived } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Archive });
  const { asset: videoHalf } = await ctx.newAsset({ ownerId: owner.id, visibility: AssetVisibility.Hidden });
  const { asset: still } = await ctx.newAsset({ ownerId: owner.id, livePhotoVideoId: videoHalf.id });
  const { asset: ordinary } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: othersPrivate } = await ctx.newAsset({ ownerId: other.id });
  const { album } = await ctx.newAlbum({ ownerId: owner.id }, [inAlbum.id, ordinary.id]);
  await ctx.database
    .insertInto('asset_private')
    .values([inAlbum, archived, still, videoHalf, othersPrivate].map(({ id }) => ({ assetId: id })))
    .onConflict((oc) => oc.doNothing())
    .execute();
  const ids = { inAlbum, archived, still, videoHalf, ordinary, othersPrivate };
  return { owner, other, album, ids: Object.fromEntries(Object.entries(ids).map(([k, v]) => [k, v.id])) };
};

type Seeded = Awaited<ReturnType<typeof seed>>;

/** Per photo label: its visibility, whether it is private, whether it is in the album. */
const state = async (ctx: ReturnType<typeof setup>['ctx'], { album, ids }: Seeded) => {
  const assetIds = Object.values(ids);
  const assets = await ctx.database
    .selectFrom('asset')
    .select(['id', 'visibility'])
    .where('id', 'in', assetIds)
    .execute();
  const flags = await ctx.database
    .selectFrom('asset_private')
    .select('assetId')
    .where('assetId', 'in', assetIds)
    .execute();
  const links = await ctx.database
    .selectFrom('album_asset')
    .select('assetId')
    .where('albumId', '=', album.id)
    .execute();
  const label = (id: string) => Object.entries(ids).find(([, value]) => value === id)![0];
  return Object.fromEntries(
    assets
      .map(({ id, visibility }) => [
        label(id),
        `${visibility}${flags.some((f) => f.assetId === id) ? ' private' : ''}${links.some((l) => l.assetId === id) ? ' in-album' : ''}`,
      ])
      .toSorted(([a], [b]) => a.localeCompare(b)),
  );
};

describe('releasing every private photo', () => {
  it('to the Locked Folder, for every user', async () => {
    const { sut, ctx } = setup();
    // Every user's: start from no private photo, whichever test ran before.
    await ctx.database.deleteFrom('asset_private').execute();
    const seeded = await seed(ctx);

    const { released } = await sut.releasePrivatePhotos(undefined, PrivateModeReleaseTarget.Locked);

    expect(released).toBe(4); // inAlbum, archived, still, othersPrivate; the video half is not a photo of its own
    expect(await state(ctx, seeded)).toEqual({
      archived: 'locked',
      inAlbum: 'locked',
      ordinary: 'timeline in-album',
      othersPrivate: 'locked',
      still: 'locked',
      videoHalf: 'hidden',
    });
  });

  it('to the Locked Folder, for one user only', async () => {
    const { sut, ctx } = setup();
    const seeded = await seed(ctx);

    const { released } = await sut.releasePrivatePhotos(seeded.owner.id, PrivateModeReleaseTarget.Locked);

    expect(released).toBe(3);
    expect(await state(ctx, seeded)).toEqual({
      archived: 'locked',
      inAlbum: 'locked',
      ordinary: 'timeline in-album',
      othersPrivate: 'timeline private',
      still: 'locked',
      videoHalf: 'hidden',
    });
  });

  it('as ordinary photos', async () => {
    const { sut, ctx } = setup();
    const seeded = await seed(ctx);

    await sut.releasePrivatePhotos(undefined, PrivateModeReleaseTarget.Ordinary);

    expect(await state(ctx, seeded)).toEqual({
      archived: 'archive',
      inAlbum: 'timeline in-album',
      ordinary: 'timeline in-album',
      othersPrivate: 'timeline',
      still: 'timeline',
      videoHalf: 'hidden',
    });
  });
});

/** Runs the command and collects what it prints, restoring the console and the exit code. */
const run = async (command: PrivatePhotosCommand, options: { toLocked?: boolean; makeOrdinary?: boolean }) => {
  const log = vi.spyOn(console, 'log').mockImplementation(() => {});
  const error = vi.spyOn(console, 'error').mockImplementation(() => {});
  const exitCode = process.exitCode;
  try {
    await command.run([], options);
    return {
      out: log.mock.calls.flat().join('\n'),
      err: error.mock.calls.flat().join('\n'),
      exitCode: process.exitCode,
    };
  } finally {
    process.exitCode = exitCode;
    log.mockRestore();
    error.mockRestore();
  }
};

describe('immich-admin private-photos', () => {
  it('lists who has private photos and changes nothing', async () => {
    const { sut, ctx } = setup();
    const seeded = await seed(ctx);
    const before = await state(ctx, seeded);

    const { out } = await run(new PrivatePhotosCommand(sut), {});

    // Photos, not files: the Live Photo's video half follows its still and is not counted.
    expect(out.split('\n')).toContain(`  ${seeded.owner.id}: 3`);
    expect(out.split('\n')).toContain(`  ${seeded.other.id}: 1`);
    expect(await state(ctx, seeded)).toEqual(before);
  });

  it('refuses both answers at once and changes nothing', async () => {
    const { sut, ctx } = setup();
    const seeded = await seed(ctx);
    const before = await state(ctx, seeded);

    const { err, exitCode } = await run(new PrivatePhotosCommand(sut), { toLocked: true, makeOrdinary: true });

    expect(exitCode).toBe(1);
    expect(err).toContain('Choose one');
    expect(await state(ctx, seeded)).toEqual(before);
  });

  it('moves them all to the Locked Folder with --to-locked', async () => {
    const { sut, ctx } = setup();
    const seeded = await seed(ctx);

    const { out } = await run(new PrivatePhotosCommand(sut), { toLocked: true });

    expect(out).toMatch(/private photos moved to their owners' Locked Folders/);
    const after = await state(ctx, seeded);
    expect(after.inAlbum).toBe('locked');
    expect(after.othersPrivate).toBe('locked');
  });

  it('makes them all ordinary photos with --make-ordinary', async () => {
    const { sut, ctx } = setup();
    const seeded = await seed(ctx);

    const { out } = await run(new PrivatePhotosCommand(sut), { makeOrdinary: true });

    expect(out).toMatch(/photos are no longer private/);
    const after = await state(ctx, seeded);
    expect(after).toMatchObject({ inAlbum: 'timeline in-album', archived: 'archive', othersPrivate: 'timeline' });
  });
});

/** The revert script's move (section 0b), the `DO` block that moves private photos, run on its own. */
const runScriptMove = async (db: Kysely<DB>) => {
  const script = readFileSync(join(process.cwd(), '../scripts/revert-to-immich.sql'), 'utf8');
  const start = script.indexOf('CREATE TEMP TABLE conv_private');
  const begin = script.lastIndexOf('DO $$', start);
  const end = script.indexOf('END $$;', start);
  if (start === -1 || begin === -1 || end === -1) {
    throw new Error("the private photos' move not found in the revert script");
  }
  await sql.raw(script.slice(begin, end + 'END $$;'.length)).execute(db);
};

/**
The seed with an individual shared link holding `inAlbum` and `ordinary`, the labels on that link, and whether a second
link, holding only `still`, is still there.
*/
const seedWithLinks = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const seeded = await seed(ctx);
  const { sharedLink } = await ctx.newSharedLink({
    userId: seeded.owner.id,
    type: SharedLinkType.Individual,
    assetIds: [seeded.ids.inAlbum, seeded.ids.ordinary],
  });
  const { sharedLink: privateOnly } = await ctx.newSharedLink({
    userId: seeded.owner.id,
    type: SharedLinkType.Individual,
    assetIds: [seeded.ids.still],
  });
  const onLink = async () => {
    const rows = await ctx.database
      .selectFrom('shared_link_asset')
      .select('assetId')
      .where('sharedLinkId', '=', sharedLink.id)
      .execute();
    return rows.map(({ assetId }) => Object.entries(seeded.ids).find(([, id]) => id === assetId)![0]).toSorted();
  };
  const privateOnlyKept = async () =>
    !!(await ctx.database.selectFrom('shared_link').select('id').where('id', '=', privateOnly.id).executeTakeFirst());
  return { seeded, onLink, privateOnlyKept };
};

describe("the switch script's own move", () => {
  it('ends where the service does, links included, and also drops a link it leaves empty', async () => {
    const { sut, ctx } = setup();
    const byService = await seedWithLinks(ctx);
    await sut.releasePrivatePhotos(undefined, PrivateModeReleaseTarget.Locked);
    const serviceState = await state(ctx, byService.seeded);

    const byScript = await seedWithLinks(ctx);
    await runScriptMove(ctx.database);
    // The script drops the flags later, with the table; compare everything else.
    const scriptState = Object.fromEntries(
      Object.entries(await state(ctx, byScript.seeded)).map(([label, value]) => [
        label,
        String(value).replace(' private', ''),
      ]),
    );

    expect(scriptState).toEqual(serviceState);
    expect(serviceState).toMatchObject({ inAlbum: 'locked', ordinary: 'timeline in-album', videoHalf: 'hidden' });
    expect(await byService.onLink()).toEqual(['ordinary']);
    expect(await byScript.onLink()).toEqual(['ordinary']);
    expect(await byService.privateOnlyKept()).toBe(true);
    expect(await byScript.privateOnlyKept()).toBe(false);
  });
});
