<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import FilmClipList from '#lib/gallery/create/FilmClipList.svelte';
  import FilmList from '#lib/gallery/create/FilmList.svelte';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { FilmClips } from '#lib/gallery/create/film-clips.svelte.ts';
  import { dropFilmDraft, findFilmDraft, keepFilmDraft, type FilmDraft } from '#lib/gallery/create/film-draft.ts';
  import { drawFilm, drawFrame, drawTitle, titlePicture } from '#lib/gallery/create/film-draw.ts';
  import { makeFilm } from '#lib/gallery/create/film.query.ts';
  import {
    FADE,
    FILM_SIZES,
    MAX_FILM_LENGTH,
    MAX_FILM_PHOTOS,
    MIN_FILM_PHOTOS,
    clipOf,
    filmLength,
    filmStarts,
    holdFor,
    musicAt,
    shotsAt,
    suggestShape,
    type ClipChoice,
    type Pace,
  } from '#lib/gallery/create/film.ts';
  import { loadImageForCanvas } from '#lib/gallery/create/load-image.ts';
  import { answerWithFilm } from '#lib/gallery/creations/creation.query.ts';
  import RecapMusicSheet from '#lib/gallery/recap/RecapMusicSheet.svelte';
  import { MusicChoice } from '#lib/gallery/recap/music-choice.svelte.ts';
  import { FIRST_TRACK, OWN_SONG, findTrack, loadTrackFile } from '#lib/gallery/recap/recap-music.ts';
  import { trackNames } from '#lib/gallery/recap/track-names.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { getAltText } from '#lib/utils/thumbnail-util.ts';
  import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
  import { AssetMediaSize, AssetTypeEnum, FilmShape, type AssetResponseDto } from '@immich/sdk';
  import { Button, Field, Icon, Input } from '@immich/ui';
  import { mdiCheckCircle, mdiFilmstrip, mdiMusicNote, mdiMusicNoteOff, mdiPause, mdiPlay } from '@mdi/js';
  import { Duration } from 'luxon';
  import { onMount, tick, untrack } from 'svelte';
  import { t } from 'svelte-i18n';
  import { SvelteMap } from 'svelte/reactivity';

  type Props = {
    pageTitle: string;
    photos: AssetResponseDto[];
    title: string;
    /** The suggestion it was opened from. */
    creationId?: string;
  };

  const { pageTitle, photos, title: firstTitle, creationId }: Props = $props();

  /** The preview is this much smaller than the film. */
  const PREVIEW = 0.5;
  /** Where the preview stands before it is played: with the title, which is not there at the very start. */
  const POSTER_SECONDS = 1.2;
  const SHAPES = [
    { shape: FilmShape.Landscape, label: '16:9' },
    { shape: FilmShape.Square, label: '1:1' },
    { shape: FilmShape.Portrait, label: '9:16' },
  ];

  // The route remounts the page for other photos.
  const ids = untrack(() => photos.map(({ id }) => id));
  const suggestion = untrack(() => creationId);
  const fresh: FilmDraft = untrack(() => ({
    chosen: ids,
    shape: suggestShape(photos),
    pace: 'easy',
    title: firstTitle,
    choices: {},
    isHeard: true,
  }));
  // Who left without making the film finds it as it was.
  const first = findFilmDraft(ids, suggestion) ?? fresh;
  let chosen = $state(first.chosen);
  let shape = $state(first.shape);
  let pace = $state<Pace>(first.pace);
  let title = $state(first.title);

  let choices = $state<Record<string, ClipChoice>>(first.choices);
  let isHeard = $state(first.isHeard);

  let canvas = $state<HTMLCanvasElement>();
  let status = $state<HTMLElement>();
  let time = $state(0);
  /** Another moment to show while the preview stands still: the one that is being chosen. */
  let glimpse = $state<number>();
  let isPlaying = $state(false);
  let isMusicOpen = $state(false);
  let isSending = $state(false);
  let isMade = $state(false);
  let made = $state<string[]>([]);
  const images = new SvelteMap<string, HTMLImageElement>();
  const framed: Record<string, HTMLCanvasElement | undefined> = {};
  const videos = new FilmClips();

  const choice = new MusicChoice('film-music', FIRST_TRACK);
  const track = $derived(findTrack(choice.track));
  const musicName = $derived(
    choice.selected === OWN_SONG ? choice.songName : track ? trackNames($t)[track.id][0] : $t('recap_music_none'),
  );
  const paces = $derived<Record<Pace, string>>({
    quick: $t('film_pace_quick'),
    easy: $t('film_pace_easy'),
    slow: $t('film_pace_slow'),
  });
  const names = $derived<Record<FilmShape, string>>({
    [FilmShape.Landscape]: $t('film_shape_landscape'),
    [FilmShape.Square]: $t('film_shape_square'),
    [FilmShape.Portrait]: $t('film_shape_portrait'),
  });

  const hold = $derived(holdFor(pace, track));
  const clips = $derived(
    photos
      .filter(({ id, type }) => type === AssetTypeEnum.Video && chosen.includes(id))
      .map((video) => {
        const seconds = (video.duration ?? 0) / 1000;
        const index = chosen.indexOf(video.id);
        return { id: video.id, index, video, seconds, ...clipOf(choices[video.id], seconds, hold) };
      }),
  );
  const film = $derived({
    hold,
    holds: chosen.map((_, index) => clips.find((clip) => clip.index === index)?.holds ?? 1),
  });
  const length = $derived(filmLength(film));
  const starts = $derived(filmStarts(film));
  const moving = $derived(new Set(clips.map(({ index }) => index)));
  const size = $derived({ width: FILM_SIZES[shape].width * PREVIEW, height: FILM_SIZES[shape].height * PREVIEW });
  const frames = $derived(
    chosen.map((id) => {
      const image = images.get(id);
      if (!image) {
        return;
      }
      const key = `${shape} ${id}`;
      return (framed[key] ??= drawFrame(image, size));
    }),
  );
  const fontOf = (element: HTMLElement) => getComputedStyle(element).fontFamily || 'sans-serif';
  const titleCanvas = $derived(canvas && title.trim() ? drawTitle(title, size, fontOf(canvas)) : undefined);
  const isPoster = $derived(!isPlaying && time === 0);

  onMount(() => {
    choice.music.pause(true);
    const end = choice.start();
    return () => {
      end();
      videos.close();
    };
  });

  $effect(() => {
    for (const photo of photos) {
      loadImageForCanvas(getAssetMediaUrl({ id: photo.id, size: AssetMediaSize.Preview, cacheKey: photo.thumbhash }))
        .then((image) => images.set(photo.id, image))
        .catch((error) => handleError(error, $t('errors.failed_to_load_assets')));
    }
  });

  $effect(() => {
    if (canvas && frames.length > 0) {
      canvas.width = size.width;
      canvas.height = size.height;
      const now = glimpse ?? (isPoster ? POSTER_SECONDS : time);
      void videos.shown;
      const shots = shotsAt(now, film);
      videos.follow(clips, shots, { isPlaying, isHeard });
      if (isPlaying) {
        videos.prepare(
          clips.map((clip) => ({ ...clip, due: starts[clip.index] })),
          now,
        );
      }
      for (const { id, index } of clips) {
        const frame = frames[index];
        const video = shots.some((shot) => shot.index === index) && videos.picture(id);
        if (frame && video) {
          drawFrame(video, size, frame);
        }
      }
      drawFilm(canvas, { ...film, frames, clips: moving, title: glimpse === undefined ? titleCanvas : undefined }, now);
    }
  });

  // A film that is changed after it was made is another film.
  $effect(() => {
    void [chosen.join(','), shape, pace, title, choice.selected, isHeard, JSON.stringify(choices)];
    isMade = false;
  });

  $effect(() => {
    const draft: FilmDraft = { chosen, shape, pace, title, choices, isHeard };
    if (isMade || JSON.stringify(draft) === JSON.stringify(fresh)) {
      dropFilmDraft(ids, suggestion);
    } else {
      keepFilmDraft(ids, suggestion, draft);
    }
  });

  $effect(() => {
    if (!isPlaying) {
      return;
    }
    let last = performance.now();
    let request = requestAnimationFrame(function next(now) {
      // The music leads: that is what the photos change to.
      time = choice.music.position ?? time + (now - last) / 1000;
      last = now;
      choice.music.soften(musicAt(time, film, isHeard ? clips.map(({ index }) => index) : []));
      if (time >= length) {
        stop();
        time = 0;
        return;
      }
      request = requestAnimationFrame(next);
    });
    return () => cancelAnimationFrame(request);
  });

  const stop = () => {
    isPlaying = false;
    choice.music.pause(true);
    choice.music.soften(1);
    videos.pause();
  };

  const play = async () => {
    glimpse = undefined;
    if (time === 0) {
      await choice.restart();
    }
    choice.music.pause(false);
    isPlaying = true;
  };

  const onSelect = (id: string | null) => {
    choice.choose(id);
    time = 0;
  };

  const onSong = async (file: File) => {
    await choice.add(file);
    time = 0;
  };

  const openMusic = () => {
    isMusicOpen = true;
    // To hear what is chosen.
    choice.music.pause(false);
  };

  const closeMusic = () => {
    isMusicOpen = false;
    stop();
    time = 0;
  };

  const chooseClip = (id: string, clip: ClipChoice) => {
    stop();
    choices[id] = clip;
    // After the cross-fade, when only the video is seen.
    const index = chosen.indexOf(id);
    glimpse = index === 0 ? 0 : starts[index] + FADE / 2;
  };

  const toggle = (id: string) => {
    glimpse = undefined;
    chosen = chosen.includes(id)
      ? chosen.filter((other) => other !== id)
      : // Back to where it was.
        photos.map((photo) => photo.id).filter((other) => other === id || chosen.includes(other));
  };

  const make = async () => {
    stop();
    isSending = true;
    try {
      const song = choice.selected === OWN_SONG ? choice.song?.file : undefined;
      const music = track ? await loadTrackFile(track) : song;
      const name = title.trim();
      const { id } = await makeFilm({
        assetIds: chosen,
        shape,
        hold,
        ...(clips.length > 0 && {
          clips: clips.map(({ id, start, holds }) => ({ assetId: id, start, holds })),
          clipSound: isHeard,
        }),
        ...(music && { music }),
        ...(track && { loopSamples: track.samples }),
        ...(name && { title: name, titlePicture: await titlePicture(name, shape, fontOf(canvas!)) }),
      });
      // Also when the page was left meanwhile.
      dropFilmDraft(ids, suggestion);
      if (creationId && made.length === 0) {
        void answerWithFilm(creationId);
      }
      made = [id, ...made];
      isMade = true;
      await tick();
      status?.scrollIntoView({ block: 'nearest' });
    } catch (error) {
      handleError(error, $t('film_send_failed'));
    } finally {
      isSending = false;
    }
  };

  const clock = (seconds: number) => Duration.fromObject({ seconds: Math.round(seconds) }).toFormat('m:ss');

  const chip =
    'flex items-center justify-center rounded-xl border-2 border-transparent bg-gray-200 p-1.5 aria-pressed:border-primary dark:bg-gray-700';
