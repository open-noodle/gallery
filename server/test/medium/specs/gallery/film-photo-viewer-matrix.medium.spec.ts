import { Kysely } from 'kysely';
import { StorageCore } from 'src/cores/storage.core.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { AlbumUserRole, AssetType, AssetVisibility, FilmShape, FilmStatus, SharedSpaceRole } from 'src/enum.js';
import { FilmRepository } from 'src/gallery/repositories/film.repository.js';
import { FilmService } from 'src/gallery/services/film.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { StorageRepository } from 'src/repositories/storage.repository.js';
import { DB } from 'src/schema/index.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

/**
`POST /films` copies photos into a new video of the caller's, so one photo too many is a leak that lasts. Written out, not
derived from the code: who may put each of the photographer's photos into a film. Everyone else gets an error, and
nothing is left behind.
*/
const PHOTOGRAPHER = 'photographer';
const MEMBERS = ['space owner', 'space editor', 'space viewer', 'member who hid the space from their timeline'];
const PHOTOS: Record<string, string[]> = {
  Private: [PHOTOGRAPHER, 'partner'],
  'In the space': [PHOTOGRAPHER, 'partner', ...MEMBERS],
  'In the album': [PHOTOGRAPHER, 'partner', 'album viewer', 'album editor'],
  Archived: [PHOTOGRAPHER],
  Locked: [],
  'A video in the space': [PHOTOGRAPHER, 'partner', ...MEMBERS],
  'A locked video': [],
};
const VIEWERS = [
  PHOTOGRAPHER,
  'photographer, with the PIN entered',
  'partner',
  ...MEMBERS,
  'album viewer',
  'album editor',
  'member of another space',
  'not a member',
  'server admin, not a member',
];
/** The PIN opens the locked folder. A film would carry its photos out of it. */
const isAllowed = (viewer: string, photo: string) =>
  PHOTOS[photo].includes(viewer === 'photographer, with the PIN entered' ? PHOTOGRAPHER : viewer);

const mocksOf = (ctx: MediumTestContext) => ({
  jobs: ctx.getMock(JobRepository),
  storage: ctx.getMock(StorageRepository),
});

