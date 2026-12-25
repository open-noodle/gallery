import { OWN_SONG, RecapMusic, findTrack } from '#lib/gallery/recap/recap-music.ts';
import { loadSong, saveSong, type OwnSong } from '#lib/gallery/recap/recap-song.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { t } from 'svelte-i18n';
import { persisted } from 'svelte-persisted-store';
import { fromStore, get } from 'svelte/store';

/** The choice of whatever suits what is shown. Only where something is picked. */
export const PICKED = 'picked';

/** What was chosen last on this device, and the music that follows it. Each kind of player keeps its own choice under a `key`. */
export class MusicChoice {
  readonly music = new RecapMusic();
  #kept: { current: string };
  #picked = $state<string>();
  #song = $state.raw<OwnSong>();
  #isOpen = false;

  /** `null` is no music. */
  readonly selected = $derived.by(() => {
    const id = this.#kept.current;
    if (id === PICKED) {
      return PICKED;
    }
    if (id === OWN_SONG) {
      return this.#song ? OWN_SONG : null;
    }
    return findTrack(id)?.id ?? null;
  });
  /** The id of the loop that plays, or `null`. */
  readonly track = $derived(this.selected === PICKED ? (this.#picked ?? null) : (findTrack(this.selected)?.id ?? null));

  constructor(key: string, first: string) {
    // '' is no music, because a kept null reads as nothing chosen
    this.#kept = fromStore(persisted(key, first));
  }

  get song() {
    return this.#song;
  }

  get songName() {
    return this.#song?.name;
  }

  /** Returns what ends it. */
  start() {
    this.#isOpen = true;
    void this.#play();
    void loadSong()
      .catch(() => undefined)
      .then((song) => {
        if (this.#isOpen && song && !this.#song) {
          this.#song = song;
          if (this.selected === OWN_SONG) {
            void this.#play();
          }
        }
      });
    return () => {
      this.#isOpen = false;
      this.music.close();
    };
  }

  /** What suits what is shown now. The same loop goes on where it is. */
  suggest(track: string) {
    if (this.#picked === track) {
      return;
    }
    this.#picked = track;
    if (this.#isOpen && this.selected === PICKED) {
      void this.#play();
    }
  }

  /** From the beginning again. */
  restart() {
    return this.#play();
  }

  choose(id: string | null) {
    this.#kept.current = id ?? '';
    void this.#play();
  }

  async add(file: File) {
    const song = { name: file.name, file };
    try {
      await this.music.play(OWN_SONG, song);
    } catch (error) {
      handleError(error, get(t)('recap_music_failed'));
      void this.#play();
      return;
    }
    this.#song = song;
    this.#kept.current = OWN_SONG;
    // without room for it, it is there until the page is left
    await saveSong(song).catch(() => {});
  }

  async #play() {
    try {
      await this.music.play(this.selected === OWN_SONG ? OWN_SONG : this.track, this.#song);
    } catch (error) {
      handleError(error, get(t)('recap_music_failed'));
    }
  }
}
