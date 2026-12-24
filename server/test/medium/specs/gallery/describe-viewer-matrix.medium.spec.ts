import { AuthDto } from 'src/dtos/auth.dto.js';
import { AssetVisibility, SharedSpaceRole } from 'src/enum.js';
import { DescribePartKind } from 'src/gallery/dtos/describe.dto.js';
import { FilterSuggestionRepository } from 'src/gallery/repositories/filter-suggestion.repository.js';
import { DescribeService } from 'src/gallery/services/describe.service.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import { PartnerRepository } from 'src/repositories/partner.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SearchRepository } from 'src/repositories/search.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { newMediumService } from 'test/medium.factory.js';
import { factory, newEmbedding } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

/**
`POST /search/describe` chooses photos for a sentence and says what it understood. Both could give away what the viewer may
not see: a photo, or that somebody has photos of a place at all. Written out, not derived from the code: whose photos of
Iceland each viewer gets for "Iceland in June 2024". `null`: Iceland is not even known as a place.
*/
const PHOTOGRAPHER = ['In the space', 'Private'];
const SPACE = ['In the space'];
const VIEWERS: Record<string, string[] | null> = {
  photographer: PHOTOGRAPHER,
  'space owner': SPACE,
  'space editor': SPACE,
  'space viewer': SPACE,
  'member who hid the space from their timeline': null,
  'member of another space': null,
  'not a member': null,
  'server admin, not a member': null,
};

describe('describing photos', () => {
  let sut: DescribeService;
  const viewers: Record<string, AuthDto> = {};
  const labels = new Map<string, string>();
  const id = (name: string) => viewers[name].user.id;

  beforeAll(async () => {
    const database = await getKyselyDB();
    const medium = newMediumService(DescribeService, {
      database,
      real: [
        AccessRepository,
        AssetRepository,
        ConfigRepository,
        DatabaseRepository,
        FaceIdentityRepository,
        FilterSuggestionRepository,
        PartnerRepository,
        PersonRepository,
        SearchRepository,
        SharedSpaceRepository,
      ],
      mock: [LoggingRepository, MachineLearningRepository, SystemMetadataRepository],
    });
    const { ctx } = medium;
    sut = medium.sut;
    ctx.getMock(SystemMetadataRepository).get.mockResolvedValue(null);
    ctx.getMock(MachineLearningRepository).encodeText.mockResolvedValue(newEmbedding());

    for (const name of Object.keys(VIEWERS)) {
      const { user } = await ctx.newUser({ isAdmin: name.startsWith('server admin') });
      viewers[name] = factory.auth({ user: { id: user.id, isAdmin: user.isAdmin } });
    }
    const { space } = await ctx.newSharedSpace({ createdById: id('space owner') });
    const { space: other } = await ctx.newSharedSpace({ createdById: id('member of another space') });
    const join = (spaceId: string, name: string, role: SharedSpaceRole, showInTimeline = true) =>
      ctx.newSharedSpaceMember({ spaceId, userId: id(name), role, showInTimeline });
    await join(space.id, 'space owner', SharedSpaceRole.Owner);
    await join(space.id, 'space editor', SharedSpaceRole.Editor);
    await join(space.id, 'space viewer', SharedSpaceRole.Viewer);
    await join(space.id, 'member who hid the space from their timeline', SharedSpaceRole.Editor, false);
    await join(other.id, 'member of another space', SharedSpaceRole.Owner);

    const add = async (label: string, isInSpace: boolean, dto: object = {}, exif: object = {}) => {
      const taken = new Date('2024-06-15T12:00:00.000Z');
      const { asset } = await ctx.newAsset({
        ownerId: id('photographer'),
        fileCreatedAt: taken,
        localDateTime: taken,
        ...dto,
      });
      await ctx.newExif({ assetId: asset.id, country: 'Iceland', ...exif });
      if (isInSpace) {
        await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id });
      }
      labels.set(asset.id, label);
    };
    await add('In the space', true);
    await add('Private', false);
    // Never in anyone's answer.
    await add('Another year', true, { fileCreatedAt: new Date('2022-06-15'), localDateTime: new Date('2022-06-15') });
    await add('Another country', true, {}, { country: 'Norway' });
    await add('Archived', true, { visibility: AssetVisibility.Archive });
    await add('Hidden', true, { visibility: AssetVisibility.Hidden });
    await add('Locked', true, { visibility: AssetVisibility.Locked });
    await add('Trashed', true, { deletedAt: new Date() });
  });

  it.each(Object.entries(VIEWERS))('%s', async (name, expected) => {
    const { parts, assets } = await sut.describe(viewers[name], {
      text: 'Iceland in June 2024',
      language: 'en',
      size: 24,
    });

    expect(new Set(assets.map((asset) => labels.get(asset.id)))).toEqual(new Set(expected));
    expect(assets).toHaveLength(expected?.length ?? 0);
    expect(parts.some(({ kind }) => kind === DescribePartKind.Place)).toBe(expected !== null);
  });
});
