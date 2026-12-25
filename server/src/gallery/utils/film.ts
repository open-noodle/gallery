import { ColorTransfer, ToneMapping } from 'src/enum.js';
import type { VideoStreamInfo } from 'src/types.js';

/** What a film is made of. Times are in seconds, sizes in pixels. */
export type FilmPhoto = {
  path: string;
  width: number;
  height: number;
  /** How many times `hold` it stays. A photo stays once. */
  holds?: number;
  /** `path` is a video, and this part of it is shown. */
  clip?: FilmClip;
};
export type FilmClip = {
  /** Where in the video it starts. A video that ends too early stands still on its last picture. */
  start: number;
  videoStream: number;
  /** Its sound, if it is to be heard. */
  audioStream?: number;
  /** The filter that makes HDR colors ordinary ones. */
  toneMap?: string;
};
export type FilmMusic = {
  path: string;
  /** Length of one round in samples at 44.1 kHz: a loop is longer in its file, with silence at both ends. */
  loopSamples?: number;
};
export type FilmPlan = {
  /** Written into the file. The same photos with the same song would otherwise be one file, and so one asset. */
  id: string;
  photos: FilmPhoto[];
  /** How long a photo stays, from the middle of a cross-fade to the middle of the next. A clip stays for several. */
  hold: number;
  size: { width: number; height: number };
  music?: FilmMusic;
  /** A picture with a transparent background, as large as the film. */
  titlePath?: string;
};

export const FILM_SIZES = {
  landscape: { width: 1920, height: 1080 },
  square: { width: 1080, height: 1080 },
  portrait: { width: 1080, height: 1920 },
};

export const MIN_FILM_PHOTOS = 3;
export const MAX_FILM_PHOTOS = 30;
export const MIN_HOLD = 1;
export const MAX_HOLD = 8;
/** Holds a clip may stay for. */
export const MAX_CLIP_HOLDS = 8;
/** Seconds of the longest film: 30 photos at the longest hold. */
export const MAX_FILM_LENGTH = MAX_FILM_PHOTOS * MAX_HOLD;

const FPS = 30;
const FADE = 0.4;
const ZOOM = 0.08;
/** The share of a photo that filling the frame may hide. */
const MAX_HIDDEN = 1 / 3;
const TITLE_FADE = 0.5;
const MIN_TITLE = 2.5;
const PICTURE_END = 0.8;
const MUSIC_END = 1.6;
/** How loud the music is while a clip can be heard, and how long it takes to get there. */
const MUSIC_UNDER_CLIP = 0.3;
const DUCK = 0.5;

/** ffmpeg also opens playlists, and those can name any file on the server. */
const AUDIO_FORMATS = 'mp3,mov,ogg,flac,wav,aac';
const VIDEO_FORMATS = ['mov', 'matroska', 'avi', 'mpegts', 'mpeg', 'asf', 'flv', 'mxf', 'ogg', 'dv', 'rm'];

/** Whether ffprobe's name of a format, such as `mov,mp4,m4a,3gp,3g2,mj2`, is one that a clip may have. */
export const isVideoFormat = (name?: string) => !!name?.split(',').some((part) => VIDEO_FORMATS.includes(part));

/** Whether a photo fills the frame, or is shown whole over a blurred copy of itself. */
export const fillsFrame = (photo: { width: number; height: number }, size: { width: number; height: number }) => {
  const [a, b] = [photo.width / photo.height, size.width / size.height];
  return 1 - Math.min(a, b) / Math.max(a, b) <= MAX_HIDDEN;
};

const holdsOf = ({ holds = 1 }: Pick<FilmPhoto, 'holds'>) => holds;

type Timed = { photos: Pick<FilmPhoto, 'holds'>[]; hold: number };

export const filmLength = ({ photos, hold }: Timed) => photos.reduce((sum, photo) => sum + holdsOf(photo), 0) * hold;

/** When each photo is due: the middle of its cross-fade. */
export const filmStarts = ({ photos, hold }: Timed) => {
  let holds = 0;
  return photos.map((photo) => {
    const start = holds * hold;
    holds += holdsOf(photo);
    return start;
  });
};

const number = (value: number) => String(Math.round(value * 10_000) / 10_000);

