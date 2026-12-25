import tracks from '#lib/gallery/recap/music/tracks.json';
import type { OwnSong } from '#lib/gallery/recap/recap-song.ts';

const files = import.meta.glob<string>('./music/*.mp3', { query: '?url', import: 'default', eager: true });

/** Files are 44.1 kHz. */
const SAMPLE_RATE = 44_100;
// Every file holds its loop and half a second more of the same, so it can be cut anywhere in the first half second.
// That skips whatever silence the decoder puts at the start, which differs per browser.
const CUT_SECONDS = 0.25;
const FADE_SECONDS = 0.1;
const VOLUME = 0.8;

/** A page turns after `beats`. The loops of a `set` are folded away in the list. */
export type RecapTrack = { id: string; bpm: number; beats: number; samples: number; set?: string };
/** The choice of a song of one's own, next to the ids of the tracks. */
export const OWN_SONG = 'own';
export const RECAP_TRACKS: RecapTrack[] = tracks;
/** What plays until something else, or nothing, is chosen on this device. */
export const FIRST_TRACK = 'finish';

export const findTrack = (id: string | null) => RECAP_TRACKS.find((track) => track.id === id);

/** The file of a loop, for the server to put under a film. */
export const loadTrackFile = async ({ id }: RecapTrack) => {
  const response = await fetch(files[`./music/${id}.mp3`]);
  if (!response.ok) {
    throw new Error(`Could not load ${id}: ${response.status}`);
  }
  return response.blob();
};

/** How long a page that starts at `position` stays, so that it ends on a beat pages turn on and near `wanted` seconds. */
export const fitToBeat = (track: RecapTrack, position: number, wanted: number) => {
  // not 60 / bpm: a loop is a whole number of samples, so its beats are a hair off
  const seconds = track.samples / SAMPLE_RATE;
  const step = (seconds / Math.round((seconds * track.bpm) / 60)) * track.beats;
  return Math.round((position + wanted) / step) * step - position;
};

/** The music under a recap: one loop without a gap, or a file of the user's. */
export class RecapMusic {
  #context?: AudioContext;
  #playing?: { track: RecapTrack; source: AudioBufferSourceNode; gain: GainNode; startedAt: number };
  #file?: HTMLAudioElement;
  #choice = 0;
  #isPaused = false;
  #level?: GainNode;
  #loudness = 1;

  /** Rejects when the file cannot be loaded; what was chosen since then is not touched. */
  async play(id: string | null, song?: OwnSong) {
    const choice = ++this.#choice;
    if (id === OWN_SONG && song) {
      await this.#playFile(song.file);
      return;
    }
    const track = findTrack(id);
    if (!track) {
      this.#stop();
      return;
    }

    const context = (this.#context ??= new AudioContext());
    this.#follow();
    const response = await fetch(files[`./music/${track.id}.mp3`]);
    if (!response.ok) {
      throw new Error(`Could not load ${track.id}: ${response.status}`);
    }
    const buffer = await context.decodeAudioData(await response.arrayBuffer());
    if (this.#choice !== choice || context.state === 'closed') {
      return;
    }

    this.#stop();
    const gain = context.createGain();
    gain.gain.setValueAtTime(0, context.currentTime);
    gain.gain.linearRampToValueAtTime(VOLUME, context.currentTime + FADE_SECONDS);
    gain.connect(this.#levelIn(context));
    const source = context.createBufferSource();
    source.buffer = buffer;
    source.loop = true;
    source.loopStart = CUT_SECONDS;
    source.loopEnd = CUT_SECONDS + track.samples / SAMPLE_RATE;
    source.connect(gain);
    source.start(0, CUT_SECONDS);
    this.#playing = { track, source, gain, startedAt: context.currentTime - CUT_SECONDS };
  }

  /** A part of how loud it usually is, for when something else can be heard as well. */
  soften(loudness: number) {
    this.#loudness = loudness;
    if (this.#level && this.#context) {
      this.#level.gain.setValueAtTime(loudness, this.#context.currentTime);
    }
    if (this.#file) {
      this.#file.volume = VOLUME * loudness;
    }
  }

  pause(isPaused: boolean) {
    this.#isPaused = isPaused;
    this.#follow();
  }

  /** Seconds the loop has played. Unknown for a song of one's own, and while nothing plays. */
  get position() {
    return this.#playing && this.#context ? this.#context.currentTime - this.#playing.startedAt : undefined;
  }

  /** How long the page that starts now stays: `wanted`, or a little more or less so that it turns on the beat. */
  pageSeconds(wanted: number) {
    if (!this.#playing || !this.#context) {
      return wanted;
    }
    return fitToBeat(this.#playing.track, this.#context.currentTime - this.#playing.startedAt, wanted);
  }

  close() {
    this.#choice++;
    this.#stop();
    void this.#context?.close();
    this.#context = undefined;
    this.#level = undefined;
  }

  #levelIn(context: AudioContext) {
    if (!this.#level) {
      this.#level = context.createGain();
      this.#level.gain.setValueAtTime(this.#loudness, context.currentTime);
      this.#level.connect(context.destination);
    }
    return this.#level;
  }

  #follow() {
    // a browser refuses until the first click or key on the page; the player calls again on each
    void (this.#isPaused ? this.#context?.suspend() : this.#context?.resume())?.catch(() => {});
    if (this.#isPaused) {
      this.#file?.pause();
    } else {
      void this.#file?.play().catch(() => {});
    }
  }

  // An element, because a whole song decoded for the audio context takes a hundred megabytes. Its beat is not known.
  #playFile(file: Blob) {
    this.#stop();
    const element = new Audio(URL.createObjectURL(file));
    element.loop = true;
    element.volume = VOLUME * this.#loudness;
    this.#file = element;
    this.#follow();
    return new Promise<void>((resolve, reject) => {
      element.addEventListener('loadedmetadata', () => resolve());
      element.addEventListener('error', () => {
        // letting go of it is an error to the element too
        if (this.#file === element) {
          reject(new Error(`Could not load the song: ${element.error?.message}`));
        }
      });
    });
  }

  #stop() {
    if (this.#file) {
      const url = this.#file.src;
      this.#file.pause();
      this.#file = undefined;
      URL.revokeObjectURL(url);
    }
    if (!this.#playing || !this.#context) {
      return;
    }
    const { source, gain } = this.#playing;
    const end = this.#context.currentTime + FADE_SECONDS;
    gain.gain.setValueAtTime(VOLUME, this.#context.currentTime);
    gain.gain.linearRampToValueAtTime(0, end);
    source.stop(end);
    this.#playing = undefined;
  }
}
