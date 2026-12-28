/**
A tag change by someone other than the asset owner leaves the owner's metadata alone: ACTOR x OPERATION matrix
(specs/2026-12-11-tag-non-owner-owner-metadata-design.md, "Authorization"; AGENTS.md rule 7).

Every tag operation used to run the owner metadata update for every affected asset: the owner's tag values went into
`asset_exif.tags` with `tags` locked, and the sidecar job then wrote that list into an XMP sidecar next to the owner's
original. Since #1344 a tag owned by anyone else never reaches the owner's tag values, so for such a change the write
carried nothing new, but it still created or rewrote a file in the owner's library folder.

Each cell builds its own world (the photo of owner O in a space, with every kind of actor around it), runs the
operation with the actor's own tag (a link the actor could not create is seeded as an existing link), then reads O's
`asset_exif` row, runs the real sidecar job against a real file, checks whether a sidecar file appeared, runs the real
metadata extraction and checks whether the actor's tag link survived. Expectations are the design's truth table,
written out cell by cell in TRUTH; the grid is compared with toEqual (CI does not write new snapshots).

Mutation-checked once in CI with the ownership check in `TagService.updateTags` removed: the 27 non-owner cells that
reach O's photo and the grid failed, each finding `tags` locked, the sidecar job `success` and a sidecar file; O's
cells and the shared link cells stayed green.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { Stats, existsSync } from 'node:fs';
import { mkdtemp, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AlbumUserRole, SharedLinkType } from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { TagService } from 'src/services/tag.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB, newRandomImage } from 'test/utils.js';

const ACTORS = [
  'asset owner',
  'space owner',
  'space editor',
  'space viewer',
  'partner',
  'album editor',
  'album viewer',
  'shared link',
  'non-member',
  'admin non-member',
] as const;
type Actor = (typeof ACTORS)[number];

const OPERATIONS = ['tag', 'tag by id', 'untag', 'rename', 'delete'] as const;
type Operation = (typeof OPERATIONS)[number];

type Result = 'linked' | 'skipped' | 'no_permission' | 'removed' | 'renamed' | 'deleted' | 'rejected';

type Outcome = {
  /** What the operation answered. */
  result: Result;
  /** O's `asset_exif.tags` right after the operation, sorted. */
  exifTags: string[];
  /** O's `asset_exif.lockedProperties` right after the operation. */
  locked: string[];
  /** What the sidecar job answered. */
  sidecarJob: 'success' | 'skipped' | 'failed';
  /** Whether a sidecar file now sits next to O's original. */
  sidecarFile: boolean;
  /** Whether the actor's tag is still on the photo after the follow-up extraction; null once the tag is deleted. */
  actorLinkAfterExtraction: boolean | null;
};

const OWNER_TAG = 'Owner/Kept';
const RENAMED = 'Actor/renamed';

/** O's own operations: exactly as upstream. */
const ownerRow = (actorTag: string): Record<Operation, Outcome> => ({
  tag: {
    result: 'linked',
    exifTags: [actorTag, OWNER_TAG].toSorted(),
    locked: ['tags'],
    sidecarJob: 'success',
    sidecarFile: true,
    actorLinkAfterExtraction: true,
  },
  'tag by id': {
    result: 'linked',
    exifTags: [actorTag, OWNER_TAG].toSorted(),
    locked: ['tags'],
    sidecarJob: 'success',
    sidecarFile: true,
    actorLinkAfterExtraction: true,
  },
  untag: {
    result: 'removed',
    exifTags: [OWNER_TAG],
    locked: ['tags'],
    sidecarJob: 'success',
    sidecarFile: true,
    actorLinkAfterExtraction: false,
  },
  rename: {
    result: 'renamed',
    exifTags: [RENAMED, OWNER_TAG].toSorted(),
    locked: ['tags'],
    sidecarJob: 'success',
    sidecarFile: true,
    actorLinkAfterExtraction: true,
  },
  delete: {
    result: 'deleted',
    exifTags: [OWNER_TAG],
    locked: ['tags'],
    sidecarJob: 'success',
    sidecarFile: true,
    actorLinkAfterExtraction: null,
  },
});

/** Anyone else: O's metadata untouched, the sidecar job finds nothing locked, no file. */
const untouched = (result: Result, actorLinkAfterExtraction: boolean | null): Outcome => ({
  result,
  exifTags: [OWNER_TAG],
  locked: [],
  sidecarJob: 'skipped',
  sidecarFile: false,
  actorLinkAfterExtraction,
});

