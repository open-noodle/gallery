import { Duration } from 'luxon';
import { mkdtemp, readFile, rm, unlink } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DiskStorageBackend } from 'src/backends/disk-storage.backend.js';
import { JOBS_ASSET_PAGINATION_SIZE } from 'src/constants.js';
import { StorageCore } from 'src/cores/storage.core.js';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import { AssetType, JobName, JobStatus, LogLevel, SourceType, StorageFolder } from 'src/enum.js';
import type { VideoFaceChanges, VideoFaceRepository } from 'src/gallery/repositories/video-face.repository.js';
import type { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { rerunIfMoved } from 'src/gallery/utils/rerun-if-moved.js';
import { recountSpacePeopleAfter } from 'src/gallery/utils/space-person-recount.js';
import { getRelativeNestedPath } from 'src/gallery/utils/storage-keys.js';
import {
  FaceTracker,
  VIDEO_FACE_LOW_SCORE,
  VIDEO_FACE_SAMPLER_VERSION,
  absorbedFaces,
  acceptTrack,
  findAgainAll,
  isSharpenTimeFor,
  matchExistingFaces,
  mergeDetections,
  mergeSeenApart,
  parseEmbedding,
  planSampleTimes,
  planSharpenTimes,
  planTiles,
  sampleIntervalFor,
  serializeEmbedding,
  sightingQuality,
  trackEmbedding,
  unmergedPairs,
  withSighting,
  type Detection,
  type ExistingVideoFace,
  type FaceTrack,
  type UnmergedPair,
} from 'src/gallery/utils/video-faces.js';
import { VideoFrameReader } from 'src/gallery/utils/video-frames.js';
import { StorageBackend } from 'src/interfaces/storage-backend.interface.js';
import type { AssetRepository } from 'src/repositories/asset.repository.js';
import type { CryptoRepository } from 'src/repositories/crypto.repository.js';
import type { DatabaseRepository } from 'src/repositories/database.repository.js';
import type { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import type { JobRepository } from 'src/repositories/job.repository.js';
import type { LoggingRepository } from 'src/repositories/logging.repository.js';
import type { BoundingBox, MachineLearningRepository } from 'src/repositories/machine-learning.repository.js';
import type { MediaRepository } from 'src/repositories/media.repository.js';
import type { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import type { JobItem } from 'src/types.js';

type VideoFaceDetectorDependencies = {
  assetRepository: AssetRepository;
  cryptoRepository: CryptoRepository;
  databaseRepository: DatabaseRepository;
  faceIdentityRepository: FaceIdentityRepository;
  jobRepository: JobRepository;
  machineLearningRepository: MachineLearningRepository;
  mediaRepository: MediaRepository;
  sharedSpaceRepository: SharedSpaceRepository;
  videoFaceRepository: VideoFaceRepository;
  backendMedia: BackendMediaServer;
  logger: LoggingRepository;
  getConfig: (options: { withCache: boolean }) => Promise<SystemConfig>;
  frames?: VideoFrameReader;
};

type FacialRecognition = SystemConfig['machineLearning']['facialRecognition'];

type VideoForFaces = NonNullable<Awaited<ReturnType<VideoFaceRepository['getForDetect']>>>;

/** Where a video's best frames live: one folder per video beside its thumbnails, so AssetDelete can find it. */
export const videoFaceFrameFolder = (asset: { id: string; ownerId: string }, backend: StorageBackend) => {
  const folderName = `${asset.id}_faces`;
  return backend instanceof DiskStorageBackend
    ? StorageCore.getNestedPath(StorageFolder.Thumbnails, asset.ownerId, folderName)
    : getRelativeNestedPath(StorageFolder.Thumbnails, asset.ownerId, folderName);
};

/**
A video sampled from at least this many frames logs its progress every 10%, as transcoding does: one this long can
hold a face detection slot for many minutes, and without it a busy job looks like a stuck one. Shorter videos log
only their start and finish, so a library of phone clips does not flood the log.
*/
const PROGRESS_MIN_FRAMES = 100;
const PROGRESS_STEP_PERCENT = 10;

/** Near-miss face pairs logged per video at debug level; a crowd scene could otherwise log hundreds. */
const UNMERGED_LOG_LIMIT = 20;

const humanDuration = (ms: number) =>
  Duration.fromMillis(Math.max(1000, Math.round(ms / 1000) * 1000))
    .rescale()
    .toHuman({ unitDisplay: 'narrow' });

const roundDistance = (value: number) => Math.round(value * 1000) / 1000;

const plural = (count: number, noun: string) => `${count} ${noun}${count === 1 ? '' : 's'}`;

const roundBox = ({ x1, y1, x2, y2 }: BoundingBox) => ({
  x1: Math.round(x1),
  y1: Math.round(y1),
  x2: Math.round(x2),
  y2: Math.round(y2),
});

// Plain class built once in BaseService, like BackendMediaServer: face detection for videos across the whole video
// (specs/2026-10-31-video-face-frames-design.md). PersonService.handleDetectFaces hands every asset to `detect` first;
// it returns undefined for anything it does not handle, and upstream's single-frame detection runs as before.
export class VideoFaceDetector {
  private frames: VideoFrameReader;

  constructor(private deps: VideoFaceDetectorDependencies) {
    this.frames = deps.frames ?? new VideoFrameReader();
  }

  /**
  Face detection's Missing job also queues the videos detected before this sampler was on, or by an older Gallery:
  a library is rescanned only when an admin asks for it, never just because the setting was turned on. Reset and
  Refresh already queue every asset.
  */
  async queueMissing(machineLearning: SystemConfig['machineLearning'], force?: boolean): Promise<void> {
    if (force !== false || !machineLearning.facialRecognition.video?.enabled) {
      return;
    }

    let jobs: JobItem[] = [];
    for await (const asset of this.deps.videoFaceRepository.streamUnsampled()) {
      jobs.push({ name: JobName.AssetDetectFaces, data: { id: asset.id } });
      if (!(jobs.length >= JOBS_ASSET_PAGINATION_SIZE)) {
        continue;
      }

      await this.deps.jobRepository.queueAll(jobs);
      jobs = [];
    }
    await this.deps.jobRepository.queueAll(jobs);
  }

  /**
  Whether recognition may start a new person from this face (PersonService.handleRecognizeFaces). With the
  `createPeople` setting off, a video face is not "core" evidence: it joins a person already found elsewhere, and
  otherwise stays unassigned, as a face on a hidden asset does.
  */
  async mayStartPerson(faceId: string, machineLearning: SystemConfig['machineLearning']): Promise<boolean> {
    const options = machineLearning.facialRecognition.video;
    if (!options?.enabled || options.createPeople) {
      return true;
    }
    return !(await this.deps.videoFaceRepository.isVideoFace(faceId));
  }

  /**
  Whether recognition may look at this face at all (PersonService.handleRecognizeFaces). A video face whose best
  detection score is under `minRecognitionScore` is left unassigned: the video detector keeps faces down to a 0.45
  score, and those small, blurry faces get embeddings close to each other whoever they belong to, so recognition chains
  them into people who do not exist. Photo faces, and faces with no scored sighting, are unaffected.
  */
  async mayRecognize(faceId: string, machineLearning: SystemConfig['machineLearning']): Promise<boolean> {
    const options = machineLearning.facialRecognition.video;
    const minScore = options?.minRecognitionScore ?? 0;
    if (!options?.enabled || minScore <= 0) {
      return true;
    }
    const score = await this.deps.videoFaceRepository.getBestSightingScore(faceId);
    return score === undefined || score >= minScore;
  }

  async detect(
    id: string,
    machineLearning: SystemConfig['machineLearning'],
    force?: boolean,
  ): Promise<JobStatus | undefined> {
    const { facialRecognition } = machineLearning;
    const options = facialRecognition.video;
    if (!options?.enabled) {
      return;
    }

    return rerunIfMoved(
      this.deps,
      () => this.deps.videoFaceRepository.getForDetect(id),
      (asset) => this.detectInVideo(asset, facialRecognition, options, force),
    );
  }

  private async detectInVideo(
    asset: VideoForFaces | undefined,
    facialRecognition: FacialRecognition,
    options: NonNullable<FacialRecognition['video']>,
    force?: boolean,
  ): Promise<JobStatus | undefined> {
    if (!asset || asset.type !== AssetType.Video) {
      return;
    }

    const { id } = asset;
    const { ffmpeg } = await this.deps.getConfig({ withCache: true });
    await using original = await this.deps.backendMedia.ensureLocalFile(asset.originalPath);
    const { format, videoStreams } = await this.deps.mediaRepository.probe(original.localPath);
    const videoStream = videoStreams[0];
    const start = asset.trimStart ?? 0;
    const end = asset.trimEnd ?? format.duration;
    if (!videoStream || !(end > start)) {
      this.deps.logger.warn(`Video ${id} has no readable video stream, detecting faces on its poster instead`);
      // Stamped all the same, so face detection's Missing job does not retry it on every run.
      await this.deps.videoFaceRepository.markSampled(id);
      return;
    }

    let cuts: number[] = [];
    if (options.sceneDetection) {
      try {
        cuts = await this.frames.findSceneCuts(original.localPath);
      } catch (error) {
        this.deps.logger.warn(`Scene detection failed for video ${id}, sampling at intervals only: ${error}`);
      }
    }
    const sampleInterval = sampleIntervalFor(end - start, options.sampleInterval);
    const times = planSampleTimes({ start, end, interval: sampleInterval, maxFrames: options.maxFrames, cuts });
    const interval = Math.max(sampleInterval, (end - start) / options.maxFrames);
    this.deps.logger.log(
      `Sampling ${times.length} frames across ${humanDuration((end - start) * 1000)} of video ${id} ` +
        `(about every ${Math.round(interval * 10) / 10}s, ${cuts.length} scene cuts` +
        `${options.tiledDetection ? ', tiled' : ''})`,
    );
    // Frames are searched at a lower score than photos; acceptTrack then keeps a person who was either confident once
    // or consistent across frames.
    const detectOptions = {
      ...facialRecognition,
      minScore: Math.min(facialRecognition.minScore, VIDEO_FACE_LOW_SCORE),
    };
    const startedAt = Date.now();
    // How alike two views in this video must be to be one person. Its own setting, so recognition can stay strict
    // without splitting people inside a video (issue 1306).
    const sameFaceDistance = options.maxDistance;

    const tempDir = await mkdtemp(join(tmpdir(), 'gallery-video-faces-'));
    try {
      const tracker = new FaceTracker(sameFaceDistance, facialRecognition.minScore);
      const framePaths = new Map<number, string>();
      let frameSize: { width: number; height: number } | undefined;

      const extract = async (index: number, t: number) => {
        const path = join(tempDir, `${index}.jpeg`);
        try {
          await this.frames.extractFrame(original.localPath, path, t, { ffmpeg, videoStream });
          return path;
        } catch (error) {
          this.deps.logger.debug(`Could not extract frame at ${t}s of video ${id}: ${error}`);
          return;
        }
      };
      // A move to S3 or the storage template does not wait for this job. Without the frames that are left, someone who is
      // in the video would be missing for good: stop, and start again where it is now.
      const failIfGone = async () => {
        if (!(await this.deps.backendMedia.exists(original.localPath))) {
          throw new Error(`The file of video ${id} is gone from ${original.localPath}`);
        }
      };
      const detectionsIn = async (path: string, size: { width: number; height: number }) => {
        const faces = await this.detectInFrame(path, size, detectOptions, options.tiledDetection);
        const detections: Detection[] = [];
        for (const { boundingBox, embedding, score } of faces) {
          const sharpness = await this.frames.measureSharpness(path, boundingBox, size);
          detections.push({
            box: boundingBox,
            score,
            embedding: parseEmbedding(embedding),
            quality: sightingQuality({ score, box: boundingBox, sharpness }),
          });
        }
        return detections;
      };

      let reportedPercent = 0;
      let unreadable = 0;
      const reportProgress = (done: number) => {
        const percent = Math.floor((done / times.length) * 100);
        if (times.length < PROGRESS_MIN_FRAMES || done === 0 || percent < reportedPercent + PROGRESS_STEP_PERCENT) {
          return;
        }
        reportedPercent = percent - (percent % PROGRESS_STEP_PERCENT);
        const elapsed = Date.now() - startedAt;
        const remaining = humanDuration((elapsed / done) * (times.length - done));
        this.deps.logger.log(
          `Video faces ${reportedPercent}% done (${done} of ${times.length} frames, ` +
            `${plural(tracker.peopleSoFar(), 'face')} tracked so far), estimated ${remaining} remaining for video ${id}`,
        );
      };

      // The next frame is extracted while the ML service works on this one.
      let next = times.length > 0 ? extract(0, times[0]) : undefined;
      for (const [index, t] of times.entries()) {
        reportProgress(index);
        const path = await next;
        next = index + 1 < times.length ? extract(index + 1, times[index + 1]) : undefined;
        if (!path) {
          await failIfGone();
          unreadable++;
          continue;
        }

        frameSize ??= await this.frames.getDimensions(path);
        tracker.addFrame(t, index, await detectionsIn(path, frameSize));
        framePaths.set(index, path);

        // Only the frames someone is best seen in are kept, so the folder never holds the whole video.
        const keep = tracker.bestFrameIndexes();
        for (const [frameIndex, framePath] of framePaths) {
          if (keep.has(frameIndex)) {
            continue;
          }

          framePaths.delete(frameIndex);
          await unlink(framePath).catch(() => {});
        }
      }
      await next;

      if (!frameSize) {
        this.deps.logger.warn(`No frame of video ${id} could be read, detecting faces on its poster instead`);
        await this.deps.videoFaceRepository.markSampled(id);
        return;
      }

      const candidates = tracker.finish();
      const kept = candidates.filter((track) =>
        acceptTrack(track, facialRecognition.minScore, {
          minFaceSize: options.minFaceSize,
          minSightings: options.minSightings,
        }),
      );

      // A few frames around each kept person's best sample, for a sharper view than the once-a-second samples caught.
      // The person is found again by where they were and how they look, so this picks a better view of someone already
      // found and never adds or merges anyone.
      const tracks = [...kept];
      const sharpenTimes = planSharpenTimes(tracks, { start, end, sampled: times });
      const bestTimes = tracks.map((track) => track.best.t);
      const sharpened = new Set<number>();
      for (const [offset, t] of sharpenTimes.entries()) {
        const frameIndex = times.length + offset;
        const path = await extract(frameIndex, t);
        if (!path) {
          await failIfGone();
          continue;
        }

        const detections = await detectionsIn(path, frameSize);
        const planned = new Map(
          tracks.flatMap((track, trackIndex) =>
            isSharpenTimeFor(t, bestTimes[trackIndex]) ? [[trackIndex, track]] : [],
          ),
        );
        for (const [trackIndex, found] of findAgainAll(planned, detections, sameFaceDistance)) {
          const track = tracks[trackIndex];
          if (found.quality <= track.best.quality) {
            continue;
          }
          tracks[trackIndex] = withSighting(track, { ...found, t, frameIndex });
          framePaths.set(frameIndex, path);
          sharpened.add(trackIndex);
        }
      }

      // The same merge again, now with the sharper views: one can be a face's first confident view, and so the first
      // evidence that it is the same person as another face (issue 1306). Without new views it changes nothing.
      const mergeOptions = {
        maxDistance: sameFaceDistance,
        confidentScore: facialRecognition.minScore,
        sampledFrames: times.length,
      };
      const faces = sharpened.size > 0 ? mergeSeenApart(tracks, mergeOptions) : tracks;

      const { added, updated, removed, faceIds } = await this.applyTracks(asset, faces, framePaths, frameSize, {
        maxDistance: sameFaceDistance,
        start,
        force,
      });
      this.logUnmerged(id, unmergedPairs(faces, mergeOptions), faceIds, {
        maxDistance: sameFaceDistance,
        minScore: facialRecognition.minScore,
      });
      this.deps.logger.log(
        `Found ${plural(faces.length, 'face')} in ${times.length} frames of video ${id} in ` +
          `${humanDuration(Date.now() - startedAt)}: ${added} added, ${updated} updated, ${removed} deleted, ` +
          `${candidates.length - kept.length} dropped as too small or unsure, ` +
          `${plural(sharpened.size, 'sharper view')} from ${plural(sharpenTimes.length, 'extra frame')}` +
          (faces.length < tracks.length ? `, ${tracks.length - faces.length} merged after sharper views` : '') +
          (unreadable > 0 ? `, ${plural(unreadable, 'frame')} unreadable` : ''),
      );
    } finally {
      await rm(tempDir, { recursive: true, force: true });
    }

    return JobStatus.Success;
  }

  /**
  The faces in one frame. With tiled detection, a frame larger than the detector's input is also searched as four
  overlapping quarters, which show small faces at about twice the size, and the finds are merged; the whole frame is
  still searched too, for faces larger than the overlap between quarters.
  */
  private async detectInFrame(
    path: string,
    frameSize: { width: number; height: number },
    options: FacialRecognition,
    tiled: boolean,
  ) {
    const { faces } = await this.deps.machineLearningRepository.detectFaces(path, options);
    const tiles = tiled ? planTiles(frameSize) : [];
    if (tiles.length === 0) {
      return faces;
    }

    const found = [...faces];
    for (const [index, tile] of tiles.entries()) {
      const tilePath = `${path}.tile-${index}.jpeg`;
      try {
        await this.frames.extractTile(path, tilePath, tile);
        const { faces: tileFaces } = await this.deps.machineLearningRepository.detectFaces(tilePath, options);
        for (const face of tileFaces) {
          const { x1, y1, x2, y2 } = face.boundingBox;
          found.push({
            ...face,
            boundingBox: { x1: x1 + tile.left, y1: y1 + tile.top, x2: x2 + tile.left, y2: y2 + tile.top },
          });
        }
      } finally {
        await unlink(tilePath).catch(() => {});
      }
    }
    return mergeDetections(found);
  }

  /**
  Debug log of the face pairs left apart near the merge threshold, closest first, and why: the evidence for tuning
  `maxDistance`, or for finding one person split in two (issue 1306). Faces are named by id, so a line can be matched
  with a query on asset_face; `stored` is the distance such a query sees. Every reason that applies is given: a pair
  seen together is often also too far apart to merge.
  */
  private logUnmerged(
    id: string,
    pairs: UnmergedPair[],
    faceIds: Map<FaceTrack, string>,
    { maxDistance, minScore }: { maxDistance: number; minScore: number },
  ) {
    if (pairs.length === 0 || !this.deps.logger.isLevelEnabled(LogLevel.Debug)) {
      return;
    }
    const describe = (track: FaceTrack) => {
      const confident = track.sightings.filter((sighting) => sighting.score >= minScore).length;
      return `best seen at ${roundDistance(track.best.t)}s, in ${plural(track.sightings.length, 'frame')}, ${confident} confident`;
    };
    const shown = pairs.slice(0, UNMERGED_LOG_LIMIT);
    for (const pair of shown) {
      const {
        a,
        b,
        centroidDistance,
        embeddingDistance,
        storedDistance,
        distance,
        continuous,
        seenTogether,
        sameSpot,
      } = pair;
      const reasons: string[] = [];
      if (seenTogether > 0) {
        reasons.push(
          `seen together in ${plural(seenTogether, 'frame')}${sameSpot > 0 ? `, ${sameSpot} at the same spot` : ''}`,
        );
      }
      if (!(distance < maxDistance)) {
        reasons.push(Number.isFinite(embeddingDistance) ? 'too far apart' : 'too far apart, best views not confident');
      }
      this.deps.logger.debug(
        `Video ${id}: faces ${faceIds.get(a)} and ${faceIds.get(b)} kept apart: ${reasons.join(', and ')}. ` +
          `Distances: centroids ${roundDistance(centroidDistance)}, ` +
          `best views ${Number.isFinite(embeddingDistance) ? roundDistance(embeddingDistance) : 'not confident'}, ` +
          `stored ${roundDistance(storedDistance)}.` +
          (continuous ? ' Seen in consecutive samples at the same spot.' : '') +
          ` First face ${describe(a)}; second face ${describe(b)}.`,
      );
    }
    if (pairs.length > shown.length) {
      this.deps.logger.debug(
        `Video ${id}: ${pairs.length - shown.length} more face pairs kept apart near the threshold`,
      );
    }
  }

  private async applyTracks(
    asset: NonNullable<Awaited<ReturnType<VideoFaceRepository['getForDetect']>>>,
    tracks: FaceTrack[],
    framePaths: Map<number, string>,
    frameSize: { width: number; height: number },
    { maxDistance, start, force }: { maxDistance: number; start: number; force?: boolean },
  ) {
    // Pets and manual faces belong to other jobs and to the user; only this job's own kind of face is replaced.
    const replaceable = asset.faces.filter((face) => face.sourceType === SourceType.MachineLearning && !face.isPet);
    const existing: ExistingVideoFace[] = replaceable.map((face) => ({
      id: face.id,
      embedding: face.embedding ? parseEmbedding(face.embedding) : undefined,
      hasFrame: !!face.framePath,
      imageWidth: face.imageWidth,
      imageHeight: face.imageHeight,
      box: { x1: face.boundingBoxX1, y1: face.boundingBoxY1, x2: face.boundingBoxX2, y2: face.boundingBoxY2 },
      personGroupId: face.personGroupId,
    }));
    const matchOptions = { maxDistance, frame: frameSize, start };
    const matches = matchExistingFaces(existing, tracks, matchOptions);
    const absorbed = absorbedFaces(existing, tracks, matches, matchOptions);

    const { StorageService } = await import('../../services/storage.service.js');
    const backend = StorageService.getWriteBackend();
    const folder = videoFaceFrameFolder(asset, backend);

    const changes: VideoFaceChanges = { insert: [], update: [], deleteIds: [], embeddings: [], frames: [] };
    const toRecognize: string[] = [];
    const matchedIds: string[] = [];
    const faceIds = new Map<FaceTrack, string>();
    for (const [index, track] of tracks.entries()) {
      const matchedId = matches.get(index);
      const faceId = matchedId ?? this.deps.cryptoRepository.randomUUID();
      faceIds.set(track, faceId);
      const { x1, y1, x2, y2 } = roundBox(track.best.box);
      const box = {
        imageWidth: frameSize.width,
        imageHeight: frameSize.height,
        boundingBoxX1: x1,
        boundingBoxY1: y1,
        boundingBoxX2: x2,
        boundingBoxY2: y2,
      };

      if (matchedId) {
        changes.update.push({ id: faceId, ...box });
        matchedIds.push(faceId);
        if (!replaceable.find((face) => face.id === faceId)?.personGroupId) {
          toRecognize.push(faceId);
        }
      } else {
        changes.insert.push({ id: faceId, assetId: asset.id, ...box });
        toRecognize.push(faceId);
      }

      const path = join(folder, `${faceId}.jpeg`);
      await backend.put(path, await readFile(framePaths.get(track.best.frameIndex)!), { contentType: 'image/jpeg' });
      changes.embeddings.push({ faceId, embedding: serializeEmbedding(trackEmbedding(track)) });
      changes.frames.push({
        faceId,
        path,
        timeSeconds: track.best.t,
        quality: track.best.quality,
        sightings: track.sightings.map((sighting) => ({
          t: sighting.t,
          ...roundBox(sighting.box),
          score: Math.round(sighting.score * 1000) / 1000,
        })),
        version: VIDEO_FACE_SAMPLER_VERSION,
      });
    }

    // An unmatched face nobody named goes, as upstream drops faces below the detection threshold. A named one stays,
    // as losing a name the user gave is worse than a duplicate face, unless it was merged into a face with the same
    // person: then the name is kept on that face.
    const matched = new Set(matchedIds);
    const removed = replaceable.filter(
      (face) => !matched.has(face.id) && (!face.personGroupId || absorbed.has(face.id)),
    );
    changes.deleteIds = removed.map((face) => face.id);

    await recountSpacePeopleAfter(this.deps, changes.deleteIds, () => this.deps.videoFaceRepository.apply(changes));
    if (changes.deleteIds.length > 0) {
      await this.deps.faceIdentityRepository.unlinkFaces(changes.deleteIds);
    }
    for (const { framePath } of removed) {
      if (!framePath) {
        continue;
      }

      const owner = await this.deps.backendMedia.backendFor(framePath);
      await owner.delete(framePath).catch(() => {});
    }

    const jobs: JobItem[] = [];
    if (toRecognize.length > 0) {
      if (force) {
        jobs.push({ name: JobName.FacialRecognitionQueueAll, data: { force: true } });
      } else {
        jobs.push(
          { name: JobName.FacialRecognitionQueueAll, data: { force: false } },
          ...toRecognize.map((faceId) => ({ name: JobName.FacialRecognition, data: { id: faceId } }) as const),
        );
      }
    }
    if (matchedIds.length > 0) {
      for (const person of await this.deps.videoFaceRepository.getPeopleRepresentedBy(matchedIds)) {
        jobs.push({ name: JobName.PersonGenerateThumbnail, data: person });
      }
    }
    if (jobs.length > 0) {
      await this.deps.jobRepository.queueAll(jobs);
    }

    await this.deps.videoFaceRepository.markSampled(asset.id);
    await this.deps.assetRepository.upsertJobStatus({ assetId: asset.id, facesRecognizedAt: new Date() });

    return {
      added: changes.insert.length,
      updated: changes.update.length,
      removed: changes.deleteIds.length,
      faceIds,
    };
  }
}