</script>

<UserPageLayout title={pageTitle}>
  {#snippet buttons()}
    {#if photos.length >= MIN_FILM_PHOTOS}
      <Button
        shape="round"
        size="small"
        loading={isSending}
        disabled={isMade || chosen.length < MIN_FILM_PHOTOS || length > MAX_FILM_LENGTH}
        onclick={make}
      >
        {$t('film_make')}
      </Button>
    {/if}
  {/snippet}

  {#if photos.length >= MIN_FILM_PHOTOS}
    <div class="mx-auto flex max-w-6xl flex-col gap-6 p-2 sm:p-4 lg:flex-row">
      <div class="flex min-w-0 grow flex-col items-center gap-3">
        {#if made.length > 0}
          <div bind:this={status} class="w-full scroll-mt-4"><FilmList ids={made} /></div>
        {/if}

        <div
          class="relative overflow-hidden rounded-xl bg-black shadow-lg"
          style="aspect-ratio: {size.width / size.height}; width: min(100%, {(56 * size.width) / size.height}vh)"
        >
          <canvas bind:this={canvas} class="size-full" aria-hidden="true" data-testid="film"></canvas>
          <button
            type="button"
            class="absolute inset-0 flex items-end p-3 focus-visible:outline-3 focus-visible:-outline-offset-4 focus-visible:outline-primary"
            aria-label={isPlaying ? $t('pause') : $t('play')}
            onclick={() => (isPlaying ? stop() : play())}
          >
            <span
              class="flex size-12 items-center justify-center rounded-full bg-black/60 text-white transition-opacity"
              class:opacity-40={isPlaying}
            >
              <Icon icon={isPlaying ? mdiPause : mdiPlay} size="28" aria-hidden />
            </span>
          </button>
          <div class="absolute inset-x-0 bottom-0 h-1 bg-white/30" aria-hidden="true">
            <div class="h-full bg-primary" style="width: {Math.min(100, (time / length) * 100)}%"></div>
          </div>
        </div>
        <p class="text-sm text-gray-600 tabular-nums dark:text-gray-300" data-testid="film-time">
          <bdi dir="ltr">{clock(time)} / {clock(length)}</bdi>
        </p>

        <div class="w-full">
          <p class="mb-2 text-sm">
            {chosen.length < MIN_FILM_PHOTOS
              ? $t('film_items_too_few')
              : $t('film_items_count', { values: { count: chosen.length, total: MAX_FILM_PHOTOS } })}
          </p>
          {#if length > MAX_FILM_LENGTH}
            <p class="mb-2 text-sm text-danger" role="alert">{$t('film_too_long')}</p>
          {/if}
          <div class="flex immich-scrollbar gap-2 overflow-x-auto p-1 pb-2" data-testid="film-strip">
            {#each photos as photo (photo.id)}
              {const isChosen = $derived(chosen.includes(photo.id))}
              <button
                type="button"
                class="relative size-16 shrink-0 overflow-hidden rounded-lg outline-offset-1 aria-pressed:outline-2 aria-pressed:outline-primary"
                class:opacity-50={!isChosen}
                aria-pressed={isChosen}
                aria-label={$getAltText(toTimelineAsset(photo))}
                onclick={() => toggle(photo.id)}
              >
                <img
                  src={getAssetMediaUrl({ id: photo.id, cacheKey: photo.thumbhash })}
                  alt=""
                  class="size-full object-cover"
                />
                {#if photo.type === AssetTypeEnum.Video}
                  <span class="absolute inset-s-0.5 bottom-0.5 rounded-full bg-black/60 p-0.5 text-white">
                    <Icon icon={mdiFilmstrip} size="14" aria-hidden />
                  </span>
                {/if}
                {#if isChosen}
                  <span class="absolute inset-e-0.5 top-0.5 rounded-full bg-white text-primary">
                    <Icon icon={mdiCheckCircle} size="18" aria-hidden />
                  </span>
                {/if}
              </button>
            {/each}
          </div>
        </div>
      </div>

      <div class="flex shrink-0 flex-col gap-5 lg:w-72">
        <Field label={$t('collage_title')}>
          <Input bind:value={title} maxlength={80} />
        </Field>

        <div>
          <p class="mb-2 text-sm">{$t('recap_music')}</p>
          <Button
            shape="round"
            variant="outline"
            color="secondary"
            fullWidth
            leadingIcon={choice.selected ? mdiMusicNote : mdiMusicNoteOff}
            onclick={openMusic}
          >
            <span class="truncate" data-testid="film-music">
              {musicName}
            </span>
          </Button>
        </div>

        {#if clips.length > 0}
          <FilmClipList {clips} {hold} bind:isHeard onChange={chooseClip} />
        {/if}

        <div role="group" aria-label={$t('film_pace')}>
          <p class="mb-2 text-sm">{$t('film_pace')}</p>
          <div class="flex gap-2">
            {#each Object.entries(paces) as [id, name] (id)}
              <button
                type="button"
                class="{chip} h-10 grow text-sm"
                aria-pressed={pace === id}
                onclick={() => (pace = id as Pace)}
              >
                {name}
              </button>
            {/each}
          </div>
        </div>

        <div role="group" aria-label={$t('collage_shape')}>
          <p class="mb-2 text-sm">{$t('collage_shape')}</p>
          <div class="flex gap-2">
            {#each SHAPES as option (option.shape)}
              <button
                type="button"
                class="{chip} h-14 grow flex-col gap-1 text-xs"
                aria-pressed={shape === option.shape}
                aria-label={names[option.shape]}
                onclick={() => (shape = option.shape)}
              >
                <span
                  class="block rounded-sm border-2 border-current"
                  style="aspect-ratio: {option.label.replace(':', '/')}; {option.shape === FilmShape.Landscape
                    ? 'width'
                    : 'height'}: 22px"
                ></span>
                {option.label}
              </button>
            {/each}
          </div>
        </div>

        <p class="text-sm text-gray-600 dark:text-gray-300">{$t('film_hint')}</p>
      </div>
    </div>

    {#if isMusicOpen}
      <div class="fixed inset-0 z-50">
        <RecapMusicSheet
          selected={choice.selected}
          songName={choice.songName}
          noneMood={$t('film_music_none_mood')}
          {onSelect}
          {onSong}
          onClose={closeMusic}
        />
      </div>
    {/if}
  {:else}
    <div class="flex flex-col items-center gap-4 py-24 text-center">
      <p>{$t('film_items_too_few')}</p>
      <Button href={CreateRoute.create()} shape="round">{$t('create')}</Button>
    </div>
  {/if}
</UserPageLayout>
