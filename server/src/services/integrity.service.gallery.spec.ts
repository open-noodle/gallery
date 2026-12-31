import type { Stats } from 'node:fs';
import { IntegrityReport } from 'src/enum.js';
import { IntegrityService } from 'src/services/integrity.service.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

// Spatial Scene writes `<id>_depth.png`, and video face detection `<id>_faces/<faceId>.jpeg`, beside the asset files
// in the thumbnail folder; the untracked-files scan counts those as tracked (GalleryBaseService
// getGalleryThumbnailFolderPaths).
describe('IntegrityService.handleUntrackedFiles with fork files in the thumbnail folder', () => {
  let sut: IntegrityService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(IntegrityService));
    mocks.integrityReport.getAssetPathsByPaths.mockResolvedValue([]);
    mocks.integrityReport.getPersonThumbnailPathsByPaths.mockResolvedValue([]);
    mocks.integrityReport.getAssetFilePathsByPaths.mockResolvedValue([]);
  });

  it('should not report a Spatial Scene depth map in the thumbnail folder', async () => {
    const depthMap = '/data/thumbs/user-id/as/se/asset-id_depth.png';
    mocks.spatialScene.getPathsByPaths.mockResolvedValue([{ path: depthMap }]);

    await sut.handleUntrackedFiles({ type: 'asset_file', paths: [depthMap] });

    expect(mocks.spatialScene.getPathsByPaths).toHaveBeenCalledWith([depthMap]);
    expect(mocks.integrityReport.create).not.toHaveBeenCalled();
  });

  it('should not report the best frame of a video face in the thumbnail folder', async () => {
    const frame = '/data/thumbs/user-id/as/se/asset-id_faces/face-id.jpeg';
    mocks.videoFace.getPathsByPaths.mockResolvedValue([{ path: frame }]);

    await sut.handleUntrackedFiles({ type: 'asset_file', paths: [frame] });

    expect(mocks.videoFace.getPathsByPaths).toHaveBeenCalledWith([frame]);
    expect(mocks.integrityReport.create).not.toHaveBeenCalled();
  });

  it('should report an untracked file in the thumbnail folder', async () => {
    const orphan = '/data/thumbs/user-id/as/se/orphan.webp';

    await sut.handleUntrackedFiles({ type: 'asset_file', paths: [orphan] });

    expect(mocks.integrityReport.create).toHaveBeenCalledWith([{ type: IntegrityReport.UntrackedFile, path: orphan }]);
  });
});

// The Data Saver copy is `<id>_ds.mp4` beside the encoded videos; the untracked-files scan counts it as tracked
// (src/gallery/repositories/data-saver-video.repository.ts getPathsByPaths).
describe('IntegrityService.handleUntrackedFiles with Data Saver copies', () => {
  let sut: IntegrityService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(IntegrityService));
    mocks.integrityReport.getAssetPathsByPaths.mockResolvedValue([]);
    mocks.integrityReport.getPersonThumbnailPathsByPaths.mockResolvedValue([]);
    mocks.integrityReport.getAssetFilePathsByPaths.mockResolvedValue([]);
  });

  it('should not report a Data Saver copy in the encoded-video folder', async () => {
    const copy = '/data/encoded-video/user-id/as/se/asset-id_ds.mp4';
    mocks.dataSaverVideo.getPathsByPaths.mockResolvedValue([{ path: copy }]);

    await sut.handleUntrackedFiles({ type: 'asset_file', paths: [copy] });

    expect(mocks.dataSaverVideo.getPathsByPaths).toHaveBeenCalledWith([copy]);
    expect(mocks.integrityReport.create).not.toHaveBeenCalled();
  });
});

const writtenMinutesAgo = (minutes: number) => ({ mtimeMs: Date.now() - minutes * 60 * 1000 }) as Stats;

// A video trim writes `<edited video>.tmp-<uuid>.mp4` and `<edited video>.frame-<uuid>.jpg` beside the edited encoded
// video while it works, and the thumbnail writer `<thumbnail>.<uuid>.tmp<ext>` (src/gallery/utils/work-files.ts). The
// scan walks those folders and no row names these files.
describe('IntegrityService.handleUntrackedFiles with files a job is still writing', () => {
  let sut: IntegrityService;
  let mocks: ServiceMocks;

  const edited = '/data/encoded-video/user-id/as/se/asset-id_edited.mp4';
  const uuid = '3f2b8c1e-6a4d-4e0b-9c57-1d2e3f4a5b6c';

  beforeEach(() => {
    ({ sut, mocks } = newTestService(IntegrityService));
    mocks.integrityReport.getAssetPathsByPaths.mockResolvedValue([]);
    mocks.integrityReport.getPersonThumbnailPathsByPaths.mockResolvedValue([]);
    mocks.integrityReport.getAssetFilePathsByPaths.mockResolvedValue([]);
    mocks.spatialScene.getPathsByPaths.mockResolvedValue([]);
    mocks.videoFace.getPathsByPaths.mockResolvedValue([]);
    mocks.dataSaverVideo.getPathsByPaths.mockResolvedValue([]);
  });

  it('should not report the temporary file and the frame of a video trim in the encoded-video folder', async () => {
    mocks.storage.stat.mockResolvedValue(writtenMinutesAgo(1));

    await sut.handleUntrackedFiles({
      type: 'asset',
      paths: [`${edited}.tmp-${uuid}.mp4`, `${edited}.frame-${uuid}.jpg`],
    });

    expect(mocks.integrityReport.create).not.toHaveBeenCalled();
  });

  it('should not report the temporary file of a thumbnail being written in the thumbnail folder', async () => {
    const thumbnail = '/data/thumbs/user-id/as/se/asset-id_preview.webp';
    mocks.storage.stat.mockResolvedValue(writtenMinutesAgo(0));

    await sut.handleUntrackedFiles({ type: 'asset_file', paths: [`${thumbnail}.${uuid}.tmp.webp`] });

    expect(mocks.integrityReport.create).not.toHaveBeenCalled();
  });

  it('should not report a temporary file that is gone by the time its batch is checked', async () => {
    mocks.storage.stat.mockRejectedValue(Object.assign(new Error('ENOENT'), { code: 'ENOENT' }));

    await sut.handleUntrackedFiles({ type: 'asset', paths: [`${edited}.tmp-${uuid}.mp4`] });

    expect(mocks.integrityReport.create).not.toHaveBeenCalled();
  });

  it('should report a temporary file that a crashed job left behind', async () => {
    const leftover = `${edited}.tmp-${uuid}.mp4`;
    mocks.storage.stat.mockResolvedValue(writtenMinutesAgo(24 * 60));

    await sut.handleUntrackedFiles({ type: 'asset', paths: [leftover] });

    expect(mocks.integrityReport.create).toHaveBeenCalledWith([
      { type: IntegrityReport.UntrackedFile, path: leftover },
    ]);
  });

  it('should still report a stray file in the encoded-video folder', async () => {
    const stray = '/data/encoded-video/user-id/as/se/stray.mp4';

    await sut.handleUntrackedFiles({ type: 'asset', paths: [stray] });

    expect(mocks.integrityReport.create).toHaveBeenCalledWith([{ type: IntegrityReport.UntrackedFile, path: stray }]);
    expect(mocks.storage.stat).not.toHaveBeenCalled();
  });
});