/** The film has ordinary colors. An HDR video shown as it is would look gray in it. */
export const filmToneMap = (
  { tonemap }: { tonemap: ToneMapping },
  { colorTransfer }: Pick<VideoStreamInfo, 'colorTransfer'>,
) =>
  tonemap !== ToneMapping.Disabled &&
  (colorTransfer === ColorTransfer.Smpte2084 || colorTransfer === ColorTransfer.AribStdB67)
    ? `tonemapx=tonemap=${tonemap}:desat=0:p=bt709:t=bt709:m=bt709:r=tv:peak=100:format=yuv420p`
    : undefined;

/** Seconds a photo is seen, with the cross-fades it shares. */
const seenFor = (photo: FilmPhoto, index: number, plan: FilmPlan) => {
  const isEnd = index === 0 || index === plan.photos.length - 1;
  return holdsOf(photo) * plan.hold + (isEnd ? FADE / 2 : FADE);
};

const inFrame = (
  photo: FilmPhoto,
  input: string,
  index: number,
  plan: FilmPlan,
  { width, height }: FilmPlan['size'],
) => {
  if (fillsFrame(photo, plan.size)) {
    return `${input}scale=${width}:${height}:force_original_aspect_ratio=increase,crop=${width}:${height}`;
  }
  const [small, tall] = [plan.size.width / 8, plan.size.height / 8].map((side) => 2 * Math.round(side / 2));
  return (
    `${input}split[b${index}][f${index}];` +
    `[b${index}]scale=${small}:${tall}:force_original_aspect_ratio=increase,crop=${small}:${tall},gblur=sigma=6,` +
    `eq=brightness=-0.12,scale=${width}:${height}[c${index}];` +
    `[f${index}]scale=${width}:${height}:force_original_aspect_ratio=decrease[g${index}];` +
    `[c${index}][g${index}]overlay=(W-w)/2:(H-h)/2`
  );
};

const photoFilter = (photo: FilmPhoto, index: number, plan: FilmPlan) => {
  const frames = Math.ceil(seenFor(photo, index, plan) * FPS);
  // The zoom moves by whole pixels of its input, so at the size of the film a slow one trembles.
  const large = { width: plan.size.width * 2, height: plan.size.height * 2 };
  const step = `${ZOOM}*on/${frames}`;
  // In and out by turns, so two photos in a row do not move the same way.
  const zoom = index % 2 === 0 ? `1+${step}` : `${1 + ZOOM}-${step}`;
  return (
    `${inFrame(photo, `[${index}:v]`, index, plan, large)},setsar=1,` +
    `zoompan=z='${zoom}':x='iw/2-iw/zoom/2':y='ih/2-ih/zoom/2':d=${frames}` +
    `:s=${plan.size.width}x${plan.size.height}:fps=${FPS},format=yuv420p[v${index}]`
  );
};

const clipFilter = (photo: FilmPhoto, { videoStream, toneMap }: FilmClip, index: number, plan: FilmPlan) => {
  const seconds = number(seenFor(photo, index, plan));
  const input = `[${index}:${videoStream}]fps=${FPS},${toneMap ? `${toneMap},` : ''}`;
  return (
    `${inFrame(photo, input, index, plan, plan.size)},setsar=1,format=yuv420p,` +
    `tpad=stop_mode=clone:stop_duration=${seconds},trim=duration=${seconds},setpts=PTS-STARTPTS[v${index}]`
  );
};

/** The clips that can be heard: when each is seen, with its cross-fades. */
const heard = (plan: FilmPlan) => {
  const starts = filmStarts(plan);
  const clips: { input: string; start: number; seconds: number }[] = [];
  for (const [index, photo] of plan.photos.entries()) {
    if (photo.clip?.audioStream !== undefined) {
      clips.push({
        input: `[${index}:${photo.clip.audioStream}]`,
        start: index === 0 ? 0 : starts[index] - FADE / 2,
        seconds: seenFor(photo, index, plan),
      });
    }
  }
  return clips;
};

/** Makes the music quieter, step by step, wherever a clip can be heard. */
const duck = (clips: { start: number; seconds: number }[]) => {
  // 1 inside a clip, 0 away from it. Two clips in a row are one: the music does not come up between them.
  let most = '0';
  for (const { start, seconds } of clips) {
    const [from, to] = [number(start - DUCK), number(start + seconds + DUCK)];
    most = `max(${most},min((t-${from})/${DUCK},(${to}-t)/${DUCK}))`;
  }
  return `volume='1-${number(1 - MUSIC_UNDER_CLIP)}*min(1,${most})':eval=frame`;
};