/** `PUT /tags/{id}/assets` needs AssetUpdate, which only the asset owner holds, so every other user gets no_permission. */
const otherRow = (tag: Result): Record<Operation, Outcome> => ({
  tag: untouched(tag, tag === 'linked'),
  'tag by id': untouched('no_permission', false),
  untag: untouched('removed', false),
  rename: untouched('renamed', true),
  delete: untouched('deleted', null),
});

const TRUTH: Record<Actor, Record<Operation, Outcome>> = {
  'asset owner': ownerRow('Actor/asset-owner'),
  'space owner': otherRow('linked'),
  'space editor': otherRow('linked'),
  'space viewer': otherRow('skipped'),
  partner: otherRow('skipped'),
  'album editor': otherRow('skipped'),
  'album viewer': otherRow('skipped'),
  'shared link': {
    tag: untouched('skipped', false),
    'tag by id': untouched('rejected', false),
    untag: untouched('rejected', true),
    rename: untouched('rejected', true),
    delete: untouched('rejected', true),
  },
  'non-member': otherRow('skipped'),
  'admin non-member': otherRow('skipped'),
};

let defaultDatabase: Kysely<DB>;
let imageDir: string;

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetJobRepository,
      AssetRepository,
      ConfigRepository,
      MetadataRepository,
      PartnerRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, ResourceRepository, StorageRepository],
  });
  ctx.getMock(EventRepository).emit.mockResolvedValue();
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  ctx.getMock(StorageRepository).stat.mockResolvedValue({
    size: 123_456,
    mtime: new Date(654_321),
    mtimeMs: 654_321,
    birthtimeMs: 654_322,
  } as Stats);
  return ctx;
};

type Ctx = ReturnType<typeof setup>;

const authOf = (user: { id: string }) => factory.auth({ user: { id: user.id } });

const buildWorld = async (ctx: Ctx, actorLabel: Actor) => {
  const { user: owner } = await ctx.newUser();
  const { user: host } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: host.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: host.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Editor });

  const originalPath = join(imageDir, `${owner.id}.png`);
  await writeFile(originalPath, newRandomImage());
  const { asset } = await ctx.newAsset({ ownerId: owner.id, originalPath });
  await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: owner.id });

  // O's own tag, already in O's metadata and not locked: the state after O's last sidecar write.
  const { tag: ownerTag } = await ctx.newTag({ userId: owner.id, value: OWNER_TAG });
  await ctx.newTagAsset({ tagIds: [ownerTag.id], assetIds: [asset.id] });
  await ctx.newExif({ assetId: asset.id, tags: [OWNER_TAG], lockedProperties: [] });

  const newMember = async (role: SharedSpaceRole) => {
    const { user } = await ctx.newUser();
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role });
    return user;
  };
  const newAlbumMember = async (role: AlbumUserRole) => {
    const { user } = await ctx.newUser();
    const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'album' }, [asset.id]);
    await ctx.newAlbumUser({ albumId: album.id, userId: user.id, role });
    return user;
  };

  let auth: AuthDto;
  switch (actorLabel) {
    case 'asset owner': {
      auth = factory.auth({ user: { id: owner.id } });
      break;
    }
    case 'space owner': {
      auth = factory.auth({ user: { id: host.id } });
      break;
    }
    case 'space editor': {
      auth = authOf(await newMember(SharedSpaceRole.Editor));
      break;
    }
    case 'space viewer': {
      auth = authOf(await newMember(SharedSpaceRole.Viewer));
      break;
    }
    case 'partner': {
      const { user } = await ctx.newUser();
      await ctx.newPartner({ sharedById: owner.id, sharedWithId: user.id });
      auth = factory.auth({ user: { id: user.id } });
      break;
    }
    case 'album editor': {
      auth = authOf(await newAlbumMember(AlbumUserRole.Editor));
      break;
    }
    case 'album viewer': {
      auth = authOf(await newAlbumMember(AlbumUserRole.Viewer));
      break;
    }
    case 'shared link': {
      // A link a space Editor made for the photo; the session acts as that Editor.
      const editor = await newMember(SharedSpaceRole.Editor);
      const { sharedLink } = await ctx.newSharedLink({
        userId: editor.id,
        type: SharedLinkType.Individual,
        assetIds: [asset.id],
      });
      auth = factory.auth({ user: { id: editor.id }, sharedLink: { id: sharedLink.id, showExif: true } });
      break;
    }
    case 'non-member': {
      const { user } = await ctx.newUser();
      auth = factory.auth({ user: { id: user.id } });
      break;
    }
    case 'admin non-member': {
      const { user } = await ctx.newUser({ isAdmin: true });
      auth = factory.auth({ user: { id: user.id, isAdmin: true } });
      break;
    }
  }

  return { asset, originalPath, auth };
};

