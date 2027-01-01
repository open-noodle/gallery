import { AssetJobName } from 'src/dtos/asset.dto.js';
import { AssetType, JobName } from 'src/enum.js';
import { AssetService } from 'src/services/asset.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// The thumbnail job leaves the pictures of a trim alone, so "Refresh thumbnails" has the trim made again as well.
// Otherwise nothing a user can click repairs a trimmed video whose files are missing or are still those of an older trim.
describe('AssetService.run on trimmed videos', () => {
  const trimmed = AssetFactory.create({ type: AssetType.Video, isEdited: true });
  const untrimmed = AssetFactory.create({ type: AssetType.Video });
  const editedPhoto = AssetFactory.create({ isEdited: true });
  const assets = [untrimmed, trimmed, editedPhoto];

  let sut: AssetService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(AssetService));
    mocks.access.asset.checkOwnerAccess.mockImplementation((_userId, ids) => Promise.resolve(ids));
    mocks.asset.getByIds.mockImplementation((ids) =>
      Promise.resolve(assets.filter(({ id }) => ids.includes(id)) as any),
    );
  });

  const run = async (name: AssetJobName) => {
    await sut.run(AuthFactory.create(), { assetIds: assets.map(({ id }) => id), name });
    return mocks.job.queueAll.mock.calls.flatMap(([jobs]) => jobs);
  };

  it('makes the trim again when thumbnails are refreshed', async () => {
    // Not through the edit job. For a video that one only queues the trim job, and the clients are told that the edit is
    // ready as soon as it ends: an editor that has just saved a new trim would then show the one before.
    await expect(run(AssetJobName.REGENERATE_THUMBNAIL)).resolves.toEqual([
      ...assets.map(({ id }) => ({ name: JobName.AssetGenerateThumbnails, data: { id } })),
      { name: JobName.AssetVideoTrimGenerate, data: { id: trimmed.id } },
    ]);
  });

  it.each([AssetJobName.REFRESH_FACES, AssetJobName.REFRESH_METADATA, AssetJobName.TRANSCODE_VIDEO])(
    'does not make it again for %s',
    async (name) => {
      const jobs = await run(name);

      expect(jobs).toHaveLength(assets.length);
      expect(jobs).not.toContainEqual(expect.objectContaining({ name: JobName.AssetVideoTrimGenerate }));
    },
  );
});
