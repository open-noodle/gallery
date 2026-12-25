import { describe, expect, it } from 'vitest';
import { fillsFrame, filmArguments, filmLength, type FilmPlan } from 'src/gallery/utils/film.js';

const wide = { width: 1920, height: 1080 };
const tall = { width: 1080, height: 1920 };
const photo = (index: number, width = 1440, height = 960) => ({ path: `/photos/${index}.jpg`, width, height });
const plan = (values: Partial<FilmPlan> = {}): FilmPlan => ({
  id: 'film-1',
  photos: [photo(0), photo(1), photo(2)],
  hold: 3,
  size: wide,
  ...values,
});
const argumentsOf = (values: Partial<FilmPlan> = {}, threads = 0) =>
  filmArguments(plan(values), '/out/film.mp4', { threads });
const filterOf = (values: Partial<FilmPlan> = {}) => {
  const args = argumentsOf(values);
  return args[args.indexOf('-filter_complex') + 1];
};

describe('fillsFrame', () => {
  it.each([
    ['a landscape photo in a landscape film', photo(0), wide, true],
    ['a 4:3 photo in a landscape film', photo(0, 1440, 1080), wide, true],
    ['a square photo in a landscape film', photo(0, 1000, 1000), wide, false],
    ['a portrait photo in a landscape film', photo(0, 1080, 1440), wide, false],
    ['a portrait photo in a portrait film', photo(0, 1080, 1440), tall, true],
    ['a landscape photo in a portrait film', photo(0), tall, false],
    ['a panorama in a landscape film', photo(0, 6000, 1000), wide, false],
  ])('%s', (_, { width, height }, size, expected) => {
    expect(fillsFrame({ width, height }, size)).toBe(expected);
  });
});

describe('filmArguments', () => {
  it('is as long as all photos together', () => {
    expect(filmLength(plan())).toBe(9);
    const args = argumentsOf();
    expect(args[args.lastIndexOf('-t') + 1]).toBe('9');
  });

  it('puts the middle of every cross-fade where the next photo is due', () => {
    const offsets = filterOf({ hold: 60 / 104 })
      .matchAll(/xfade=transition=fade:duration=0\.4:offset=([\d.]+)/g)
      .toArray();
    expect(offsets.map(([, offset]) => Number(offset) + 0.2)).toEqual([
      expect.closeTo(60 / 104, 3),
      expect.closeTo((2 * 60) / 104, 3),
    ]);
  });

  it('gives every photo enough frames for its cross-fades', () => {
    const frames = filterOf()
      .matchAll(/:d=(\d+):s=1920x1080/g)
      .map(([, count]) => Number(count))
      .toArray();
    expect(frames).toEqual([96, 102, 96]);
  });

  it('shows a photo that does not fit whole, over a blurred copy', () => {
    expect(filterOf()).not.toContain('gblur');
    const filter = filterOf({ photos: [photo(0), photo(1, 1080, 1440), photo(2)] });
    expect(filter.match(/gblur/g)).toHaveLength(1);
    expect(filter).toContain('[g1]overlay');
  });

  it('has no sound without music', () => {
    expect(argumentsOf()).not.toContain('[a]');
    expect(argumentsOf()).not.toContain('-c:a');
  });

  it('repeats a loop by its samples, and lets a short song end', () => {
    expect(filterOf({ music: { path: '/tmp/song', loopSamples: 814_208 } })).toContain(
      '[3:a:0]aresample=44100,atrim=end_sample=814208,aloop=loop=-1:size=814208,atrim=end=9,',
    );
    const song = filterOf({ music: { path: '/tmp/song' } });
    expect(song).toContain('apad');
    expect(song).not.toContain('aloop');
  });

  it('opens nothing but sound as music: a playlist can name any file on the server', () => {
    const args = argumentsOf({ music: { path: '/tmp/song' } });
    const formats = args[args.indexOf('-format_whitelist') + 1].split(',');
    expect(formats).not.toEqual(expect.arrayContaining(['hls']));
    expect(formats).not.toEqual(expect.arrayContaining(['concat']));
    // An option counts for the input after it, so it has to stand right before that one.
    expect(args.slice(args.indexOf('/tmp/song') - 6, args.indexOf('/tmp/song') + 1)).toEqual([
      '-protocol_whitelist',
      'file',
      '-format_whitelist',
      formats.join(','),
      '-vn',
      '-i',
      '/tmp/song',
    ]);
  });

  it('opens every input from disk only', () => {
    const args = argumentsOf({ music: { path: '/tmp/song' }, titlePath: '/tmp/title.png' });
    const inputs = args.filter((value) => value === '-i');
    expect(inputs).toHaveLength(5);
    expect(args.filter((value) => value === '-protocol_whitelist')).toHaveLength(inputs.length);
  });

  it('shows the title over the first photo, and the music after it is still found', () => {
    const filter = filterOf({ titlePath: '/tmp/title.png', music: { path: '/tmp/song' } });
    expect(filter).toContain("[x2][t]overlay=0:0:enable='lt(t,3)'[o]");
    expect(filter).toContain('[4:a:0]');
  });

  it('is a file of its own, even with the same photos and song as another', () => {
    expect(argumentsOf().join(' ')).toContain('-metadata comment=film-1');
  });

  it('leaves the number of threads to ffmpeg unless the server sets one', () => {
    expect(argumentsOf()).not.toContain('-threads');
    expect(argumentsOf({}, 2).join(' ')).toContain('-threads 2');
  });
});
