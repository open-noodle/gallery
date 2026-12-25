/** What a film is made of. Times are in seconds, sizes in pixels. */
export type FilmPhoto = { path: string; width: number; height: number };
export type FilmMusic = {
  path: string;
  /** Length of one round in samples at 44.1 kHz: a loop is longer in its file, with silence at both ends. */
  loopSamples?: number;
};
export type FilmPlan = {
  /** Written into the file. The same photos with the same song would otherwise be one file, and so one asset. */
  id: string;
  photos: FilmPhoto[];
  /** How long one photo stays, from the middle of a cross-fade to the middle of the next. */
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

const FPS = 30;
const FADE = 0.4;
const ZOOM = 0.08;
/** The share of a photo that filling the frame may hide. */
const MAX_HIDDEN = 1 / 3;
const TITLE_FADE = 0.5;
const MIN_TITLE = 2.5;
const PICTURE_END = 0.8;
const MUSIC_END = 1.6;

/** ffmpeg also opens playlists, and those can name any file on the server. */
const AUDIO_FORMATS = 'mp3,mov,ogg,flac,wav,aac';

/** Whether a photo fills the frame, or is shown whole over a blurred copy of itself. */
export const fillsFrame = (photo: { width: number; height: number }, size: { width: number; height: number }) => {
  const [a, b] = [photo.width / photo.height, size.width / size.height];
  return 1 - Math.min(a, b) / Math.max(a, b) <= MAX_HIDDEN;
};

export const filmLength = ({ photos, hold }: Pick<FilmPlan, 'photos' | 'hold'>) => photos.length * hold;

const number = (value: number) => String(Math.round(value * 10_000) / 10_000);

const photoFilter = (photo: FilmPhoto, index: number, plan: FilmPlan) => {
  const isEnd = index === 0 || index === plan.photos.length - 1;
  const frames = Math.ceil((plan.hold + (isEnd ? FADE / 2 : FADE)) * FPS);
  // The zoom moves by whole pixels of its input, so at the size of the film a slow one trembles.
  const [width, height] = [plan.size.width * 2, plan.size.height * 2];
  const fill = `scale=${width}:${height}:force_original_aspect_ratio=increase,crop=${width}:${height}`;
  const [small, tall] = [width / 16, height / 16].map((side) => 2 * Math.round(side / 2));
  const frame = fillsFrame(photo, plan.size)
    ? `[${index}:v]${fill}`
    : `[${index}:v]split[b${index}][f${index}];` +
      `[b${index}]scale=${small}:${tall}:force_original_aspect_ratio=increase,crop=${small}:${tall},gblur=sigma=6,` +
      `eq=brightness=-0.12,scale=${width}:${height}[c${index}];` +
      `[f${index}]scale=${width}:${height}:force_original_aspect_ratio=decrease[g${index}];` +
      `[c${index}][g${index}]overlay=(W-w)/2:(H-h)/2`;
  const step = `${ZOOM}*on/${frames}`;
  // In and out by turns, so two photos in a row do not move the same way.
  const zoom = index % 2 === 0 ? `1+${step}` : `${1 + ZOOM}-${step}`;
  return (
    `${frame},setsar=1,zoompan=z='${zoom}':x='iw/2-iw/zoom/2':y='ih/2-ih/zoom/2':d=${frames}` +
    `:s=${plan.size.width}x${plan.size.height}:fps=${FPS},format=yuv420p[v${index}]`
  );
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
  for (const { path } of photos) {
    args.push(...only, '-i', path);
  }

  const filters = photos.map((photo, index) => photoFilter(photo, index, plan));
  let picture = 'v0';
  for (let index = 1; index < photos.length; index++) {
    const start = number(index * hold - FADE / 2);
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

  if (music) {
    args.push(...only, '-format_whitelist', AUDIO_FORMATS, '-vn', '-i', music.path);
    const round = music.loopSamples
      ? `atrim=end_sample=${music.loopSamples},aloop=loop=-1:size=${music.loopSamples}`
      : 'apad';
    filters.push(
      `[${input}:a:0]aresample=44100,${round},atrim=end=${number(length)},` +
        `afade=t=out:st=${number(length - MUSIC_END)}:d=${MUSIC_END}[a]`,
    );
  }

  args.push('-filter_complex', filters.join(';'), '-map', '[v]');
  if (music) {
    args.push('-map', '[a]', '-c:a', 'aac', '-b:a', '160k');
  }
  args.push('-t', number(length), '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '21', '-pix_fmt', 'yuv420p');
  if (threads > 0) {
    args.push('-threads', String(threads));
  }
  args.push('-map_metadata', '-1', '-metadata', `comment=${plan.id}`, '-movflags', '+faststart', '-f', 'mp4', output);
  return args;
};