const exifRow = async (ctx: Ctx, assetId: string) => {
  const row = await ctx.database
    .selectFrom('asset_exif')
    .select(['tags', 'lockedProperties'])
    .where('assetId', '=', assetId)
    .executeTakeFirstOrThrow();
  return { tags: (row.tags ?? []).toSorted(), locked: [...(row.lockedProperties ?? [])] };
};

const isLinked = async (ctx: Ctx, tagId: string, assetId: string) =>
  !!(await ctx.database
    .selectFrom('tag_asset')
    .select('tagId')
    .where('tagId', '=', tagId)
    .where('assetId', '=', assetId)
    .executeTakeFirst());

const tagExists = async (ctx: Ctx, tagId: string) =>
  !!(await ctx.database.selectFrom('tag').select('id').where('id', '=', tagId).executeTakeFirst());

/** Runs `operation`; a BadRequestException from an access check counts as `rejected`. */
const run = async (operation: () => Promise<Result>): Promise<Result> => {
  try {
    return await operation();
  } catch (error) {
    if (error instanceof BadRequestException) {
      return 'rejected';
    }
    throw error;
  }
};

const grid: Partial<Record<Actor, Partial<Record<Operation, Outcome>>>> = {};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
  imageDir = await mkdtemp(join(tmpdir(), 'tag-non-owner-metadata-'));
});

describe("a tag change on someone else's photo", () => {
  const cells = ACTORS.flatMap((actor) => OPERATIONS.map((operation) => [actor, operation] as const));

  it.each(cells)(
    '%s: %s',
    async (actorLabel, operation) => {
      const ctx = setup();
      const { asset, originalPath, auth } = await buildWorld(ctx, actorLabel);
      const tags = ctx.getService(TagService);
      const value = `Actor/${actorLabel.replaceAll(' ', '-')}`;
      const { tag: actorTag } = await ctx.newTag({ userId: auth.user.id, value });

      if ((['untag', 'rename', 'delete'] as Operation[]).includes(operation)) {
        // An existing link of the actor's own tag on O's photo, however it got there.
        await ctx.newTagAsset({ tagIds: [actorTag.id], assetIds: [asset.id] });
      }

      const result = await run(async () => {
        switch (operation) {
          case 'tag': {
            await tags.bulkTagAssets(auth, { tagIds: [actorTag.id], assetIds: [asset.id] });
            return (await isLinked(ctx, actorTag.id, asset.id)) ? 'linked' : 'skipped';
          }
          case 'tag by id': {
            const [response] = await tags.addAssets(auth, actorTag.id, { ids: [asset.id] });
            return response.success ? 'linked' : (response.error as Result);
          }
          case 'untag': {
            const [response] = await tags.removeAssets(auth, actorTag.id, { ids: [asset.id] });
            return response.success ? 'removed' : (response.error as Result);
          }
          case 'rename': {
            await tags.update(auth, actorTag.id, { name: 'renamed' });
            return 'renamed';
          }
          case 'delete': {
            await tags.remove(auth, actorTag.id);
            return 'deleted';
          }
        }
      });

      const { tags: exifTags, locked } = await exifRow(ctx, asset.id);

      const metadata = ctx.getService(MetadataService);
      const sidecarJob = (await metadata.handleSidecarWrite({ id: asset.id })) as Outcome['sidecarJob'];
      const sidecarFile = existsSync(`${originalPath}.xmp`);

      await metadata.handleMetadataExtraction({ id: asset.id });
      const actorLinkAfterExtraction = (await tagExists(ctx, actorTag.id))
        ? await isLinked(ctx, actorTag.id, asset.id)
        : null;

      const outcome: Outcome = { result, exifTags, locked, sidecarJob, sidecarFile, actorLinkAfterExtraction };
      expect(outcome).toEqual(TRUTH[actorLabel][operation]);
      grid[actorLabel] = { ...grid[actorLabel], [operation]: outcome };
    },
    60_000,
  );

  it('outcome grid', () => {
    expect(grid).toEqual(TRUTH);
  });
});
