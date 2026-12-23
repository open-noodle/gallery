<script lang="ts">
  import { RECAP_TRACKS } from '#lib/gallery/recap/recap-music.ts';
  import { Button, Icon } from '@immich/ui';
  import { mdiMusicNote, mdiMusicNoteOff } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = { selected: string | null; onSelect: (id: string | null) => void; onClose: () => void };
  const { selected, onSelect, onClose }: Props = $props();

  // spelled out, so the check for unused strings finds them
  const names = $derived<Record<string, [name: string, mood: string]>>({
    daylight: [$t('recap_music_daylight'), $t('recap_music_daylight_mood')],
    neon: [$t('recap_music_neon'), $t('recap_music_neon_mood')],
    sunday: [$t('recap_music_sunday'), $t('recap_music_sunday_mood')],
    stars: [$t('recap_music_stars'), $t('recap_music_stars_mood')],
    finish: [$t('recap_music_finish'), $t('recap_music_finish_mood')],
  });
  const options = $derived([
    ...RECAP_TRACKS.map(({ id }) => ({ id, name: names[id][0], mood: names[id][1] })),
    { id: null, name: $t('recap_music_none'), mood: '' },
  ]);

  let form: HTMLElement;
  onMount(() => form.querySelector<HTMLInputElement>('input:checked')?.focus());

  const onkeydown = (event: KeyboardEvent) => {
    // the player's own keys: the arrows choose a track here instead of turning the page
    event.stopPropagation();
    if (event.key === 'Escape') {
      onClose();
    }
  };
</script>

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
<div class="absolute inset-0 flex items-end bg-black/40" onclick={onClose}>
  <div
    bind:this={form}
    class="dark max-h-full w-full overflow-y-auto rounded-t-3xl bg-light p-4 pb-6 text-dark"
    role="dialog"
    aria-modal="true"
    aria-labelledby="recap-music-title"
    tabindex="-1"
    data-testid="recap-music"
    onclick={(event) => event.stopPropagation()}
    {onkeydown}
  >
    <div class="mb-2 flex items-center justify-between ps-2">
      <h2 id="recap-music-title" class="text-lg font-semibold">{$t('recap_music')}</h2>
      <Button shape="round" size="small" onclick={onClose}>{$t('done')}</Button>
    </div>
    <div role="radiogroup" aria-labelledby="recap-music-title">
      {#each options as { id, name, mood } (id)}
        <label
          class="relative flex cursor-pointer items-center gap-4 rounded-2xl p-2 hover:bg-subtle has-checked:bg-subtle has-focus-visible:outline-2"
        >
          <input
            type="radio"
            name="recap-music"
            class="sr-only"
            checked={selected === id}
            onchange={() => onSelect(id)}
          />
          <span
            class="flex size-11 shrink-0 items-center justify-center rounded-full {selected === id
              ? 'bg-primary text-light'
              : 'bg-subtle'}"
          >
            <Icon icon={id ? mdiMusicNote : mdiMusicNoteOff} size="22" aria-hidden />
          </span>
          <span>
            <span class="block font-medium">{name}</span>
            {#if mood}<span class="block text-sm text-dark/70">{mood}</span>{/if}
          </span>
        </label>
      {/each}
    </div>
  </div>
</div>