/** The arguments ffmpeg makes the film with. */
export const filmArguments = (plan: FilmPlan, output: string, { threads }: { threads: number }): string[] => {
  const { photos, hold, music, titlePath } = plan;
  const length = filmLength(plan);
  const only = ['-protocol_whitelist', 'file'];
  const args = ['-hide_banner', '-nostdin', '-y'];
  if (threads > 0) {
    args.push('-filter_complex_threads', String(threads));
  }
  for (const [index, photo] of photos.entries()) {
    if (photo.clip) {
      const seconds = number(seenFor(photo, index, plan));
      // Every thread of a decoder keeps frames of its own: with 20 clips in 4K, that was half a gigabyte more.
      args.push(
        '-threads',
        '1',
        '-ss',
        number(photo.clip.start),
        '-t',
        seconds,
        '-format_whitelist',
        VIDEO_FORMATS.join(','),
      );
    }
    args.push(...only, '-i', photo.path);
  }

  const starts = filmStarts(plan);
  const filters = photos.map((photo, index) =>
    photo.clip ? clipFilter(photo, photo.clip, index, plan) : photoFilter(photo, index, plan),
  );
  let picture = 'v0';
  for (let index = 1; index < photos.length; index++) {
    const start = number(starts[index] - FADE / 2);
    filters.push(`[${picture}][v${index}]xfade=transition=fade:duration=${FADE}:offset=${start}[x${index}]`);
    picture = `x${index}`;
  }

  let input = photos.length;
  if (titlePath) {
    args.push(...only, '-loop', '1', '-t', number(length), '-f', 'image2', '-c:v', 'png', '-i', titlePath);
    const end = Math.min(Math.max(hold, MIN_TITLE), length);
    filters.push(
      `[${input}:v]scale=${plan.size.width}:${plan.size.height},format=rgba,` +
        `fade=t=in:st=0.2:d=${TITLE_FADE}:alpha=1,fade=t=out:st=${number(end - TITLE_FADE)}:d=${TITLE_FADE}:alpha=1[t]`,
      `[${picture}][t]overlay=0:0:enable='lt(t,${number(end)})'[o]`,
    );
    picture = 'o';
    input++;
  }
  filters.push(`[${picture}]fade=t=out:st=${number(length - PICTURE_END)}:d=${PICTURE_END},format=yuv420p[v]`);

  const clips = heard(plan);
  const sounds: string[] = [];
  if (music) {
    args.push(...only, '-format_whitelist', AUDIO_FORMATS, '-vn', '-i', music.path);
    const round = music.loopSamples
      ? `atrim=end_sample=${music.loopSamples},aloop=loop=-1:size=${music.loopSamples}`
      : 'apad';
    filters.push(
      `[${input}:a:0]aresample=44100,${round},atrim=end=${number(length)}` +
        `${clips.length > 0 ? `,aformat=channel_layouts=stereo,${duck(clips)}` : ''}[m]`,
    );
    sounds.push('[m]');
  }
  for (const [index, { input, start, seconds }] of clips.entries()) {
    const delay = Math.round(start * 1000);
    filters.push(
      `${input}aresample=44100:async=1:first_pts=0,aformat=channel_layouts=stereo,atrim=end=${number(seconds)},` +
        `afade=t=in:d=${FADE},afade=t=out:st=${number(seconds - FADE)}:d=${FADE},adelay=${delay}:all=1[s${index}]`,
    );
    sounds.push(`[s${index}]`);
  }
  if (sounds.length > 0) {
    // The limiter keeps loud clips and the music together from crackling.
    const mix = clips.length > 0 ? `amix=inputs=${sounds.length}:normalize=0,alimiter=level=0:limit=0.95,apad,` : '';
    filters.push(
      `${sounds.join('')}${mix}atrim=end=${number(length)},afade=t=out:st=${number(length - MUSIC_END)}:d=${MUSIC_END}[a]`,
    );
  }

  args.push('-filter_complex', filters.join(';'), '-map', '[v]');
  if (sounds.length > 0) {
    args.push('-map', '[a]', '-c:a', 'aac', '-b:a', '160k');
  }
  args.push('-t', number(length), '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '21', '-pix_fmt', 'yuv420p');
  if (threads > 0) {
    args.push('-threads', String(threads));
  }
  args.push('-map_metadata', '-1', '-metadata', `comment=${plan.id}`, '-movflags', '+faststart', '-f', 'mp4', output);
  return args;
};
