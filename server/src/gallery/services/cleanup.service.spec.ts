import { BadRequestException } from '@nestjs/common';
import { AssetStatus, AssetType, AssetVisibility, CleanupQueue, DatabaseLock, JobName, JobStatus } from 'src/enum.js';
import { CleanupAssetRow } from 'src/gallery/repositories/cleanup.repository.js';
import { CleanupService } from 'src/gallery/services/cleanup.service.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import {
  BurstRow,
  CLEANUP_BURST_MAX_EXTENSIONS,
  CLEANUP_BURST_MAX_WINDOWS_PER_PAGE,
  CLEANUP_BURST_WINDOW,
  CLEANUP_QUALITY_VERSION,
  CLEANUP_SCREENSHOT_VERSION,
  decodeCursor,
  encodeCursor,
} from 'src/gallery/utils/cleanup.js';
import { readGreyscalePixels } from 'src/gallery/utils/image-quality.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const toCleanupRow = (row: BurstRow): CleanupAssetRow => ({
  id: row.id,
  type: AssetType.Image,
  originalFileName: `${row.id}.jpg`,
  localDateTime: row.localDateTime,
  thumbhash: null,
  width: 100,
  height: 100,
  duration: null,
  fileSize: row.fileSize,
  isFavorite: false,
  inAlbum: false,
  city: null,
  kept: false,
});

const hydrateFromRows = (mocks: ServiceMocks, rows: BurstRow[]) => {
  const byId = new Map(rows.map((row) => [row.id, row]));
  mocks.cleanup.getCleanupAssets.mockImplementation((_userId: string, ids: string[]) =>
    Promise.resolve(ids.map((id) => toCleanupRow(byId.get(id)!))),
  );
};

const cursor = (v: Array<string | number>) => encodeCursor({ v });

const uuidAt = (i: number) => `00000000-0000-4000-8000-${i.toString().padStart(12, '0')}`;

/** A keyset-faithful `getBurstWindow` over an in-memory library sorted by (cursorT, id). */
const serveBurstLibrary = (mocks: ServiceMocks, library: BurstRow[]) =>
  mocks.cleanup.getBurstWindow.mockImplementation((_userId: string, { afterLocalDateTime, afterId, limit }) => {
    // The service always passes the full-precision `cursorT` string.
    const after = afterLocalDateTime === undefined ? undefined : String(afterLocalDateTime);
    const start =
      after === undefined
        ? 0
        : library.findIndex((row) => row.cursorT > after || (row.cursorT === after && row.id > afterId!));
    return Promise.resolve(start === -1 ? [] : library.slice(start, start + limit));
  });

vi.mock('src/gallery/utils/image-quality.js', () => ({ readGreyscalePixels: vi.fn() }));

const thumbnails = (data: Record<string, unknown>) => ({ name: JobName.AssetGenerateThumbnails, data }) as never;

/** An analysed screenshot-named image whose stored row carries the given versions. */
const analysedImage = (
  mocks: ServiceMocks,
  stored: { version: number | null; screenshotVersion: number | null; analysed?: boolean },
) =>
  mocks.cleanup.getForQualityAnalysis.mockResolvedValue({
    id: 'a',
    ownerId: 'u',
    type: 'IMAGE',
    originalFileName: 'Screenshot 2024.jpg',
    visibility: AssetVisibility.Timeline,
    deletedAt: null,
    previewPath: 'upload/p.jpg',
    make: null,
    model: null,
    width: 1,
    height: 1,
    version: stored.version,
    screenshotVersion: stored.screenshotVersion,
    qualityAnalyzedAt: stored.analysed === false ? null : new Date(),
  } as never);

/** A readable preview; returns the `ensureLocalFile` spy, so a test can assert the preview was never read. */
const stagePreview = (sut: CleanupService) => {
  vi.mocked(readGreyscalePixels).mockResolvedValue({ data: Buffer.alloc(25, 128), width: 5, height: 5 });
  return vi
    .spyOn((sut as any).backendMedia, 'ensureLocalFile')
    .mockResolvedValue({ localPath: '/tmp/x', cleanup: vi.fn() });
};

