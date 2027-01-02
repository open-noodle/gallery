/**
`MetadataService.handleSidecarCheck` reads the asset and its sidecar row, probes the candidates, then saves what it
found through `GalleryAssetRepository.saveSidecarCheck`, which changes the row only while it is still the one the check
read. These tests keep the sidecar row in a small stateful fake with that condition, let another writer save a newer
row while the check is probing (hooked into the mocked existence check), and assert that the newer save survives.
*/
import type { Stats } from 'node:fs';
import { AssetFileType, AssetType, AssetVisibility, DatabaseLock } from 'src/enum.js';
import { MetadataService } from 'src/services/metadata.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { factory } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

describe(`${MetadataService.name} handleSidecarCheck against a concurrent sidecar save`, () => {
  let sut: MetadataService;
  let mocks: ServiceMocks;
  /** the asset's sidecar row (asset_file, type sidecar, isEdited false): its path, or null when there is none */
  let sidecarRow: string | null;
  /** files on disk */
  let diskFiles: Set<string>;
  /** runs once, inside the first existence probe, after its answer was taken */
  let otherWriter: (() => void) | undefined;

  const assetId = factory.uuid();

  const stageCheckRead = (read: { originalPath: string; sidecarPath: string | null }) => {
    sidecarRow = read.sidecarPath;
    mocks.assetJob.getForSidecarCheckJob.mockResolvedValue({
      id: assetId,
      originalPath: read.originalPath,
      files: read.sidecarPath
        ? [{ id: 'sidecar-row', type: AssetFileType.Sidecar, path: read.sidecarPath, isEdited: false }]
        : [],
    } as any);
  };

  beforeEach(() => {
    ({ sut, mocks } = newTestService(MetadataService));
    sidecarRow = null;
    diskFiles = new Set();
    otherWriter = undefined;

    mocks.storage.checkFileExists.mockImplementation((path: string) => {
      const answer = diskFiles.has(path);
      const writer = otherWriter;
      otherWriter = undefined;
      writer?.();
      return Promise.resolve(answer);
    });
    // saveSidecarCheck's condition: the row changes only while it is still the one read (or still absent)
    mocks.galleryAsset.saveSidecarCheck.mockImplementation(({ readPath, foundPath }) => {
      if (readPath === foundPath || sidecarRow !== readPath) {
        return Promise.resolve(false);
      }
      sidecarRow = foundPath;
      return Promise.resolve(true);
    });
  });

  it('does not delete a sidecar row the upload move saved at its S3 key while the check probed', async () => {
    // An admin's "sync sidecars" (SidecarQueueAll) runs while an upload to an S3 write backend finishes.
    const local = '/data/upload/user-1/aa/bb/asset-1.jpg';
    const localSidecar = `${local}.xmp`;
    const sidecarKey = 'upload/user-1/aa/bb/asset-1.xmp';
    stageCheckRead({ originalPath: local, sidecarPath: localSidecar });
    // After the check's read, moveUploadToBackend saved the sidecar row at its key and FileDelete removed the local
    // sidecar (so `diskFiles` is empty); the row save is applied inside the first probe, after the check's read.
    otherWriter = () => {
      sidecarRow = sidecarKey;
    };

    await sut.handleSidecarCheck({ id: assetId });

    expect(sidecarRow).toBe(sidecarKey);
    expect(mocks.galleryAsset.saveSidecarCheck).toHaveBeenCalledExactlyOnceWith({
      assetId,
      readPath: localSidecar,
      foundPath: null,
    });
    expect(mocks.asset.deleteFile).not.toHaveBeenCalled();
  });

  it('does not delete a sidecar row a disk storage-template move saved while the check probed', async () => {
    // Upstream behaviour on disk: the template renames the original and its sidecar, then saves the new sidecar path.
    stageCheckRead({
      originalPath: '/data/library/user-1/old/IMG.jpg',
      sidecarPath: '/data/library/user-1/old/IMG.jpg.xmp',
    });
    diskFiles.add('/data/library/user-1/new/IMG.jpg.xmp');
    otherWriter = () => {
      sidecarRow = '/data/library/user-1/new/IMG.jpg.xmp';
    };

    await sut.handleSidecarCheck({ id: assetId });

    expect(sidecarRow).toBe('/data/library/user-1/new/IMG.jpg.xmp');
  });

  it('does not insert an old candidate over a sidecar row saved after the check read no row', async () => {
    // The check read the asset with no sidecar row and finds `<original>.xmp`; before it writes, a SidecarWrite has
    // recorded that file and a storage-template move has renamed it and saved the new path.
    const oldSidecar = '/data/library/user-1/old/IMG.jpg.xmp';
    const newSidecar = '/data/library/user-1/new/IMG.jpg.xmp';
    diskFiles.add(oldSidecar);
    stageCheckRead({ originalPath: '/data/library/user-1/old/IMG.jpg', sidecarPath: null });
    otherWriter = () => {
      diskFiles.delete(oldSidecar);
      diskFiles.add(newSidecar);
      sidecarRow = newSidecar;
    };

    await sut.handleSidecarCheck({ id: assetId });

    expect(sidecarRow).toBe(newSidecar);
  });

  it('does not move a sidecar row to a found candidate when another job saved a newer path', async () => {
    // The check read the row at the stem-named sidecar and finds `<original>.xmp` instead; meanwhile a
    // storage-template move saved the sidecar at its new path.
    const readSidecar = '/data/library/user-1/old/IMG.xmp';
    const foundSidecar = '/data/library/user-1/old/IMG.jpg.xmp';
    const newSidecar = '/data/library/user-1/new/IMG.jpg.xmp';
    diskFiles.add(foundSidecar);
    stageCheckRead({ originalPath: '/data/library/user-1/old/IMG.jpg', sidecarPath: readSidecar });
    otherWriter = () => {
      sidecarRow = newSidecar;
    };

    await sut.handleSidecarCheck({ id: assetId });

    expect(sidecarRow).toBe(newSidecar);
    expect(mocks.galleryAsset.saveSidecarCheck).toHaveBeenCalledExactlyOnceWith({
      assetId,
      readPath: readSidecar,
      foundPath: foundSidecar,
    });
  });

  it('moves a sidecar row to a found candidate when nothing else writes (control)', async () => {
    diskFiles.add('/data/library/user-1/IMG.jpg.xmp');
    stageCheckRead({ originalPath: '/data/library/user-1/IMG.jpg', sidecarPath: '/data/library/user-1/IMG.xmp' });

    await sut.handleSidecarCheck({ id: assetId });

    expect(sidecarRow).toBe('/data/library/user-1/IMG.jpg.xmp');
  });

  it('records a newly found sidecar when nothing else writes (control)', async () => {
    diskFiles.add('/data/library/user-1/IMG.jpg.xmp');
    stageCheckRead({ originalPath: '/data/library/user-1/IMG.jpg', sidecarPath: null });

    await sut.handleSidecarCheck({ id: assetId });

    expect(sidecarRow).toBe('/data/library/user-1/IMG.jpg.xmp');
  });

  it('deletes the row of a sidecar that is gone when nothing else writes (control)', async () => {
    stageCheckRead({ originalPath: '/data/library/user-1/IMG.jpg', sidecarPath: '/data/library/user-1/IMG.jpg.xmp' });

    await sut.handleSidecarCheck({ id: assetId });

    expect(sidecarRow).toBeNull();
  });
});

