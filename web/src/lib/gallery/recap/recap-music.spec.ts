import { RECAP_TRACKS, RecapMusic, findTrack, fitToBeat } from '#lib/gallery/recap/recap-music.ts';
import { loadSong, saveSong } from '#lib/gallery/recap/recap-song.ts';

const files = import.meta.glob<string>('./music/*.mp3', { query: '?url', import: 'default', eager: true });

describe('recap music', () => {
  it('has a file for every track and a track for every file', () => {
    expect(Object.keys(files).toSorted()).toEqual(RECAP_TRACKS.map(({ id }) => `./music/${id}.mp3`).toSorted());
  });

  it('knows only its own tracks', () => {
    expect(findTrack('neon')?.bpm).toBe(112);
    expect(findTrack('gone')).toBeUndefined();
    expect(findTrack(null)).toBeUndefined();
  });

  // The players cut a loop out of the file by its length in tracks.json, so a wrong one would be heard as a jump.
  it.each(RECAP_TRACKS)('$id repeats after its length', async ({ id, bpm, beats, samples }) => {
    const length = ((samples / 44_100) * bpm) / 60;
    expect(length).toBeCloseTo(Math.round(length), 1);
    expect(Math.round(length) % (4 * beats)).toBe(0);

    const context = new OfflineAudioContext(1, 1, 44_100);
    const response = await fetch(files[`./music/${id}.mp3`]);
    const buffer = await context.decodeAudioData(await response.arrayBuffer());
    const sound = buffer.getChannelData(0);
    const from = 44_100 * 0.25;
    expect(buffer.length).toBeGreaterThan(samples + from);

    let apart = 0;
    let loudest = 0;
    for (let index = from; index < Math.min(from + 8820, buffer.length - samples); index++) {
      apart = Math.max(apart, Math.abs(sound[index] - sound[index + samples]));
      loudest = Math.max(loudest, Math.abs(sound[index]));
    }
    expect(loudest).toBeGreaterThan(0.05);
    expect(apart).toBeLessThan(0.1);
  });

  it('ends a page on a beat, near the time asked for', () => {
    for (const track of RECAP_TRACKS) {
      const length = track.samples / 44_100;
      const step = (length / Math.round((length * track.bpm) / 60)) * track.beats;
      expect(step).toBeCloseTo((track.beats * 60) / track.bpm, 2);
      for (const position of [0, 1.3, 17, 163.21]) {
        const seconds = fitToBeat(track, position, 5);
        expect(Math.abs(seconds - 5)).toBeLessThanOrEqual(step / 2 + 1e-9);
        const beats = (position + seconds) / step;
        expect(beats).toBeCloseTo(Math.round(beats), 6);
      }
    }
  });

  it('leaves the pages as they are without music', async () => {
    const music = new RecapMusic();
    await music.play(null);
    expect(music.pageSeconds(5)).toBe(5);
    music.close();
  });

  it('says when a song cannot be played, and not when it was let go', async () => {
    const music = new RecapMusic();
    await expect(music.play('own', { name: 'notes.mp3', file: new Blob(['no music at all']) })).rejects.toBeDefined();

    const response = await fetch(files['./music/neon.mp3']);
    await music.play('own', { name: 'neon.mp3', file: await response.blob() });
    expect(music.pageSeconds(5)).toBe(5);
    await music.play(null);
    music.close();
  });
});

describe('own song', () => {
  it('is kept with its name', async () => {
    await saveSong({ name: 'ours.mp3', file: new Blob(['la la']) });
    const song = await loadSong();
    expect(song?.name).toBe('ours.mp3');
    expect(await song?.file.text()).toBe('la la');
  });
});