describe('photos for a film', () => {
  let database: Kysely<DB>;
  let sut: FilmService;
  let jobs: ReturnType<typeof mocksOf>['jobs'];
  let storage: ReturnType<typeof mocksOf>['storage'];
  const viewers: Record<string, AuthDto> = {};
  const photos: Record<string, string> = {};
  const own: Record<string, string[]> = {};
  const id = (name: string) => viewers[name].user.id;
  const filmsOf = (viewer: string) =>
    database.selectFrom('film').selectAll().where('ownerId', '=', id(viewer)).execute();

  beforeAll(async () => {
    StorageCore.setMediaLocation('/data');
    database = await getKyselyDB();
    const medium = newMediumService(FilmService, {
      database,
      real: [AccessRepository, AssetRepository, FilmRepository],
      mock: [JobRepository, LoggingRepository, StorageRepository],
    });
    const { ctx } = medium;
    sut = medium.sut;
    ({ jobs, storage } = mocksOf(ctx));
    jobs.queue.mockResolvedValue(void 0);
    storage.mkdirSync.mockReturnValue(void 0);
    storage.unlinkDir.mockResolvedValue(void 0);
    storage.createFile.mockResolvedValue(void 0);

    for (const name of VIEWERS) {
      if (name === 'photographer, with the PIN entered') {
        const { user } = viewers[PHOTOGRAPHER];
        viewers[name] = factory.auth({ user, session: { hasElevatedPermission: true } });
        own[name] = own[PHOTOGRAPHER];
        continue;
      }
      const { user } = await ctx.newUser({ isAdmin: name.startsWith('server admin') });
      viewers[name] = factory.auth({ user: { id: user.id, isAdmin: user.isAdmin } });
      const assets = await Promise.all([1, 2].map(() => ctx.newAsset({ ownerId: user.id })));
      own[name] = assets.map(({ asset }) => asset.id);
    }
    const { space } = await ctx.newSharedSpace({ createdById: id('space owner') });
    const { space: other } = await ctx.newSharedSpace({ createdById: id('member of another space') });
    const roles: Record<string, SharedSpaceRole> = {
      'space owner': SharedSpaceRole.Owner,
      'space editor': SharedSpaceRole.Editor,
      'space viewer': SharedSpaceRole.Viewer,
      'member who hid the space from their timeline': SharedSpaceRole.Viewer,
    };
    for (const [name, role] of Object.entries(roles)) {
      const showInTimeline = !name.includes('hid');
      await ctx.newSharedSpaceMember({ spaceId: space.id, userId: id(name), role, showInTimeline });
    }
    await ctx.newSharedSpaceMember({
      spaceId: other.id,
      userId: id('member of another space'),
      role: SharedSpaceRole.Owner,
    });
    await ctx.newPartner({ sharedById: id(PHOTOGRAPHER), sharedWithId: id('partner') });

    const add = async (label: string, values: object = {}) => {
      const { asset } = await ctx.newAsset({ ownerId: id(PHOTOGRAPHER), ...values });
      photos[label] = asset.id;
      return asset.id;
    };
    await add('Private');
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: await add('In the space') });
    const { album } = await ctx.newAlbum({ ownerId: id(PHOTOGRAPHER) }, [await add('In the album')]);
    await ctx.newAlbumUser({ albumId: album.id, userId: id('album viewer'), role: AlbumUserRole.Viewer });
    await ctx.newAlbumUser({ albumId: album.id, userId: id('album editor'), role: AlbumUserRole.Editor });
    await add('Archived', { visibility: AssetVisibility.Archive });
    await add('Locked', { visibility: AssetVisibility.Locked });
    await ctx.newSharedSpaceAsset({
      spaceId: space.id,
      assetId: await add('A video in the space', { type: AssetType.Video }),
    });
    await add('A locked video', { type: AssetType.Video, visibility: AssetVisibility.Locked });
  });

  beforeEach(async () => {
    await database.deleteFrom('film').execute();
    jobs.queue.mockClear();
    storage.createFile.mockClear();
  });

  it.each(VIEWERS.flatMap((viewer) => Object.keys(PHOTOS).map((photo) => ({ viewer, photo }))))(
    '$viewer: $photo',
    async ({ viewer, photo }) => {
      const assetIds = [...own[viewer], photos[photo]];
      const request = sut.create(
        viewers[viewer],
        { assetIds, shape: FilmShape.Landscape, hold: 3, title: 'Oslo' },
        { music: [{ buffer: Buffer.from('song') }] },
      );

      if (isAllowed(viewer, photo)) {
        await expect(request).resolves.toMatchObject({ status: FilmStatus.Making, assetId: null });
        await expect(filmsOf(viewer)).resolves.toHaveLength(1);
        expect(jobs.queue).toHaveBeenCalledExactlyOnceWith(
          expect.objectContaining({ data: expect.objectContaining({ assetIds }) }),
        );
      } else {
        await expect(request).rejects.toThrow();
        await expect(filmsOf(viewer)).resolves.toEqual([]);
        expect(jobs.queue).not.toHaveBeenCalled();
        expect(storage.createFile).not.toHaveBeenCalled();
      }
    },
  );

  it('shows everyone their own films only', async () => {
    const assetIds = [...own['space owner'], photos['In the space']];
    await sut.create(viewers['space owner'], { assetIds, shape: FilmShape.Square, hold: 2, title: 'Mine' }, {});

    for (const viewer of VIEWERS) {
      const films = await sut.getAll(viewers[viewer]);
      const titles = films.map(({ title }) => title);
      expect({ viewer, titles }).toEqual({ viewer, titles: viewer === 'space owner' ? ['Mine'] : [] });
    }
  });
});