/**
The storage template, a storage migration and the nightly retry move a file whether or not a job is reading it. The fake
exiftool gives no tags for a file that is gone when it opens it, as the real one does.
*/
describe(`${MetadataService.name} handleMetadataExtraction of a photo whose file moves meanwhile`, () => {
  let sut: MetadataService;
  let mocks: ServiceMocks;
  /** the path that the photo's row names, and where its file is */
  let row: string;
  let file: string;

  const photo = AssetFactory.create();
  const motion = AssetFactory.create({ type: AssetType.Video, visibility: AssetVisibility.Hidden });
  const oldPath = '/data/upload/user-1/IMG.jpg';
  const newPath = '/data/library/user-1/2026/IMG.jpg';
  const video = Buffer.from('the video of a motion photo');
  const motionTags = { MotionPhoto: 1, MicroVideo: 1, MicroVideoOffset: video.length };

  const read = <T>(path: string, content: T): Promise<T> =>
    path === file ? Promise.resolve(content) : Promise.reject(new Error(`ENOENT: no such file or directory, ${path}`));

  beforeEach(() => {
    ({ sut, mocks } = newTestService(MetadataService));
    row = oldPath;
    file = oldPath;

    mocks.asset.getById.mockImplementation(() => Promise.resolve({ ...photo, originalPath: row } as never));
    mocks.assetJob.getForMetadataExtraction.mockImplementation((id) =>
      Promise.resolve(id === photo.id ? ({ ...photo, originalPath: row, files: [], faces: [] } as never) : undefined),
    );
    mocks.storage.stat.mockImplementation((path) =>
      read(path, { size: 1000, mtime: new Date(), mtimeMs: 1, birthtimeMs: 1 } as Stats),
    );
    mocks.storage.readFile.mockImplementation((path) => read(path, video));
    mocks.metadata.readTags.mockImplementation((path) => read(path, { Make: 'Canon' }).catch(() => ({})));
    mocks.crypto.hashSha1.mockReturnValue(Buffer.from('checksum'));
    mocks.crypto.randomUUID.mockReturnValue(motion.id);
    mocks.asset.create.mockResolvedValue(motion);
    mocks.storage.checkFileExists.mockResolvedValue(false);
  });

  it('fails, and does not save that the photo has no camera and no dates', async () => {
    mocks.metadata.readTags.mockImplementation(() => {
      file = newPath;
      return Promise.resolve({});
    });

    await expect(sut.handleMetadataExtraction({ id: photo.id })).rejects.toThrow('ENOENT');

    expect(mocks.asset.upsertExif).not.toHaveBeenCalled();
    expect(mocks.asset.update).not.toHaveBeenCalled();
    expect(mocks.asset.upsertJobStatus).not.toHaveBeenCalled();
  });

  it('reads it again from its new place', async () => {
    mocks.metadata.readTags.mockImplementationOnce(() => {
      file = newPath;
      return Promise.resolve({});
    });
    // the storage template has renamed it, and saves its new path before it gives this lock back
    mocks.database.withLock.mockImplementation((lock, run) => {
      row = lock === DatabaseLock.StorageTemplateMigration ? newPath : row;
      return run();
    });

    await sut.handleMetadataExtraction({ id: photo.id });

    expect(mocks.asset.upsertExif).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({ exif: expect.objectContaining({ make: 'Canon' }) }),
    );
    expect(mocks.asset.upsertJobStatus).toHaveBeenCalledTimes(1);
  });

  it('takes the video out of a motion photo that moves before that', async () => {
    mocks.metadata.readTags.mockResolvedValue(motionTags);
    // the nightly retry has saved the new path before it deletes the file at the old one
    mocks.storage.readFile.mockImplementationOnce((path) => {
      file = newPath;
      row = newPath;
      return read(path, video);
    });

    await sut.handleMetadataExtraction({ id: photo.id });

    expect(mocks.storage.createFile).toHaveBeenCalledExactlyOnceWith(motion.originalPath, video);
    expect(mocks.asset.update).toHaveBeenCalledWith({ id: photo.id, livePhotoVideoId: motion.id });
  });

  // two runs at once could both add a face that is tagged in the photo
  it('has finished what it was saving of a motion photo before it reads it again', async () => {
    const steps: string[] = [];
    mocks.metadata.readTags.mockImplementation(() => {
      steps.push('read');
      return Promise.resolve(motionTags);
    });
    mocks.asset.upsertExif.mockImplementation(async () => {
      await new Promise((resolve) => setTimeout(resolve, 20));
      steps.push('saved');
    });
    mocks.storage.readFile.mockImplementationOnce((path) => {
      file = newPath;
      row = newPath;
      return read(path, video);
    });

    await sut.handleMetadataExtraction({ id: photo.id });

    expect(steps).toEqual(['read', 'saved', 'read', 'saved']);
  });

  it('still saves what it has read of a motion photo whose video cannot be taken out (control)', async () => {
    mocks.metadata.readTags.mockResolvedValue(motionTags);
    mocks.storage.readFile.mockRejectedValue(new Error('EIO: i/o error, read'));

    await sut.handleMetadataExtraction({ id: photo.id });

    expect(mocks.storage.readFile).toHaveBeenCalledTimes(1);
    expect(mocks.asset.upsertJobStatus).toHaveBeenCalledTimes(1);
  });
});
