import { AuthDto } from 'src/dtos/auth.dto.js';
import { SearchSuggestionType } from 'src/dtos/search.dto.js';
import { AlbumUserRole, AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SearchService } from 'src/services/search.service.js';
import { TimelineService } from 'src/services/timeline.service.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

/**
Photos other members contribute to a space's album (`album_space_asset`) are part of the album for every live member of
that space, whatever their role, and for no one else. The album page shows them, so its filters must offer their values.
Each photo has its own camera make, so the makes name the photos a viewer's filters were built from.
*/
const OWN = 'Own';
const CONTRIBUTED = 'Contributed';
const ELSEWHERE = 'Elsewhere';

/** Who the viewer is, and the photos of the album they may see. `null`: no access to the album. */
const VIEWERS: Record<string, string[] | null> = {
  'space owner': [CONTRIBUTED, OWN],
  'space editor': [CONTRIBUTED, OWN],
  'space viewer': [CONTRIBUTED, OWN],
  'member who hid the space from their timeline': [CONTRIBUTED, OWN],
  'member who hid the album from their timeline': [CONTRIBUTED, OWN],
  'album share without the space': [OWN],
  'member of another space with the album': [ELSEWHERE, OWN],
  'member of both spaces': [CONTRIBUTED, ELSEWHERE, OWN],
  'member of a space without the album': null,
  'not a member': null,
  'server admin, not a member': null,
};

describe('album filters with photos contributed by other members', () => {
  let search: SearchService;
  let timeline: TimelineService;
  let albumId: string;
  const viewers: Record<string, AuthDto> = {};

  beforeAll(async () => {
    const database = await getKyselyDB();
    const { ctx, sut } = newMediumService(SearchService, {
      database,
      real: [AccessRepository, AssetRepository, FilterSuggestionRepository, PartnerRepository, SharedSpaceRepository],
      mock: [LoggingRepository],
    });
    search = sut;
    timeline = ctx.getService(TimelineService);

    const user = async (dto: object = {}) => {
      const { user } = await ctx.newUser(dto);
      return user;
    };
    const owner = await user();
    const contributor = await user();
    const add = async (ownerId: string, make: string, dto: object = {}) => {
      const { asset } = await ctx.newAsset({ ownerId, ...dto });
      await ctx.newExif({ assetId: asset.id, make, model: `${make} model` });
      return asset.id;
    };
    const join = (spaceId: string, userId: string, role: SharedSpaceRole, showInTimeline = true) =>
      ctx.newSharedSpaceMember({ spaceId, userId, role, showInTimeline });

    const { album } = await ctx.newAlbum({ ownerId: owner.id }, [await add(owner.id, OWN)]);
    albumId = album.id;
    const { album: otherAlbum } = await ctx.newAlbum({ ownerId: owner.id });
    const { space } = await ctx.newSharedSpace({ createdById: owner.id });
    const { space: elsewhere } = await ctx.newSharedSpace({ createdById: contributor.id });
    const { space: unrelated } = await ctx.newSharedSpace({ createdById: contributor.id });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId });
    await ctx.newSharedSpaceAlbum({ spaceId: space.id, albumId: otherAlbum.id });
    await ctx.newSharedSpaceAlbum({ spaceId: elsewhere.id, albumId });

    const contribute = async (make: string, dto: object = {}, to: { albumId?: string; spaceId?: string } = {}) => {
      const assetId = await add(contributor.id, make, dto);
      await ctx.newAlbumSpaceAsset({ albumId, spaceId: space.id, ...to, assetId });
      return assetId;
    };
    const contributed = await contribute(CONTRIBUTED);
    await contribute(ELSEWHERE, {}, { spaceId: elsewhere.id });
    // Never in anyone's answer.
    await contribute('Other album', {}, { albumId: otherAlbum.id });
    await contribute('Hidden', { visibility: AssetVisibility.Hidden });
    await contribute('Locked', { visibility: AssetVisibility.Locked });
    await contribute('Trashed', { deletedAt: new Date() });

    const { person } = await ctx.newPerson({ ownerId: contributor.id, name: 'Private name' });
    await ctx.newAssetFace({ assetId: contributed, personGroupId: person.personGroupId });

    const ids: Record<string, string> = { 'space owner': owner.id };
    for (const name of Object.keys(VIEWERS).slice(1)) {
      const { id } = await user(name.startsWith('server admin') ? { isAdmin: true } : {});
      ids[name] = id;
    }
    await join(space.id, owner.id, SharedSpaceRole.Owner);
    await join(space.id, ids['space editor'], SharedSpaceRole.Editor);
    await join(space.id, ids['space viewer'], SharedSpaceRole.Viewer);
    await join(space.id, ids['member who hid the space from their timeline'], SharedSpaceRole.Viewer, false);
    await join(space.id, ids['member who hid the album from their timeline'], SharedSpaceRole.Viewer);
    await ctx.newSharedSpaceAlbumHidden({
      spaceId: space.id,
      albumId,
      userId: ids['member who hid the album from their timeline'],
    });
    await ctx.newAlbumUser({ albumId, userId: ids['album share without the space'], role: AlbumUserRole.Viewer });
    await join(elsewhere.id, ids['member of another space with the album'], SharedSpaceRole.Viewer);
    await join(space.id, ids['member of both spaces'], SharedSpaceRole.Viewer);
    await join(elsewhere.id, ids['member of both spaces'], SharedSpaceRole.Viewer);
    await join(unrelated.id, ids['member of a space without the album'], SharedSpaceRole.Viewer);
    for (const [name, id] of Object.entries(ids)) {
      viewers[name] = factory.auth({ user: { id, isAdmin: name.startsWith('server admin') } });
    }
  });

  describe.each(Object.entries(VIEWERS))('%s', (name, makes) => {
    if (!makes) {
      it('has no access', async () => {
        const auth = viewers[name];
        await expect(search.getFilterSuggestions(auth, { albumId })).rejects.toThrow('album.read');
        await expect(
          search.getSearchSuggestions(auth, { albumId, type: SearchSuggestionType.CAMERA_MODEL }),
        ).rejects.toThrow('album.read');
      });
      return;
    }

    it('is offered the values of the photos the album shows', async () => {
      const auth = viewers[name];
      const panel = await search.getFilterSuggestions(auth, { albumId });
      const models = await search.getSearchSuggestions(auth, { albumId, type: SearchSuggestionType.CAMERA_MODEL });
      const buckets = await timeline.getTimeBuckets(auth, { albumId });

      expect(panel.cameraMakes).toEqual(makes);
      expect(panel).toMatchObject({ hasAssetsInAlbum: true, hasAssetsNotInAlbum: false });
      expect(models).toEqual(makes.map((make) => `${make} model`));
      expect(buckets.reduce((total, { count }) => total + count, 0)).toBe(makes.length);
    });

    it("is not offered the contributor's own name for a person", async () => {
      const { people } = await search.getFilterSuggestions(viewers[name], { albumId });

      expect(people.map((person) => person.name)).not.toContain('Private name');
    });
  });
});
