/**
The tag explorer's photos for a value held by several users, and the caller's own tag ids
(specs/2026-12-12-tag-explorer-same-value-design.md, "Authorization" and "Testing"): ACTOR matrix (AGENTS.md rule 7).

Each actor gets its own world: P1, a photo of owner O in space S with O's tag `Wedding`; P2, a photo of an Editor E of S
in S with E's tag `Wedding`; P3, a photo of O outside any space with O's tag `Wedding`; P4, a photo of a user X outside
S with X's private tag `Wedding`. Per actor the test takes the ids of the value from the real `TagService.getAll` (what
the explorer receives), asks the real `TimelineService` once per id alone (`today`) and once per id with all ids in
`tagIds` (`new`, what the explorer sends), adds X's id to `tagIds` as a negative case, and checks which listed tags of the
value carry the actor as `ownerId`. Expectations are the design's table written out in TRUTH; the grid is compared with
toEqual (CI does not write new snapshots).

The web side of this design was mutation-checked in its unit tests (`tag-explorer.spec.ts` and the tags page spec):
with the edit gate always open 3 of 25 tests failed, with `tagIdsOfValue` returning only the first id 2 of 25 failed.
This matrix itself has not been mutation-checked.
*/
import { Kysely } from 'kysely';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { AlbumUserRole, AssetVisibility, SharedLinkType } from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedLinkRepository } from 'src/repositories/shared-link.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { TagRepository } from 'src/repositories/tag.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';
import { TagService } from 'src/services/tag.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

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

type Photo = 'P1' | 'P2' | 'P3' | 'P4';
type Outcome = {
  /** How many tags of the value the explorer receives; 0 means the value is not in the tree. */
  tagsOfValue: number;
  /** Photos of the value today, united over every listed tag alone; `n/a` without a tag of the value. */
  today: Photo[] | 'n/a';
  /** Photos with every listed id in `tagIds`, the same for each id as `tagId`. */
  new: Photo[] | 'n/a';
  /** `new` with X's private tag id added to `tagIds`. */
  withForeignId: Photo[] | 'n/a';
  /** Whether the listed tags of the value marked with the actor as `ownerId` are exactly the actor's own tag. */
  ownIds: 'own tag' | 'none';
};

const notInTree: Outcome = { tagsOfValue: 0, today: 'n/a', new: 'n/a', withForeignId: 'n/a', ownIds: 'none' };
const TRUTH: Record<Actor, Outcome> = {
  'asset owner': {
    tagsOfValue: 2,
    today: ['P1', 'P2', 'P3'],
    new: ['P1', 'P2', 'P3'],
    withForeignId: ['P1', 'P2', 'P3'],
    ownIds: 'own tag',
  },
  'space owner': {
    tagsOfValue: 2,
    today: ['P1', 'P2'],
    new: ['P1', 'P2'],
    withForeignId: ['P1', 'P2'],
    ownIds: 'none',
  },
  'space editor': {
    tagsOfValue: 2,
    today: ['P1', 'P2'],
    new: ['P1', 'P2'],
    withForeignId: ['P1', 'P2'],
    ownIds: 'own tag',
  },
  'space viewer': {
    tagsOfValue: 2,
    today: ['P1', 'P2'],
    new: ['P1', 'P2'],
    withForeignId: ['P1', 'P2'],
    ownIds: 'none',
  },
  partner: notInTree,
  'album editor': notInTree,
  'album viewer': notInTree,
  // The route guard refuses shared links on GET /tags (no `sharedLink: true`), so the session has no explorer.
  'shared link': notInTree,
  'non-member': notInTree,
  'admin non-member': notInTree,
};

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

const setup = () => {
  const { ctx } = newMediumService(BaseService, {
    database: defaultDatabase,
    real: [
      AccessRepository,
      AlbumRepository,
      AlbumUserRepository,
      AssetRepository,
      FaceIdentityRepository,
      PartnerRepository,
      SharedLinkRepository,
      SharedSpaceRepository,
      TagRepository,
      UserRepository,
    ],
    mock: [EventRepository, JobRepository, LoggingRepository, StorageRepository],
  });
  const { sut: timeline } = newMediumService(TimelineService, {
    database: defaultDatabase,
    real: [AssetRepository, AccessRepository, FaceIdentityRepository, PartnerRepository, SharedSpaceRepository],
    mock: [LoggingRepository],
  });
  return { ctx, timeline };
};

type World = Awaited<ReturnType<typeof buildWorld>>;

const authOf = (user: { id: string }) => factory.auth({ user: { id: user.id } });