describe(CleanupService.name, () => {
  let sut: CleanupService;
  let mocks: ServiceMocks;
  beforeEach(() => {
    ({ sut, mocks } = newTestService(CleanupService));
  });

  describe('getAssetsInSpaces', () => {
    it('returns the Space ids and the external-library ids, both scoped to the caller', async () => {
      mocks.cleanup.getAssetIdsInSpaces.mockResolvedValue(['s']);
      mocks.cleanup.getExternalLibraryAssetIds.mockResolvedValue(['x']);

      await expect(sut.getAssetsInSpaces(authStub.user1, { assetIds: ['s', 'x', 'y'] })).resolves.toEqual({
        assetIds: ['s'],
        externalAssetIds: ['x'],
      });
      expect(mocks.cleanup.getExternalLibraryAssetIds).toHaveBeenCalledWith(authStub.user1.user.id, ['s', 'x', 'y']);
    });
  });

  describe('commit', () => {
    const userId = authStub.user1.user.id;
    const row = (
      id: string,
      over: Partial<{
        ownerId: string;
        deletedAt: Date | null;
        visibility: AssetVisibility;
        isOffline: boolean;
      }> = {},
    ) => ({
      id,
      ownerId: userId,
      deletedAt: null,
      visibility: AssetVisibility.Timeline,
      isOffline: false,
      ...over,
    });

    it('trashes eligible ids and reports the rest as skipped without failing', async () => {
      mocks.cleanup.getCommitCandidates.mockResolvedValue([
        row('a'),
        row('b', { deletedAt: new Date() }),
        row('c', { ownerId: 'someone-else' }),
        row('d', { visibility: AssetVisibility.Locked }),
        row('f', { isOffline: true }),
      ]);
      const res = await sut.commit(authStub.user1, {
        queue: CleanupQueue.Rewind,
        trashIds: ['a', 'b', 'c', 'd', 'f', 'g'],
        favoriteIds: [],
        keepIds: [],
      });
      expect(mocks.asset.updateAll).toHaveBeenCalledWith(
        ['a'],
        expect.objectContaining({ status: AssetStatus.Trashed }),
      );
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetTrashAll', { assetIds: ['a'], userId });
      expect(res.trashed).toEqual(['a']);
      expect(res.skipped).toEqual(
        expect.arrayContaining([
          { id: 'b', reason: 'already_trashed' },
          { id: 'c', reason: 'not_found' },
          { id: 'd', reason: 'out_of_scope' },
          { id: 'f', reason: 'out_of_scope' },
          { id: 'g', reason: 'not_found' },
        ]),
      );
    });

    it('soft-deletes into the trash when the trash is enabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ trash: { enabled: true, days: 30 } });
      mocks.cleanup.getCommitCandidates.mockResolvedValue([row('a')]);
      await sut.commit(authStub.user1, { queue: CleanupQueue.Blurry, trashIds: ['a'], favoriteIds: [], keepIds: [] });
      expect(mocks.asset.updateAll).toHaveBeenCalledWith(['a'], {
        deletedAt: expect.any(Date),
        status: AssetStatus.Trashed,
      });
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetTrashAll', { assetIds: ['a'], userId });
      expect(mocks.event.emit).not.toHaveBeenCalledWith('AssetDeleteAll', expect.anything());
    });

    it('deletes permanently, like the duplicates utility, when the trash is disabled', async () => {
      mocks.systemMetadata.get.mockResolvedValue({ trash: { enabled: false } });
      mocks.cleanup.getCommitCandidates.mockResolvedValue([row('a'), row('b')]);
      const res = await sut.commit(authStub.user1, {
        queue: CleanupQueue.Rewind,
        trashIds: ['a', 'b'],
        favoriteIds: [],
        keepIds: [],
      });
      expect(mocks.asset.updateAll).toHaveBeenCalledWith(['a', 'b'], {
        deletedAt: expect.any(Date),
        status: AssetStatus.Deleted,
      });
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetDeleteAll', { assetIds: ['a', 'b'], userId });
      expect(mocks.event.emit).not.toHaveBeenCalledWith('AssetTrashAll', expect.anything());
      expect(res.trashed).toEqual(['a', 'b']);
    });

    it('does not emit, update, or write decisions when nothing is eligible', async () => {
      mocks.cleanup.getCommitCandidates.mockResolvedValue([]);
      await sut.commit(authStub.user1, { queue: CleanupQueue.Blurry, trashIds: ['x'], favoriteIds: [], keepIds: [] });
      expect(mocks.asset.updateAll).not.toHaveBeenCalled();
      expect(mocks.event.emit).not.toHaveBeenCalled();
      expect(mocks.cleanup.applyCommitDecisions).not.toHaveBeenCalled();
    });

    it('applies favourite/keep/complete-day writes through the one commit-decisions transaction', async () => {
      mocks.cleanup.getCommitCandidates.mockResolvedValue([row('a'), row('b')]);
      const res = await sut.commit(authStub.user1, {
        queue: CleanupQueue.Rewind,
        trashIds: [],
        favoriteIds: ['a'],
        keepIds: ['b'],
        completeMonthDay: 923,
      });
      // The favourite update, the keep upsert, and the day-review upsert all go through a single
      // repository call so they share one database transaction — no more direct `assetRepository`
      // isFavorite update, and no more separate upsertDecisions/upsertDayReview calls from the service.
      expect(mocks.asset.updateAll).not.toHaveBeenCalled();
      expect(mocks.cleanup.applyCommitDecisions).toHaveBeenCalledWith(userId, CleanupQueue.Rewind, {
        favoriteIds: ['a'],
        keepIds: ['b'],
        completeMonthDay: 923,
      });
      expect(res).toMatchObject({ favorited: 1, kept: 2 });
    });

    it('still trashes (and emits) ahead of the commit-decisions transaction', async () => {
      mocks.cleanup.getCommitCandidates.mockResolvedValue([row('a'), row('b')]);
      await sut.commit(authStub.user1, {
        queue: CleanupQueue.Rewind,
        trashIds: ['a'],
        favoriteIds: ['b'],
        keepIds: [],
      });
      expect(mocks.asset.updateAll).toHaveBeenCalledWith(
        ['a'],
        expect.objectContaining({ status: AssetStatus.Trashed }),
      );
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetTrashAll', { assetIds: ['a'], userId });
      expect(mocks.cleanup.applyCommitDecisions).toHaveBeenCalledWith(userId, CleanupQueue.Rewind, {
        favoriteIds: ['b'],
        keepIds: [],
        completeMonthDay: undefined,
      });
    });

    it('passes completeMonthDay through only when it was given', async () => {
      mocks.cleanup.getCommitCandidates.mockResolvedValue([row('a')]);
      await sut.commit(authStub.user1, { queue: CleanupQueue.Rewind, trashIds: [], favoriteIds: [], keepIds: ['a'] });
      expect(mocks.cleanup.applyCommitDecisions).toHaveBeenCalledWith(userId, CleanupQueue.Rewind, {
        favoriteIds: [],
        keepIds: ['a'],
        completeMonthDay: undefined,
      });
    });

    it('does not let one id be both trashed and kept (trash wins)', async () => {
      mocks.cleanup.getCommitCandidates.mockResolvedValue([row('a')]);
      const res = await sut.commit(authStub.user1, {
        queue: CleanupQueue.Rewind,
        trashIds: ['a'],
        favoriteIds: ['a'],
        keepIds: ['a'],
      });
      expect(res.trashed).toEqual(['a']);
      expect(res.kept).toBe(0);
      expect(res.favorited).toBe(0);
      expect(mocks.cleanup.applyCommitDecisions).not.toHaveBeenCalled();
    });

    it('deduplicates ids so trashed/favorited/emitted lists never contain duplicates', async () => {
      mocks.cleanup.getCommitCandidates.mockResolvedValue([row('a'), row('b')]);
      const res = await sut.commit(authStub.user1, {
        queue: CleanupQueue.Rewind,
        trashIds: ['a', 'a'],
        favoriteIds: ['b', 'b'],
        keepIds: [],
      });
      expect(mocks.asset.updateAll).toHaveBeenCalledWith(
        ['a'],
        expect.objectContaining({ status: AssetStatus.Trashed }),
      );
      expect(mocks.event.emit).toHaveBeenCalledWith('AssetTrashAll', { assetIds: ['a'], userId });
      expect(res.trashed).toEqual(['a']);
      expect(res.favorited).toBe(1);
      expect(mocks.cleanup.applyCommitDecisions).toHaveBeenCalledWith(userId, CleanupQueue.Rewind, {
        favoriteIds: ['b'],
        keepIds: [],
        completeMonthDay: undefined,
      });
    });
  });

  describe('getCalendar', () => {
    it('returns 366 days, merges counts and reviews, and computes the streak', async () => {
      vi.useFakeTimers().setSystemTime(new Date('2026-09-23T10:00:00Z'));
      mocks.cleanup.getCalendarCounts.mockResolvedValue([
        { monthDay: 923, assetCount: 4 },
        { monthDay: 922, assetCount: 1 },
      ]);
      mocks.cleanup.getDayReviews.mockResolvedValue([
        { monthDay: 922, reviewedAt: new Date('2026-09-22T09:00:00Z') },
        { monthDay: 101, reviewedAt: new Date('2026-09-23T09:00:00Z') },
      ]);
      const res = await sut.getCalendar(authStub.user1, 'UTC');
      expect(res.days).toHaveLength(366);
      expect(res.days.find((d) => d.monthDay === 923)).toEqual({ monthDay: 923, assetCount: 4, reviewedAt: null });
      expect(res.days.find((d) => d.monthDay === 922)!.reviewedAt).toBe('2026-09-22T09:00:00.000Z');
      expect(res.daysReviewed).toBe(1); // 101 has no photos -> not counted
      expect(res.streak).toBe(2);
      vi.useRealTimers();
    });
  });

  describe('handleQualityAnalysis', () => {
    it('skips when there is no preview yet', async () => {
      mocks.cleanup.getForQualityAnalysis.mockResolvedValue({
        id: 'a',
        ownerId: 'u',
        type: 'IMAGE',
        originalFileName: 'a.jpg',
        visibility: AssetVisibility.Timeline,
        deletedAt: null,
        previewPath: null,
        make: null,
        model: null,
        width: 100,
        height: 100,
      } as never);
      await expect(sut.handleQualityAnalysis({ id: 'a' })).resolves.toBe(JobStatus.Skipped);
      expect(mocks.cleanup.upsertQuality).not.toHaveBeenCalled();
    });
    it('skips missing and trashed assets', async () => {
      mocks.cleanup.getForQualityAnalysis.mockResolvedValue(undefined);
      await expect(sut.handleQualityAnalysis({ id: 'a' })).resolves.toBe(JobStatus.Skipped);
      mocks.cleanup.getForQualityAnalysis.mockResolvedValue({ deletedAt: new Date() } as never);
      await expect(sut.handleQualityAnalysis({ id: 'a' })).resolves.toBe(JobStatus.Skipped);
    });
    it('writes only the screenshot flag for videos', async () => {
      mocks.cleanup.getForQualityAnalysis.mockResolvedValue({
        id: 'v',
        ownerId: 'u',
        type: 'VIDEO',
        originalFileName: 'Screen Recording 1.mov',
        visibility: AssetVisibility.Timeline,
        deletedAt: null,
        previewPath: '/p.jpg',
        make: null,
        model: null,
        width: 1,
        height: 1,
      } as never);
      await sut.handleQualityAnalysis({ id: 'v' });
      expect(mocks.cleanup.upsertQuality).toHaveBeenCalledWith(
        expect.objectContaining({ isScreenshot: true, sharpness: null, brightness: null }),
      );
    });
    it('scores an image from its preview and cleans up the temp file', async () => {
      const cleanup = vi.fn();
      vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockResolvedValue({ localPath: '/tmp/x', cleanup });
      const px = new Uint8Array(25);
      px[12] = 255;
      vi.mocked(readGreyscalePixels).mockResolvedValue({ data: Buffer.from(px), width: 5, height: 5 });
      mocks.cleanup.getForQualityAnalysis.mockResolvedValue({
        id: 'a',
        ownerId: 'u',
        type: 'IMAGE',
        originalFileName: 'a.jpg',
        visibility: AssetVisibility.Timeline,
        deletedAt: null,
        previewPath: 'upload/p.jpg',
        make: 'x',
        model: 'y',
        width: 1,
        height: 1,
      } as never);
      await expect(sut.handleQualityAnalysis({ id: 'a' })).resolves.toBe(JobStatus.Success);
      expect(vi.mocked(readGreyscalePixels)).toHaveBeenCalledWith('/tmp/x', 512);
      expect(mocks.cleanup.upsertQuality).toHaveBeenCalledWith(
        expect.objectContaining({
          assetId: 'a',
          isScreenshot: false,
          version: CLEANUP_QUALITY_VERSION,
          screenshotVersion: CLEANUP_SCREENSHOT_VERSION,
          sharpness: expect.any(Number),
          brightness: expect.any(Number),
        }),
      );
      expect(cleanup).toHaveBeenCalled();
    });
    it('records null scores and does not throw when decoding fails, and always cleans up', async () => {
      const cleanup = vi.fn();
      vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockResolvedValue({ localPath: '/tmp/x', cleanup });
      vi.mocked(readGreyscalePixels).mockRejectedValue(new Error('corrupt'));
      mocks.cleanup.getForQualityAnalysis.mockResolvedValue({
        id: 'a',
        ownerId: 'u',
        type: 'IMAGE',
        originalFileName: 'a.jpg',
        visibility: AssetVisibility.Timeline,
        deletedAt: null,
        previewPath: 'upload/p.jpg',
        make: 'x',
        model: 'y',
        width: 1,
        height: 1,
      } as never);
      await expect(sut.handleQualityAnalysis({ id: 'a' })).resolves.toBe(JobStatus.Success);
      expect(mocks.cleanup.upsertQuality).toHaveBeenCalledWith(expect.objectContaining({ sharpness: null }));
      expect(cleanup).toHaveBeenCalled();
    });
    // The job has no retry, so a throw here would leave the asset unanalysed for good and hold the "analysed"
    // figure below 100.
    it('records null scores when the preview cannot be fetched', async () => {
      vi.spyOn((sut as any).backendMedia, 'ensureLocalFile').mockRejectedValue(new Error('NoSuchKey'));
      mocks.cleanup.getForQualityAnalysis.mockResolvedValue({
        id: 'a',
        ownerId: 'u',
        type: 'IMAGE',
        originalFileName: 'a.jpg',
        visibility: AssetVisibility.Timeline,
        deletedAt: null,
        previewPath: 'upload/p.jpg',
        make: 'x',
        model: 'y',
        width: 1,
        height: 1,
      } as never);
      await expect(sut.handleQualityAnalysis({ id: 'a' })).resolves.toBe(JobStatus.Success);
      expect(mocks.cleanup.upsertQuality).toHaveBeenCalledWith(
        expect.objectContaining({
          assetId: 'a',
          version: CLEANUP_QUALITY_VERSION,
          screenshotVersion: CLEANUP_SCREENSHOT_VERSION,
          sharpness: null,
          brightness: null,
        }),
      );
    });

    describe('staleOnly (the "Missing" run and the re-run after a version bump)', () => {
      it('skips a row whose versions are both current, reading nothing', async () => {
        const ensureLocalFile = stagePreview(sut);
        analysedImage(mocks, { version: CLEANUP_QUALITY_VERSION, screenshotVersion: CLEANUP_SCREENSHOT_VERSION });
        await expect(sut.handleQualityAnalysis({ id: 'a', staleOnly: true })).resolves.toBe(JobStatus.Skipped);
        expect(ensureLocalFile).not.toHaveBeenCalled();
        expect(mocks.cleanup.upsertQuality).not.toHaveBeenCalled();
        expect(mocks.cleanup.updateQualityScreenshot).not.toHaveBeenCalled();
      });

      it('re-stamps only the screenshot flag, without reading the preview, when only that version is stale', async () => {
        const ensureLocalFile = stagePreview(sut);
        analysedImage(mocks, { version: CLEANUP_QUALITY_VERSION, screenshotVersion: CLEANUP_SCREENSHOT_VERSION - 1 });
        await expect(sut.handleQualityAnalysis({ id: 'a', staleOnly: true })).resolves.toBe(JobStatus.Success);
        expect(ensureLocalFile).not.toHaveBeenCalled();
        expect(mocks.cleanup.upsertQuality).not.toHaveBeenCalled();
        expect(mocks.cleanup.updateQualityScreenshot).toHaveBeenCalledWith({
          assetId: 'a',
          isScreenshot: true,
          screenshotVersion: CLEANUP_SCREENSHOT_VERSION,
        });
      });

      it.each([
        [
          'the pixel version is stale',
          { version: CLEANUP_QUALITY_VERSION - 1, screenshotVersion: CLEANUP_SCREENSHOT_VERSION },
        ],
        [
          'both versions are stale',
          { version: CLEANUP_QUALITY_VERSION - 1, screenshotVersion: CLEANUP_SCREENSHOT_VERSION - 1 },
        ],
        ['the asset was never analysed', { version: null, screenshotVersion: null, analysed: false }],
        [
          '"All" cleared its stamp',
          { version: CLEANUP_QUALITY_VERSION, screenshotVersion: CLEANUP_SCREENSHOT_VERSION - 1, analysed: false },
        ],
      ])('analyses in full and stamps both versions when %s', async (_, stored) => {
        const ensureLocalFile = stagePreview(sut);
        analysedImage(mocks, stored);
        await expect(sut.handleQualityAnalysis({ id: 'a', staleOnly: true })).resolves.toBe(JobStatus.Success);
        expect(ensureLocalFile).toHaveBeenCalled();
        expect(mocks.cleanup.updateQualityScreenshot).not.toHaveBeenCalled();
        expect(mocks.cleanup.upsertQuality).toHaveBeenCalledWith(
          expect.objectContaining({
            isScreenshot: true,
            version: CLEANUP_QUALITY_VERSION,
            screenshotVersion: CLEANUP_SCREENSHOT_VERSION,
            sharpness: expect.any(Number),
          }),
        );
      });

      // The thumbnail chain passes no staleOnly: its preview is new, so current versions say nothing.
      it('analyses a current row in full without staleOnly', async () => {
        const ensureLocalFile = stagePreview(sut);
        analysedImage(mocks, { version: CLEANUP_QUALITY_VERSION, screenshotVersion: CLEANUP_SCREENSHOT_VERSION });
        await expect(sut.handleQualityAnalysis({ id: 'a' })).resolves.toBe(JobStatus.Success);
        expect(ensureLocalFile).toHaveBeenCalled();
        expect(mocks.cleanup.upsertQuality).toHaveBeenCalled();
      });
    });
  });

  describe('onBootstrap', () => {
    beforeEach(() => {
      mocks.database.withLock.mockImplementation(async (_lock, fn) => fn());
      mocks.job.searchJobs.mockResolvedValue([]);
    });

    it('queues the stale-only re-run once when a row is out of date', async () => {
      mocks.cleanup.hasStaleQualityAnalysis.mockResolvedValue(true);
      await sut.onBootstrap();
      expect(mocks.database.withLock).toHaveBeenCalledWith(DatabaseLock.CleanupQualityRerun, expect.any(Function));
      expect(mocks.job.queue).toHaveBeenCalledTimes(1);
      expect(mocks.job.queue).toHaveBeenCalledWith({
        name: JobName.AssetAnalyzeQualityQueueAll,
        data: { force: false },
      });
    });

    it('queues nothing when every row is current', async () => {
      mocks.cleanup.hasStaleQualityAnalysis.mockResolvedValue(false);
      await sut.onBootstrap();
      expect(mocks.job.searchJobs).not.toHaveBeenCalled();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });

    it('queues nothing when a queue-all run is already pending (another replica, or an admin)', async () => {
      mocks.cleanup.hasStaleQualityAnalysis.mockResolvedValue(true);
      mocks.job.searchJobs.mockResolvedValue([
        { id: '1', name: JobName.AssetAnalyzeQualityQueueAll, timestamp: 0, data: { force: false } },
      ]);
      await sut.onBootstrap();
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });
  });

  describe('onJobSuccess', () => {
    const analyse = { name: JobName.AssetAnalyzeQuality, data: expect.objectContaining({ id: 'a' }) };

    // Every thumbnail run gives the asset a fresh preview: an upload, but also a copy, a regeneration and the
    // nightly run for missing thumbnails. Gating on upload/notify left the latter unanalysed for good.
    it('queues quality analysis after every successful or skipped thumbnail run', async () => {
      for (const data of [{ id: 'a', source: 'upload' }, { id: 'a', notify: true }, { id: 'a' }]) {
        mocks.job.queue.mockClear();
        await sut.onJobSuccess({ job: thumbnails(data), response: JobStatus.Success });
        expect(mocks.job.queue).toHaveBeenCalledWith(analyse);
      }
      mocks.job.queue.mockClear();
      await sut.onJobSuccess({ job: thumbnails({ id: 'a' }), response: JobStatus.Skipped });
      expect(mocks.job.queue).toHaveBeenCalledWith(analyse);
    });

    it('ignores failed thumbnail runs and other jobs', async () => {
      await sut.onJobSuccess({ job: thumbnails({ id: 'a' }), response: JobStatus.Failed });
      await sut.onJobSuccess({
        job: { name: JobName.AssetExtractMetadata, data: { id: 'a', source: 'upload' } } as never,
        response: JobStatus.Success,
      });
      expect(mocks.job.queue).not.toHaveBeenCalled();
    });
  });

  describe('handleQualityQueueAll', () => {
    it('queues stale-only analyses without force, and resets nothing', async () => {
      mocks.cleanup.streamAssetsForQualityAnalysis.mockReturnValue(
        (function* () {
          yield { id: 'a' };
        })() as never,
      );
      await sut.handleQualityQueueAll({ force: false });
      expect(mocks.cleanup.resetQualityAnalyzedAt).not.toHaveBeenCalled();
      expect(mocks.cleanup.streamAssetsForQualityAnalysis).toHaveBeenCalledWith(false);
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetAnalyzeQuality, data: { id: 'a', staleOnly: true } },
      ]);
    });

    it('queues in batches and resets on force', async () => {
      mocks.cleanup.streamAssetsForQualityAnalysis.mockReturnValue(
        (function* () {
          yield { id: 'a' };
          yield { id: 'b' };
        })() as never,
      );
      await sut.handleQualityQueueAll({ force: true });
      expect(mocks.cleanup.resetQualityAnalyzedAt).toHaveBeenCalled();
      expect(mocks.job.queueAll).toHaveBeenCalledWith([
        { name: JobName.AssetAnalyzeQuality, data: { id: 'a' } },
        { name: JobName.AssetAnalyzeQuality, data: { id: 'b' } },
      ]);
    });
  });

  describe('getQueueCount', () => {
    it('reports analysedPercent for blurry and screenshots only', async () => {
      mocks.cleanup.countQueue.mockResolvedValue({ count: 3, bytes: 30 });
      mocks.cleanup.getAnalysedPercent.mockResolvedValue(72);
      await expect(sut.getQueueCount(authStub.user1, 'blurry', {})).resolves.toEqual({
        count: 3,
        bytes: 30,
        analysedPercent: 72,
      });
      mocks.cleanup.countDuplicates.mockResolvedValue({ count: 1, bytes: 5 });
      await expect(sut.getQueueCount(authStub.user1, 'duplicates', {})).resolves.toEqual({ count: 1, bytes: 5 });
    });
  });

  describe('getQueue("bursts")', () => {
    const t0 = new Date('2024-01-01T00:00:00.000Z');
    const at = (ms: number) => new Date(t0.getTime() + ms);

    const burstRow = (id: string, localDateTime: Date, over: Partial<BurstRow> = {}): BurstRow => ({
      id,
      localDateTime,
      cursorT: localDateTime.toISOString(),
      autoStackId: null,
      sharpness: 0,
      fileSize: 100,
      ...over,
    });

    it('groups a burstId run without a CLIP check and a timeWindow run that passes it', async () => {
      // burstId group: same autoStackId, no CLIP check needed.
      const g1a = burstRow('g1a', at(0), { autoStackId: 'stack1', sharpness: 10, fileSize: 100 });
      const g1b = burstRow('g1b', at(1000), { autoStackId: 'stack1', sharpness: 20, fileSize: 50 });
      // timeWindow group: no autoStackId, must pass the CLIP check.
      const g2a = burstRow('g2a', at(4000), { sharpness: 5, fileSize: 200 });
      const g2b = burstRow('g2b', at(5000), { sharpness: 15, fileSize: 80 });
      // lone row: never forms a group (groupBursts drops singletons).
      const lone = burstRow('lone', at(15_000));

      const rows = [g1a, g1b, g2a, g2b, lone];
      mocks.cleanup.getBurstWindow.mockResolvedValueOnce(rows);
      mocks.cleanup.getBurstClipDistances.mockResolvedValue(
        new Map<string, number>([
          [g2a.id, 0],
          [g2b.id, 0.05],
        ]),
      );
      hydrateFromRows(mocks, rows);

      const res = await sut.getQueue(authStub.user1, 'bursts', {});

      expect(mocks.cleanup.getBurstClipDistances).toHaveBeenCalledWith([[g2a.id, g2b.id]]);
      expect(res.groups).toHaveLength(2);
      expect(res.groups[0]).toMatchObject({ groupId: 'g1a', source: 'burstId', suggestedKeepId: 'g1b' });
      expect(res.groups[0].assets.map((a) => a.id)).toEqual(['g1a', 'g1b']);
      expect(res.groups[1]).toMatchObject({ groupId: 'g2a', source: 'timeWindow', suggestedKeepId: 'g2b' });
      expect(res.groups[1].assets.map((a) => a.id)).toEqual(['g2a', 'g2b']);
      expect(res.nextCursor).toBeNull();
    });

    it('drops a timeWindow group with a distance over the threshold or a missing embedding', async () => {
      const a = burstRow('a', at(0), { sharpness: 5 });
      const b = burstRow('b', at(1000), { sharpness: 15 });
      const c = burstRow('c', at(4000), { sharpness: 5 });
      const d = burstRow('d', at(5000), { sharpness: 15 });

      const rows = [a, b, c, d];
      mocks.cleanup.getBurstWindow.mockResolvedValueOnce(rows);
      // group [a, b] fails: b's distance is over the max. group [c, d] fails: d has no embedding at all.
      mocks.cleanup.getBurstClipDistances.mockResolvedValue(
        new Map<string, number>([
          [a.id, 0],
          [b.id, 0.5],
          [c.id, 0],
        ]),
      );
      hydrateFromRows(mocks, rows);

      const res = await sut.getQueue(authStub.user1, 'bursts', {});

      expect(res.groups).toHaveLength(0);
      expect(res.nextCursor).toBeNull();
    });

    it('extends a group split across the window boundary and stops at the limit', async () => {
      const rows: BurstRow[] = [];
      for (let i = 0; i < CLEANUP_BURST_WINDOW; i++) {
        rows.push(burstRow(`w${i}`, at(i), { sharpness: i }));
      }
      const continuation = [
        burstRow('c0', at(CLEANUP_BURST_WINDOW), { sharpness: 9999 }),
        burstRow('c1', at(CLEANUP_BURST_WINDOW + 1), { sharpness: 1 }),
      ];

      mocks.cleanup.getBurstWindow.mockResolvedValueOnce(rows).mockResolvedValueOnce(continuation);
      mocks.cleanup.getBurstClipDistances.mockImplementation((groups: string[][]) => {
        const map = new Map<string, number>();
        for (const group of groups) {
          for (const id of group) {
            map.set(id, 0);
          }
        }
        return Promise.resolve(map);
      });
      hydrateFromRows(mocks, [...rows, ...continuation]);

      const res = await sut.getQueue(authStub.user1, 'bursts', { limit: 1 });

      expect(mocks.cleanup.getBurstWindow).toHaveBeenCalledTimes(2);
      expect(res.groups).toHaveLength(1);
      expect(res.groups[0].assets).toHaveLength(CLEANUP_BURST_WINDOW + continuation.length);
      expect(res.groups[0].assets.at(-1)!.id).toBe('c1');
      expect(res.nextCursor).not.toBeNull();
      // nextCursor must encode the last CONSUMED row — the very last row of the (extended) group
      // that filled the limit, i.e. the continuation's last row, not some earlier window boundary.
      const decoded = decodeCursor(res.nextCursor!);
      const lastRow = continuation.at(-1)!;
      expect(decoded.v).toEqual([lastRow.localDateTime.toISOString(), lastRow.id]);
    });

    it('continues to a second window when the first yields no valid groups', async () => {
      // Window 1: CLEANUP_BURST_WINDOW singleton rows, each 3s apart — every gap exceeds
      // CLEANUP_BURST_GAP_MS, so groupBursts never groups any of them (every "group" has length 1
      // and is dropped). This also makes the window exactly full, so fetchBurstWindow probes ahead.
      const window1: BurstRow[] = [];
      for (let i = 0; i < CLEANUP_BURST_WINDOW; i++) {
        window1.push(burstRow(`s${i}`, at(i * 3000)));
      }
      const lastWindow1Time = window1.at(-1)!.localDateTime.getTime();
      // The extension probe returns everything after window 1: a lone row far enough past window 1's
      // last row that fetchBurstWindow finds a real gap (reachedEnd: false) without folding it into
      // window 1, then an actual burst pair.
      const probe = burstRow('probe', new Date(lastWindow1Time + 100_000));
      const f = burstRow('f', new Date(lastWindow1Time + 200_000), { autoStackId: 'stack1', sharpness: 5 });
      const g = burstRow('g', new Date(lastWindow1Time + 201_000), { autoStackId: 'stack1', sharpness: 15 });

      mocks.cleanup.getBurstWindow.mockResolvedValueOnce(window1).mockResolvedValueOnce([probe, f, g]);
      hydrateFromRows(mocks, [...window1, f, g]);

      const res = await sut.getQueue(authStub.user1, 'bursts', {});

      // The probe's rows are exactly the next window, so they are reused rather than fetched again.
      expect(mocks.cleanup.getBurstWindow).toHaveBeenCalledTimes(2);
      expect(res.groups).toHaveLength(1);
      expect(res.groups[0].assets.map((a) => a.id)).toEqual(['f', 'g']);
      expect(res.nextCursor).toBeNull();
    });

    it('reuses a full extension probe as the next window and keeps paging from its end', async () => {
      // Window 1 and the probe are both full windows of singletons 3 s apart; the probe starts after
      // a real gap, so it becomes window 2 as-is and paging continues after ITS last row.
      const window1: BurstRow[] = [];
      const window2: BurstRow[] = [];
      for (let i = 0; i < CLEANUP_BURST_WINDOW; i++) {
        window1.push(burstRow(`a${i}`, at(i * 3000)));
        window2.push(burstRow(`b${i}`, at((CLEANUP_BURST_WINDOW + i) * 3000)));
      }
      const end = window2.at(-1)!.localDateTime.getTime();
      const f = burstRow('f', new Date(end + 100_000), { autoStackId: 'stack1', sharpness: 5 });
      const g = burstRow('g', new Date(end + 101_000), { autoStackId: 'stack1', sharpness: 15 });

      mocks.cleanup.getBurstWindow
        .mockResolvedValueOnce(window1)
        .mockResolvedValueOnce(window2)
        .mockResolvedValueOnce([f, g]);
      hydrateFromRows(mocks, [...window1, ...window2, f, g]);

      const res = await sut.getQueue(authStub.user1, 'bursts', {});

      expect(mocks.cleanup.getBurstWindow).toHaveBeenCalledTimes(3);
      const lastOfWindow2 = window2.at(-1)!;
      expect(mocks.cleanup.getBurstWindow).toHaveBeenNthCalledWith(
        3,
        authStub.user1.user.id,
        {
          afterLocalDateTime: lastOfWindow2.cursorT,
          afterId: lastOfWindow2.id,
          limit: CLEANUP_BURST_WINDOW,
        },
        privateViewer(authStub.user1),
      );
      expect(res.groups.map((group) => group.assets.map((a) => a.id))).toEqual([['f', 'g']]);
    });

    it('caps the extension loop so a run with no gap cannot read the whole library into one page', async () => {
      // Every window is full and continues the previous one 1 ms later — no gap ever appears.
      let next = 0;
      const fullWindow = () =>
        Array.from({ length: CLEANUP_BURST_WINDOW }, () => {
          const i = next++;
          return burstRow(`r${i}`, at(i), { autoStackId: 'endless' });
        });
      mocks.cleanup.getBurstWindow.mockImplementation(() => Promise.resolve(fullWindow()));
      mocks.cleanup.getCleanupAssets.mockImplementation((_userId: string, ids: string[]) =>
        Promise.resolve(ids.map((id) => toCleanupRow(burstRow(id, at(Number(id.slice(1))))))),
      );

      const res = await sut.getQueue(authStub.user1, 'bursts', { limit: 1 });

      // 1 initial window + CLEANUP_BURST_MAX_EXTENSIONS extensions, then the page is cut.
      expect(mocks.cleanup.getBurstWindow).toHaveBeenCalledTimes(1 + CLEANUP_BURST_MAX_EXTENSIONS);
      expect(res.groups).toHaveLength(1);
      expect(res.groups[0].assets).toHaveLength(CLEANUP_BURST_WINDOW * (1 + CLEANUP_BURST_MAX_EXTENSIONS));
      expect(res.nextCursor).not.toBeNull();
    });

    describe('window cap per page', () => {
      it('returns an empty page with a cursor once the cap is reached in a library with no bursts', async () => {
        const library = Array.from(
          { length: (CLEANUP_BURST_MAX_WINDOWS_PER_PAGE + 3) * CLEANUP_BURST_WINDOW },
          (_, i) => burstRow(uuidAt(i), at(i * 3000)),
        );
        serveBurstLibrary(mocks, library);

        const res = await sut.getQueue(authStub.user1, 'bursts', {});

        expect(mocks.cleanup.getBurstWindow).toHaveBeenCalledTimes(CLEANUP_BURST_MAX_WINDOWS_PER_PAGE);
        expect(res.groups).toEqual([]);
        expect(res.nextCursor).not.toBeNull();
        // Probes are reused as the next window, so N queries cover N - 1 fully processed windows.
        const lastScanned = library[(CLEANUP_BURST_MAX_WINDOWS_PER_PAGE - 1) * CLEANUP_BURST_WINDOW - 1];
        expect(decodeCursor(res.nextCursor!).v).toEqual([lastScanned.cursorT, lastScanned.id]);
        expect(mocks.cleanup.getCleanupAssets).not.toHaveBeenCalled();
      });

      it('pages through a sparse library across the cap without losing or repeating a group', async () => {
        const W = CLEANUP_BURST_WINDOW;
        const M = CLEANUP_BURST_MAX_WINDOWS_PER_PAGE;
        const size = (2 * M + 3) * W;
        // Pairs 1 s apart among singletons 3 s apart; one pair straddles the first page's cap boundary.
        const pairStarts = new Set([10, (M - 1) * W - 1, (M - 1) * W + 5, 2 * M * W + 100, size - 2]);
        const library: BurstRow[] = [];
        let time = 0;
        for (let i = 0; i < size; i++) {
          const second = pairStarts.has(i - 1);
          time += i === 0 ? 0 : second ? 1000 : 3000;
          const stack = pairStarts.has(i) ? `stack-${i}` : second ? `stack-${i - 1}` : null;
          library.push(burstRow(uuidAt(i), at(time), { autoStackId: stack }));
        }
        serveBurstLibrary(mocks, library);
        hydrateFromRows(mocks, library);
        const expected = [...pairStarts].toSorted((a, b) => a - b).map((i) => [uuidAt(i), uuidAt(i + 1)]);

        const seen: string[][] = [];
        const queriesPerPage: number[] = [];
        let emptyPagesWithCursor = 0;
        let nextCursor: string | undefined;
        for (let page = 0; page < 50; page++) {
          mocks.cleanup.getBurstWindow.mockClear();
          const res = await sut.getQueue(authStub.user1, 'bursts', { cursor: nextCursor, limit: 100 });
          queriesPerPage.push(mocks.cleanup.getBurstWindow.mock.calls.length);
          seen.push(...res.groups.map((group) => group.assets.map((asset) => asset.id)));
          if (res.groups.length === 0 && res.nextCursor) {
            emptyPagesWithCursor++;
          }
          if (!res.nextCursor) {
            break;
          }
          nextCursor = res.nextCursor;
        }

        expect(seen).toEqual(expected);
        expect(queriesPerPage.length).toBeGreaterThan(2);
        expect(emptyPagesWithCursor).toBeGreaterThan(0);
        for (const queries of queriesPerPage) {
          expect(queries).toBeLessThanOrEqual(M + CLEANUP_BURST_MAX_EXTENSIONS);
        }
      });
    });

    it('drops an extension row that repeats the cursor row', async () => {
      const rows: BurstRow[] = [];
      for (let i = 0; i < CLEANUP_BURST_WINDOW; i++) {
        rows.push(burstRow(`w${i}`, at(i * 3000)));
      }
      const last = rows.at(-1)!;
      // A cursor that lost precision re-admits the boundary row; it must not be appended twice.
      const f = burstRow('f', new Date(last.localDateTime.getTime() + 500), { autoStackId: null });
      mocks.cleanup.getBurstWindow.mockResolvedValueOnce(rows).mockResolvedValueOnce([last, f]);
      mocks.cleanup.getBurstClipDistances.mockResolvedValue(
        new Map<string, number>([
          [last.id, 0],
          [f.id, 0],
        ]),
      );
      hydrateFromRows(mocks, [...rows, f]);

      const res = await sut.getQueue(authStub.user1, 'bursts', {});

      expect(res.groups).toHaveLength(1);
      expect(res.groups[0].assets.map((a) => a.id)).toEqual([last.id, 'f']);
    });

    it('passes a microsecond cursor through to the repository unchanged', async () => {
      mocks.cleanup.getBurstWindow.mockResolvedValue([]);
      await sut.getQueue(authStub.user1, 'bursts', { cursor: cursor(['2024-01-01T00:00:00.123456Z', uuidAt(1)]) });
      expect(mocks.cleanup.getBurstWindow).toHaveBeenCalledWith(
        authStub.user1.user.id,
        {
          afterLocalDateTime: '2024-01-01T00:00:00.123456Z',
          afterId: uuidAt(1),
          limit: CLEANUP_BURST_WINDOW,
        },
        privateViewer(authStub.user1),
      );
    });

    it('drops a member missing from hydration and drops a group left with fewer than 2 members', async () => {
      const a = burstRow('a', at(0), { autoStackId: 'stack1', sharpness: 5 });
      const b = burstRow('b', at(1000), { autoStackId: 'stack1', sharpness: 15 });
      const c = burstRow('c', at(2000), { autoStackId: 'stack1', sharpness: 25 });
      const d = burstRow('d', at(50_000), { autoStackId: 'stack2', sharpness: 1 });
      const e = burstRow('e', at(51_000), { autoStackId: 'stack2', sharpness: 2 });

      const rows = [a, b, c, d, e];
      mocks.cleanup.getBurstWindow.mockResolvedValueOnce(rows);
      // 'b' vanishes from the a/b/c group (2 members survive, kept). 'd' vanishes from the d/e group
      // (1 member survives, the whole group is dropped) — simulating a concurrent trash/restore
      // between grouping and hydration.
      mocks.cleanup.getCleanupAssets.mockResolvedValue([toCleanupRow(a), toCleanupRow(c), toCleanupRow(e)]);

      const res = await sut.getQueue(authStub.user1, 'bursts', {});

      expect(res.groups).toHaveLength(1);
      expect(res.groups[0].groupId).toBe('a');
      expect(res.groups[0].assets.map((x) => x.id)).toEqual(['a', 'c']);
    });

    describe('cursor validation', () => {
      it('rejects a bursts cursor with the wrong shape', async () => {
        await expect(sut.getQueue(authStub.user1, 'bursts', { cursor: cursor(['only-one']) })).rejects.toThrow(
          BadRequestException,
        );
        await expect(sut.getQueue(authStub.user1, 'bursts', { cursor: cursor([123, 'id']) })).rejects.toThrow(
          BadRequestException,
        );
        await expect(sut.getQueue(authStub.user1, 'bursts', { cursor: cursor(['not-a-date', 'id']) })).rejects.toThrow(
          BadRequestException,
        );
        await expect(
          sut.getQueue(authStub.user1, 'bursts', { cursor: cursor(['2024-01-01T00:00:00.000Z', 42]) }),
        ).rejects.toThrow(BadRequestException);
      });

      it('rejects a space_hogs cursor with the wrong shape', async () => {
        await expect(
          sut.getQueue(authStub.user1, 'space_hogs', { cursor: cursor(['not-a-number', 'id']) }),
        ).rejects.toThrow(BadRequestException);
        await expect(sut.getQueue(authStub.user1, 'space_hogs', { cursor: cursor([123]) })).rejects.toThrow(
          BadRequestException,
        );
      });

      it('rejects a screenshots/blurry cursor with the wrong shape', async () => {
        await expect(sut.getQueue(authStub.user1, 'screenshots', { cursor: cursor([123, 'id']) })).rejects.toThrow(
          BadRequestException,
        );
        await expect(sut.getQueue(authStub.user1, 'blurry', { cursor: cursor(['id-only']) })).rejects.toThrow(
          BadRequestException,
        );
      });

      it('rejects a cursor with an impossible date instead of passing it to SQL', async () => {
        for (const queue of ['bursts', 'screenshots', 'blurry'] as const) {
          await expect(
            sut.getQueue(authStub.user1, queue, { cursor: cursor(['2024-02-30T00:00:00Z', uuidAt(1)]) }),
          ).rejects.toThrow(BadRequestException);
        }
        expect(mocks.cleanup.getBurstWindow).not.toHaveBeenCalled();
        expect(mocks.cleanup.getScreenshots).not.toHaveBeenCalled();
        expect(mocks.cleanup.getBlurry).not.toHaveBeenCalled();
      });

      it('rejects a cursor whose id is not a UUID instead of passing it to SQL', async () => {
        for (const queue of ['bursts', 'screenshots', 'blurry'] as const) {
          await expect(
            sut.getQueue(authStub.user1, queue, { cursor: cursor(['2024-01-01T00:00:00Z', 'not-a-uuid']) }),
          ).rejects.toThrow(BadRequestException);
        }
        await expect(
          sut.getQueue(authStub.user1, 'space_hogs', { cursor: cursor([1000, 'not-a-uuid']) }),
        ).rejects.toThrow(BadRequestException);
        expect(mocks.cleanup.getBurstWindow).not.toHaveBeenCalled();
        expect(mocks.cleanup.getScreenshots).not.toHaveBeenCalled();
        expect(mocks.cleanup.getBlurry).not.toHaveBeenCalled();
        expect(mocks.cleanup.getSpaceHogs).not.toHaveBeenCalled();
      });

      it.each([-1, 1.5, Number.MAX_SAFE_INTEGER + 2])(
        'rejects a space_hogs cursor with size %s instead of passing it to SQL',
        async (size) => {
          await expect(
            sut.getQueue(authStub.user1, 'space_hogs', { cursor: cursor([size, uuidAt(1)]) }),
          ).rejects.toThrow(BadRequestException);
          expect(mocks.cleanup.getSpaceHogs).not.toHaveBeenCalled();
        },
      );

      it('accepts a well-formed space_hogs cursor, including size 0', async () => {
        mocks.cleanup.getSpaceHogs.mockResolvedValue({ items: [], next: null });
        for (const size of [0, 104_857_600]) {
          await sut.getQueue(authStub.user1, 'space_hogs', { cursor: cursor([size, uuidAt(1)]) });
          expect(mocks.cleanup.getSpaceHogs).toHaveBeenLastCalledWith(
            authStub.user1.user.id,
            expect.objectContaining({ cursor: { v: [size, uuidAt(1)] } }),
            privateViewer(authStub.user1),
          );
        }
      });
    });
  });
});
