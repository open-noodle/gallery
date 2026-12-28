<script lang="ts">
  import { mostHolds, type ClipChoice, type clipOf } from '#lib/gallery/create/film.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { getAltText } from '#lib/utils/thumbnail-util.ts';
  import { toTimelineAsset } from '#lib/utils/timeline-util.ts';
  import type { AssetResponseDto } from '@immich/sdk';
  import { Field, IconButton, Switch } from '@immich/ui';
  import { mdiMinus, mdiPlus } from '@mdi/js';
  import { Duration } from 'luxon';
  import { t } from 'svelte-i18n';

  type Props = {
    clips: ({ video: AssetResponseDto; seconds: number } & ReturnType<typeof clipOf>)[];
    hold: number;
    isHeard: boolean;
    onChange: (id: string, choice: ClipChoice) => void;
  };

  let { clips, hold, isHeard = $bindable(), onChange }: Props = $props();

  const clock = (seconds: number) => Duration.fromObject({ seconds: Math.round(seconds) }).toFormat('m:ss');
  const lengthOf = (holds: number) => $t('film_clip_seconds', { values: { seconds: Math.round(holds * hold) } });
</script>

<section aria-labelledby="clips-title" data-testid="film-clips">
  <h2 id="clips-title" class="mb-2 text-sm">{$t('videos')}</h2>
  <Field label={$t('film_clip_sound')} description={$t('film_clip_sound_hint')}>
    <Switch bind:checked={isHeard} />
  </Field>
  <ul class="mt-3 flex flex-col gap-3">
    {#each clips as { video, seconds, start, holds, room } (video.id)}
      {const name = $derived($getAltText(toTimelineAsset(video)))}
      <li class="flex items-center gap-3 rounded-xl bg-gray-100 p-2 dark:bg-gray-800">
        <img
          src={getAssetMediaUrl({ id: video.id, cacheKey: video.thumbhash })}
          alt={name}
          class="size-14 shrink-0 rounded-lg object-cover"
        />
        <div class="min-w-0 grow text-sm">
          {#if room > 0}
            <label class="block">
              {$t('film_clip_start', { values: { time: clock(start) } })}
              <input
                type="range"
                class="w-full"
                min={0}
                max={room}
                step={0.1}
                value={start}
                aria-valuetext={clock(start)}
                oninput={({ currentTarget }) => onChange(video.id, { start: Number(currentTarget.value), holds })}
              />
            </label>
          {/if}
          <div class="flex items-center justify-between gap-2">
            <span class="tabular-nums" aria-live="polite">{lengthOf(holds)}</span>
            <span class="flex">
              <IconButton
                icon={mdiMinus}
                size="small"
                shape="round"
                variant="ghost"
                color="secondary"
                aria-label={$t('film_clip_shorter')}
                disabled={holds <= 1}
                onclick={() => onChange(video.id, { start, holds: holds - 1 })}
              />
              <IconButton
                icon={mdiPlus}
                size="small"
                shape="round"
                variant="ghost"
                color="secondary"
                aria-label={$t('film_clip_longer')}
                disabled={holds >= mostHolds(seconds, hold)}
                onclick={() => onChange(video.id, { start, holds: holds + 1 })}
              />
            </span>
          </div>
        </div>
      </li>
    {/each}
  </ul>
</section>
