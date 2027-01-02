import type { VideoTrimRepository } from 'src/gallery/repositories/video-trim.repository.js';
import type { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import type { LoggingRepository } from 'src/repositories/logging.repository.js';
import type { MediaRepository } from 'src/repositories/media.repository.js';
import type { AudioStreamInfo, VideoInfo, VideoPacketInfo, VideoStreamInfo } from 'src/types.js';

export type TrimmedStream = {
  videoStream: VideoStreamInfo & { timeBase: number; timeBaseNum: number };
  audioStream: AudioStreamInfo | null;
  packets: VideoPacketInfo;
};

export async function probeTrimmedStream(
  media: MediaRepository,
  input: string,
  info: VideoInfo,
): Promise<TrimmedStream | null> {
  const video = info.videoStreams[0];
  if (!video?.timeBase || !video.timeBaseNum) {
    return null;
  }
  const packets = await media.probePackets(input, video.index);
  if (!packets || packets.totalDuration <= 0 || packets.packetCount <= 0 || packets.outputFrames <= 0) {
    return null;
  }

  return {
    videoStream: { ...video, timeBase: video.timeBase, timeBaseNum: video.timeBaseNum },
    audioStream: info.audioStreams[0] ?? null,
    packets,
  };
}

type Dependencies = {
  trims: VideoTrimRepository;
  media: MediaRepository;
  backend: BackendMediaServer;
  logger: LoggingRepository;
};

export async function getTrimmedHls<T>(
  { trims, media, backend, logger }: Dependencies,
  assetId: string,
  original: () => Promise<T>,
  sessionId?: string,
): Promise<(TrimmedStream & { inputPath: string }) | T | undefined> {
  const trim = await trims.getForHls(assetId, sessionId);
  if (!trim) {
    return original();
  }
  if (!trim.path || !trim.updateId || trim.duration === null) {
    return;
  }

  let stream = trim.stream;
  if (!stream) {
    try {
      const input = await backend.getProbeInput(trim.path);
      stream = await probeTrimmedStream(media, input, await media.probe(input));
    } catch {
      logger.error(`Failed to probe trimmed video for HLS (asset ${assetId})`);
    }
    if (!stream || !(await trims.cacheStream(assetId, trim.updateId, stream))) {
      return;
    }
  }

  return { ...stream, inputPath: trim.path };
}
