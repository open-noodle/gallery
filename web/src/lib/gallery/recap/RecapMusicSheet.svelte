<script lang="ts">
  import { PICKED } from '#lib/gallery/recap/music-choice.svelte.ts';
  import { OWN_SONG, RECAP_TRACKS, findTrack } from '#lib/gallery/recap/recap-music.ts';
  import { Button, Icon } from '@immich/ui';
  import { mdiAutoFix, mdiChevronDown, mdiChevronUp, mdiMusicNote, mdiMusicNoteOff, mdiMusicNotePlus } from '@mdi/js';
  import { onMount, tick, untrack } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = {
    selected: string | null;
    /** The loop that suits what is shown, where one is picked. */
    picked?: string;
    songName?: string;
    onSelect: (id: string | null) => void;
    onSong: (file: File) => Promise<void>;
    onClose: () => void;
  };
  const { selected, picked, songName, onSelect, onSong, onClose }: Props = $props();

  // spelled out, so the check for unused strings finds them
  const names = $derived<Record<string, [name: string, mood: string]>>({
    daylight: [$t('recap_music_daylight'), $t('recap_music_daylight_mood')],
    neon: [$t('recap_music_neon'), $t('recap_music_neon_mood')],
    sunday: [$t('recap_music_sunday'), $t('recap_music_sunday_mood')],
    stars: [$t('recap_music_stars'), $t('recap_music_stars_mood')],
    finish: [$t('recap_music_finish'), $t('recap_music_finish_mood')],
    sleigh: [$t('recap_music_sleigh'), $t('recap_music_sleigh_mood')],
    candle: [$t('recap_music_candle'), $t('recap_music_candle_mood')],
    midnight: [$t('recap_music_midnight'), $t('recap_music_midnight_mood')],
    moon: [$t('recap_music_moon'), $t('recap_music_moon_mood')],
    letter: [$t('recap_music_letter'), $t('recap_music_letter_mood')],
    parade: [$t('recap_music_parade'), $t('recap_music_parade_mood')],
    waves: [$t('recap_music_waves'), $t('recap_music_waves_mood')],
    spring: [$t('recap_music_spring'), $t('recap_music_spring_mood')],
    summer: [$t('recap_music_summer'), $t('recap_music_summer_mood')],
    fall: [$t('recap_music_fall'), $t('recap_music_fall_mood')],
    frost: [$t('recap_music_frost'), $t('recap_music_frost_mood')],
  });
  const sets = $derived([
    { set: 'holidays', name: $t('recap_music_holidays'), mood: $t('recap_music_holidays_mood') },
    { set: 'seasons', name: $t('recap_music_seasons'), mood: $t('recap_music_seasons_mood') },
  ]);
  // away until somebody looks for them, or has one of them
  const isOpen = $state<Record<string, boolean>>(untrack(() => ({ [findTrack(selected)?.set ?? '']: true })));

  type Option = { id: string | null; name: string; mood: string };
  const loops = (of?: string): Option[] =>
    RECAP_TRACKS.filter(({ set }) => set === of).map(({ id }) => ({ id, name: names[id][0], mood: names[id][1] }));
  const everyday = $derived<Option[]>([
    ...(picked ? [{ id: PICKED, name: $t('memory_music_picked'), mood: names[picked][0] }] : []),
    ...loops(),
  ]);
  const others = $derived<Option[]>([
    ...(songName ? [{ id: OWN_SONG, name: songName, mood: $t('recap_music_own') }] : []),
    { id: null, name: $t('recap_music_none'), mood: $t('recap_music_none_mood') },
  ]);

  let form: HTMLElement;
  let picker: HTMLInputElement;
  const focusChosen = () => form.querySelector<HTMLInputElement>('input:checked')?.focus();
  onMount(focusChosen);

  const onpick = async () => {
    const file = picker.files?.[0];
    // the same file can be picked again
    picker.value = '';
    if (file) {
      await onSong(file);
      await tick();
      focusChosen();
    }
  };

  const onkeydown = (event: KeyboardEvent) => {
    // the player's own keys: the arrows choose a track here instead of turning the page
    event.stopPropagation();
    if (event.key === 'Escape') {
      onClose();
    }
  };
</script>

{#snippet choice({ id, name, mood }: Option)}
  <label
    class="relative flex cursor-pointer items-center gap-4 rounded-2xl p-2 hover:bg-subtle has-checked:bg-subtle has-focus-visible:outline-2"
  >
    <input type="radio" name="recap-music" class="sr-only" checked={selected === id} onchange={() => onSelect(id)} />
    <span
      class="flex size-11 shrink-0 items-center justify-center rounded-full {selected === id
        ? 'bg-primary text-light'
        : 'bg-subtle'}"
    >
      <Icon icon={id === PICKED ? mdiAutoFix : id ? mdiMusicNote : mdiMusicNoteOff} size="22" aria-hidden />
    </span>
    <span class="min-w-0 flex-1">
      <span class="block font-medium wrap-anywhere">{name}</span>
      <span class="block text-sm text-dark/70">{mood}</span>
    </span>
    {#if id === OWN_SONG}
      <Button shape="round" size="small" color="secondary" variant="ghost" onclick={() => picker.click()}>
        {$t('change')}
      </Button>
    {/if}
  </label>
{/snippet}

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
<div class="absolute inset-0 flex items-end justify-center bg-black/40" onclick={onClose}>
  <div
    bind:this={form}
    class="dark max-h-full w-full max-w-md overflow-y-auto rounded-t-3xl bg-light p-4 pb-6 text-dark"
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
      {#each everyday as option (option.id)}
        {@render choice(option)}
      {/each}
      {#each sets as { set, name, mood } (set)}
        {const inside = $derived(findTrack(selected)?.set === set ? names[selected ?? ''][0] : undefined)}
        <button
          type="button"
          class="flex w-full items-center gap-4 rounded-2xl p-2 text-start hover:bg-subtle"
          class:bg-subtle={inside && !isOpen[set]}
          aria-expanded={!!isOpen[set]}
          onclick={() => (isOpen[set] = !isOpen[set])}
        >
          <span class="flex size-11 shrink-0 items-center justify-center rounded-full bg-subtle">
            <Icon icon={isOpen[set] ? mdiChevronUp : mdiChevronDown} size="22" aria-hidden />
          </span>
          <span class="min-w-0 flex-1">
            <span class="block font-medium">{name}</span>
            <span class="block text-sm text-dark/70">{isOpen[set] ? mood : (inside ?? mood)}</span>
          </span>
        </button>
        {#if isOpen[set]}
          <div class="ms-7 border-s border-subtle ps-2">
            {#each loops(set) as option (option.id)}
              {@render choice(option)}
            {/each}
          </div>
        {/if}
      {/each}
      {#each others as option (option.id)}
        {@render choice(option)}
      {/each}
    </div>
    {#if !songName}
      <button
        type="button"
        class="flex w-full items-center gap-4 rounded-2xl p-2 text-start hover:bg-subtle"
        onclick={() => picker.click()}
      >
        <span class="flex size-11 shrink-0 items-center justify-center rounded-full bg-subtle">
          <Icon icon={mdiMusicNotePlus} size="22" aria-hidden />
        </span>
        <span>
          <span class="block font-medium">{$t('recap_music_own')}</span>
          <span class="block text-sm text-dark/70">{$t('recap_music_own_mood')}</span>
        </span>
      </button>
    {/if}
    <input bind:this={picker} type="file" accept="audio/*" class="hidden" data-testid="recap-song" onchange={onpick} />
  </div>
</div>
