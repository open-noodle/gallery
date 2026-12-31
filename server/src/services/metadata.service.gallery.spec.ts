/**
`MetadataService.handleSidecarCheck` reads the asset and its sidecar row, probes the candidates, then saves what it
found through `GalleryAssetRepository.saveSidecarCheck`, which changes the row only while it is still the one the check
read. These tests keep the sidecar row in a small stateful fake with that condition, let another writer save a newer
row while the check is probing (hooked into the mocked existence check), and assert that the newer save survives.
*/
import type { Stats } from 'node:fs';
import { AssetFileType } from 'src/enum.js';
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

describe(`${MetadataService.name} handleMetadataExtraction of a photo that a storage migration moves`, () => {
  it('fails, and does not save that the photo has no camera and no dates', async () => {
    const { sut, mocks } = newTestService(MetadataService);
    const asset = AssetFactory.create();
    let isOnDisk = true;
    mocks.assetJob.getForMetadataExtraction.mockResolvedValue({ ...asset, files: [], faces: [] } as never);
    mocks.storage.stat.mockImplementation(() =>
      isOnDisk
        ? Promise.resolve({ size: 1, mtime: new Date(), mtimeMs: 1, birthtimeMs: 1 } as Stats)
        : Promise.reject(Object.assign(new Error('ENOENT: no such file or directory'), { code: 'ENOENT' })),
    );
    // the real one gives no tags for a file that is gone when exiftool opens it
    mocks.metadata.readTags.mockImplementation(async () => {
      await Promise.resolve();
      isOnDisk = false;
      return {};
    });

    await expect(sut.handleMetadataExtraction({ id: asset.id })).rejects.toThrow('ENOENT');

    expect(mocks.asset.upsertExif).not.toHaveBeenCalled();
    expect(mocks.asset.update).not.toHaveBeenCalled();
    expect(mocks.asset.upsertJobStatus).not.toHaveBeenCalled();
  });
});
