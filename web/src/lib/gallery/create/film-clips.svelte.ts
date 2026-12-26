import type { Shot } from '#lib/gallery/create/film.ts';
import { getAssetPlaybackUrl } from '#lib/utils.ts';
import { SvelteSet } from 'svelte/reactivity';

export type PreviewClip = { id: string; index: number; start: number };

/** Seconds a video may run ahead of the film or behind it. Every correction is a small jump. */
const TOLERANCE = 0.3;
/** How long before it is seen a video is loaded. */
const AHEAD = 5;

/** Plays the videos of a film in its preview, in step with the film. */
export class FilmClips {
  // Elements, which nothing on the page waits for.
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  readonly #videos = new Map<string, HTMLVideoElement>();
  /** Those that have a picture to draw. A browser may not know the format: then the still picture stays. */
  readonly #ready = new SvelteSet<string>();
  /** Goes up when a video that stands still shows another picture. */
  shown = $state(0);

  /** The video to draw, once it can be drawn. */
  picture(id: string) {
    return this.#ready.has(id) ? this.#videos.get(id) : undefined;
  }

  /** Makes the videos show what the film shows now. `soon` are the ones that are due next. */
  follow(clips: PreviewClip[], shots: Shot[], { isPlaying, isHeard }: { isPlaying: boolean; isHeard: boolean }) {
    for (const { id, index, start } of clips) {
      const shot = shots.find((shot) => shot.index === index);
      const video = this.#videos.get(id);
      if (!shot) {
        video?.pause();
        continue;
      }
      this.#show(video ?? this.#load(id), start + shot.at, {
        isPlaying,
        loudness: isHeard ? this.#loudnessOf(shot, shots) : 0,
      });
    }
  }

  /** Loads what is seen in the next seconds. */
  prepare(clips: (PreviewClip & { due: number })[], time: number) {
    for (const { id, start, due } of clips) {
      if (!this.#videos.has(id) && due > time && due < time + AHEAD) {
        this.#load(id).currentTime = start;
      }
    }
  }

  pause() {
    for (const video of this.#videos.values()) {
      video.pause();
    }
  }

  close() {
    for (const video of this.#videos.values()) {
      video.pause();
      // Ends the download as well.
      video.removeAttribute('src');
      video.load();
    }
    this.#videos.clear();
    this.#ready.clear();
  }

  /** The sound fades with the picture. */
  #loudnessOf(shot: Shot, shots: Shot[]) {
    const above = shots.at(-1)!;
    return above === shot ? shot.opacity : 1 - above.opacity;
  }

  #load(id: string) {
    const video = document.createElement('video');
    // Without it an iPhone plays a video on the whole screen.
    video.setAttribute('playsinline', '');
    video.muted = true;
    video.preload = 'auto';
    video.src = getAssetPlaybackUrl({ id });
    const onPicture = () => {
      this.#ready.add(id);
      this.shown++;
    };
    video.addEventListener('loadeddata', onPicture);
    video.addEventListener('seeked', onPicture);
    video.addEventListener('error', () => this.#ready.delete(id));
    this.#videos.set(id, video);
    return video;
  }

  #show(video: HTMLVideoElement, wanted: number, { isPlaying, loudness }: { isPlaying: boolean; loudness: number }) {
    video.volume = loudness;
    video.muted = loudness === 0;
    // At its end it stands still.
    const end = Number.isFinite(video.duration) ? video.duration : Infinity;
    const at = Math.min(wanted, Math.max(0, end - 0.05));
    const isOff = Math.abs(video.currentTime - at) > (isPlaying ? TOLERANCE : 0.02);
    if (isOff && !video.seeking) {
      video.currentTime = at;
    }
    if (!isPlaying || wanted >= end) {
      video.pause();
    } else if (video.paused) {
      video.play().catch(() => {
        // Safari may refuse one with sound that nobody clicked on.
        video.muted = true;
        void video.play().catch(() => {});
      });
    }
  }
}
