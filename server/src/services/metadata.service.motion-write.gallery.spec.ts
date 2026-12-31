import { randomBytes } from 'node:crypto';
import { Stats } from 'node:fs';
import { AssetType, AssetVisibility } from 'src/enum.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { getForMetadataExtraction } from 'test/mappers.js';
import { newTestService } from 'test/utils.js';

// A failed write of a motion photo's video leaves its row and the link in place on purpose (see writeFileIfMissing in
// backend-media-server.ts). That is acceptable only because extracting the photo's metadata again repairs it.
describe(`${MetadataService.name} motion video whose write failed`, () => {
  it('keeps the photo linked, and writes the video when the metadata is extracted again', async () => {
    const { sut, mocks } = newTestService(MetadataService);
    const photo = AssetFactory.create();
    const motion = AssetFactory.create({ type: AssetType.Video, visibility: AssetVisibility.Hidden });
    const video = randomBytes(512);
    // a stored video is extracted in turn; it is not under test here
    mocks.assetJob.getForMetadataExtraction.mockImplementation((id) =>
      Promise.resolve(id === photo.id ? getForMetadataExtraction(photo) : undefined),
    );
    mocks.storage.stat.mockResolvedValue({
      size: 123_456,
      mtime: photo.fileModifiedAt,
      mtimeMs: photo.fileModifiedAt.valueOf(),
      birthtimeMs: photo.fileCreatedAt.valueOf(),
    } as Stats);
    mocks.metadata.readTags.mockResolvedValue({ MotionPhoto: 1, MicroVideo: 1, MicroVideoOffset: 1 });
    mocks.crypto.hashSha1.mockReturnValue(randomBytes(20));
    mocks.crypto.randomUUID.mockReturnValue(motion.id);
    mocks.storage.readFile.mockResolvedValue(video);
    mocks.storage.checkFileExists.mockResolvedValue(false);
    mocks.asset.create.mockResolvedValue(motion);
    mocks.storage.createFile.mockRejectedValueOnce(new Error('disk full'));

    await sut.handleMetadataExtraction({ id: photo.id });

    expect(mocks.asset.update).toHaveBeenCalledWith({ id: photo.id, livePhotoVideoId: motion.id });
    expect(mocks.asset.remove).not.toHaveBeenCalled();

    mocks.asset.getByChecksum.mockResolvedValue(motion);
    mocks.storage.createFile.mockClear();
    await sut.handleMetadataExtraction({ id: photo.id });

    expect(mocks.asset.create).toHaveBeenCalledTimes(1);
    expect(mocks.storage.createFile).toHaveBeenCalledExactlyOnceWith(motion.originalPath, video);
  });
});
