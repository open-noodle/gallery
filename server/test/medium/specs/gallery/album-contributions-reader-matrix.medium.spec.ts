/**
Who sees an album's contributors: READER × SERVER ADMIN matrix (CLAUDE.md rule 7).

`GET /albums/:id/contributions` (immich-34357) returns each contributor's user id and photo count behind
`Permission.AlbumRead`, which Gallery widens to members of a space the album is linked into. Those members do not see
the album's participants (security-8), and `GET /albums/:id` already keeps `contributorCounts` from them (L1), so the
new endpoint gives them an empty list. A reader with no access at all is refused.

Mutation-checked: without the `hasDirectAlbumReadAccess` condition in AlbumService.getContributions, every
"space ..." cell returns the counts.
*/
import { Kysely } from 'kysely';
import { AlbumUserRole } from 'src/enum.js';
import { SharedSpaceRole } from 'src/gallery/enum.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AlbumUserRepository } from 'src/repositories/album-user.repository.js';
import { AlbumRepository } from 'src/repositories/album.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { DB } from 'src/schema/index.js';
import { AlbumService } from 'src/services/album.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

type Answer = 'counts' | 'empty' | 'refused';

const EXPECTED = {
  'album owner': 'counts',
  'album editor': 'counts',
  'album viewer': 'counts',
  'album viewer and space viewer': 'counts',
  'space owner': 'empty',
  'space editor': 'empty',
  'space viewer': 'empty',
  'non-member': 'refused',
} as const satisfies Record<string, Answer>;

type Reader = keyof typeof EXPECTED;

let defaultDatabase: Kysely<DB>;

const setup = () => {
  const { sut, ctx } = newMediumService(AlbumService, {
    database: defaultDatabase,
    real: [AccessRepository, AlbumRepository, AlbumUserRepository, SharedSpaceRepository, UserRepository],
    mock: [ResourceRepository, LoggingRepository],
  });
  return { sut, ctx };
};

const buildWorld = async (ctx: ReturnType<typeof setup>['ctx']) => {
  const readers = {} as Record<Reader, { id: string }>;
  for (const reader of Object.keys(EXPECTED) as Reader[]) {
    const { user } = await ctx.newUser();
    readers[reader] = user;
  }

  const { space } = await ctx.newSharedSpace({ createdById: readers['space owner'].id });
  const members: [Reader, SharedSpaceRole][] = [
    ['space owner', SharedSpaceRole.Owner],
    ['space editor', SharedSpaceRole.Editor],
    ['space viewer', SharedSpaceRole.Viewer],
    ['album viewer and space viewer', SharedSpaceRole.Viewer],
  ];
  for (const [reader, role] of members) {
    await ctx.newSharedSpaceMember({ spaceId: space.id, userId: readers[reader].id, role });
  }

  const owner = readers['album owner'];
  const editor = readers['album editor'];
  const { asset: first } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: second } = await ctx.newAsset({ ownerId: owner.id });
  const { asset: third } = await ctx.newAsset({ ownerId: editor.id });
  const { result: album } = await ctx.newAlbum({ ownerId: owner.id }, [first.id, second.id, third.id]);
  await ctx.newAlbumUser({ albumId: album.id, userId: editor.id, role: AlbumUserRole.Editor });
  for (const reader of ['album viewer', 'album viewer and space viewer'] as const) {
    await ctx.newAlbumUser({ albumId: album.id, userId: readers[reader].id, role: AlbumUserRole.Viewer });
  }
  await ctx.get(SharedSpaceRepository).addAlbum({ spaceId: space.id, albumId: album.id, addedById: owner.id });

  return { album, readers, owner, editor };
};

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

describe('AlbumService.getContributions: reader matrix', () => {
  for (const isAdmin of [false, true]) {
    it(`answers every reader as the table says (${isAdmin ? 'server admin' : 'plain user'})`, async () => {
      const { sut, ctx } = setup();
      const { album, readers, owner, editor } = await buildWorld(ctx);
      const counts = [
        { userId: owner.id, assetCount: 2 },
        { userId: editor.id, assetCount: 1 },
      ];

      const grid: Record<string, Answer> = {};
      for (const reader of Object.keys(EXPECTED) as Reader[]) {
        const auth = factory.auth({ user: { id: readers[reader].id, isAdmin } });
        try {
          const result = await sut.getContributions(auth, album.id);
          if (result.length > 0) {
            expect(result).toEqual(counts);
          }
          grid[reader] = result.length > 0 ? 'counts' : 'empty';
        } catch (error) {
          expect(error).toMatchObject({ status: 400 });
          grid[reader] = 'refused';
        }
      }

      expect(grid).toEqual(EXPECTED);
      expect(grid).toMatchSnapshot();
    });
  }
});