const buildWorld = async (ctx: ReturnType<typeof setup>['ctx'], actorLabel: Actor) => {
  const { user: owner } = await ctx.newUser();
  const { user: host } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { user: stranger } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: host.id });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: host.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: owner.id, role: SharedSpaceRole.Editor });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });

  const photo = async (ownerId: string, inSpace: boolean) => {
    const { asset } = await ctx.newAsset({ ownerId, visibility: AssetVisibility.Timeline });
    await ctx.newExif({ assetId: asset.id, make: 'Canon' });
    if (inSpace) {
      await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: ownerId });
    }
    return asset.id;
  };
  const tagged = async (userId: string, assetIds: string[]) => {
    const { tag } = await ctx.newTag({ userId, value: 'Wedding' });
    await ctx.newTagAsset({ tagIds: [tag.id], assetIds });
    return tag.id;
  };

  const photos: Record<Photo, string> = {
    P1: await photo(owner.id, true),
    P2: await photo(editor.id, true),
    P3: await photo(owner.id, false),
    P4: await photo(stranger.id, false),
  };
  const ownerTag = await tagged(owner.id, [photos.P1, photos.P3]);
  const editorTag = await tagged(editor.id, [photos.P2]);
  const strangerTag = await tagged(stranger.id, [photos.P4]);

  const newAlbumMember = async (role: AlbumUserRole) => {
    const { user } = await ctx.newUser();
    const { album } = await ctx.newAlbum({ ownerId: owner.id, albumName: 'album' }, [photos.P1]);
    await ctx.newAlbumUser({ albumId: album.id, userId: user.id, role });
    return user;
  };

  let auth: AuthDto;
  let ownTag: string | undefined;
  switch (actorLabel) {
    case 'asset owner': {
      auth = authOf(owner);
      ownTag = ownerTag;
      break;
    }
    case 'space owner': {
      auth = authOf(host);
      break;
    }
    case 'space editor': {
      auth = authOf(editor);
      ownTag = editorTag;
      break;
    }
    case 'space viewer': {
      const { user } = await ctx.newUser();
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: user.id, role: SharedSpaceRole.Viewer });
      auth = authOf(user);
      break;
    }
    case 'partner': {
      const { user } = await ctx.newUser();
      await ctx.newPartner({ sharedById: owner.id, sharedWithId: user.id });
      auth = authOf(user);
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
      const { sharedLink } = await ctx.newSharedLink({
        userId: editor.id,
        type: SharedLinkType.Individual,
        assetIds: [photos.P1],
      });
      auth = factory.auth({ user: { id: editor.id }, sharedLink: { id: sharedLink.id, showExif: true } });
      break;
    }
    case 'non-member': {
      const { user } = await ctx.newUser();
      auth = authOf(user);
      break;
    }
    case 'admin non-member': {
      const { user } = await ctx.newUser({ isAdmin: true });
      auth = factory.auth({ user: { id: user.id, isAdmin: true } });
      break;
    }
  }

  return { auth, photos, strangerTag, ownTag };
};

const photoNames = (world: World, assetIds: Iterable<string>): Photo[] => {
  const byId = new Map(Object.entries(world.photos).map(([name, id]) => [id, name as Photo]));
  return [...new Set([...assetIds].map((id) => byId.get(id)).filter((name) => name !== undefined))].sort();
};

/** The explorer's timeline request: the page's options plus the tag fields, read bucket by bucket. */
const timelinePhotos = async (
  timeline: TimelineService,
  auth: AuthDto,
  tags: { tagId: string; tagIds?: string[] },
): Promise<Set<string>> => {
  const query = { ...tags, visibility: AssetVisibility.Timeline, withSharedSpaces: true };
  const ids = new Set<string>();
  for (const { timeBucket } of await timeline.getTimeBuckets(auth, { ...query })) {
    const bucket = JSON.parse(await timeline.getTimeBucket(auth, { ...query, timeBucket })) as { id: string[] };
    for (const id of bucket.id) {
      ids.add(id);
    }
  }
  return ids;
};

describe('tag explorer: one value, every visible tag, per actor', () => {
  const grid: Partial<Record<Actor, Outcome>> = {};

  it.each(ACTORS)(
    '%s',
    async (actorLabel) => {
      const { ctx, timeline } = setup();
      const world = await buildWorld(ctx, actorLabel);
      const { auth } = world;

      let outcome: Outcome;
      if (actorLabel === 'shared link') {
        outcome = notInTree;
      } else {
        const visible = await ctx.getService(TagService).getAll(auth);
        const ids = visible.filter((tag) => tag.value === 'Wedding').map((tag) => tag.id);
        const mine = visible
          .filter((tag) => tag.value === 'Wedding' && tag.ownerId === auth.user.id)
          .map((tag) => tag.id);
        const ownIds: Outcome['ownIds'] =
          world.ownTag && mine.length === 1 && mine[0] === world.ownTag ? 'own tag' : 'none';

        if (ids.length === 0) {
          outcome = { ...notInTree, ownIds };
        } else {
          const today = new Set<string>();
          for (const id of ids) {
            for (const assetId of await timelinePhotos(timeline, auth, { tagId: id })) {
              today.add(assetId);
            }
          }

          const answers: Photo[][] = [];
          for (const id of ids) {
            answers.push(photoNames(world, await timelinePhotos(timeline, auth, { tagId: id, tagIds: ids })));
          }
          // The node's id may be any id of the value; every one gives the same photos.
          for (const answer of answers) {
            expect(answer).toEqual(answers[0]);
          }

          const withForeignId = photoNames(
            world,
            await timelinePhotos(timeline, auth, { tagId: ids[0], tagIds: [...ids, world.strangerTag] }),
          );

          outcome = {
            tagsOfValue: ids.length,
            today: photoNames(world, today),
            new: answers[0],
            withForeignId,
            ownIds,
          };
        }
      }

      expect(outcome).toEqual(TRUTH[actorLabel]);
      grid[actorLabel] = outcome;
    },
    60_000,
  );

  it('outcome grid', () => {
    expect(grid).toEqual(TRUTH);
  });
});
