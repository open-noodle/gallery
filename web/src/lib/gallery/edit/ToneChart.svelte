<script lang="ts">
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { adjustPixels } from '#lib/gallery/edit/image-adjust.ts';
  import { CHANNELS, countTones, highestCount, tonePath, type Channel } from '#lib/gallery/edit/tones.ts';
  import { t } from 'svelte-i18n';

  /** The histogram of the photo as it looks now, and the switches for its three colors. */
  const VIEWS = ['colors', 'brightness', 'separate'] as const;
  const HEIGHT = 80;
  const COLORS: Record<Channel, string> = { red: '#d02c2c', green: '#1f9a35', blue: '#2d5fe0' };

  let view = $state<(typeof VIEWS)[number]>('colors');

  const tones = $derived.by(() => {
    const { sample, current } = imageAdjustManager;
    if (!sample) {
      return;
    }
    const data = new Uint8ClampedArray(sample.data);
    adjustPixels(data, sample.width, current);
    return countTones(data);
  });
  const shown = $derived(CHANNELS.filter((channel) => imageAdjustManager.channels[channel]));
  const highest = $derived(tones ? highestCount(shown.map((channel) => tones[channel])) : 1);

  const toggle = (channel: Channel) => {
    imageAdjustManager.channels[channel] = !imageAdjustManager.channels[channel];
  };
</script>

<section aria-label={$t('editor_histogram')}>
  <div class="mb-2 flex items-center justify-between gap-2 text-sm">
    <h3>{$t('editor_histogram')}</h3>
    <select
      class="rounded-lg bg-white/10 px-2 py-1 text-xs"
      bind:value={view}
      aria-label={$t('editor_histogram_view')}
      data-testid="histogram-view"
    >
      {#each VIEWS as option (option)}
        <option class="bg-black" value={option}>{$t(`editor_histogram_${option}`)}</option>
      {/each}
    </select>
  </div>

  <div class="overflow-hidden rounded-xl bg-white/5 p-2" data-testid="histogram">
    {#if tones}
      {#if view === 'separate'}
        <div class="flex flex-col gap-1">
          {#each shown as channel (channel)}
            <svg
              viewBox="0 0 255 {HEIGHT / 2}"
              preserveAspectRatio="none"
              class="isolate h-10 w-full"
              aria-hidden="true"
            >
              <path d={tonePath(tones[channel], HEIGHT / 2, highestCount([tones[channel]]))} fill={COLORS[channel]} />
            </svg>
          {/each}
        </div>
      {:else}
        <svg viewBox="0 0 255 {HEIGHT}" preserveAspectRatio="none" class="isolate h-20 w-full" aria-hidden="true">
          {#if view === 'brightness'}
            <path d={tonePath(tones.brightness, HEIGHT, highestCount([tones.brightness]))} fill="#d6d6d6" />
          {:else}
            {#each shown as channel (channel)}
              <path d={tonePath(tones[channel], HEIGHT, highest)} fill={COLORS[channel]} class="mix-blend-screen" />
            {/each}
          {/if}
        </svg>
      {/if}
    {:else}
      <div class="h-20"></div>
    {/if}
  </div>

  <div class="mt-2 flex gap-2">
    {#each CHANNELS as channel (channel)}
      {const isOn = $derived(imageAdjustManager.channels[channel])}
      <button
        type="button"
        class={[
          'flex flex-1 items-center justify-center gap-1.5 rounded-full border px-2 py-1 text-xs',
          isOn ? 'border-white/40' : 'border-white/15 opacity-50',
        ]}
        aria-pressed={isOn}
        onclick={() => toggle(channel)}
      >
        <span class="size-2 rounded-full" style:background={COLORS[channel]}></span>
        {$t(`editor_channel_${channel}`)}
      </button>
    {/each}
  </div>
  {#if shown.length < CHANNELS.length}
    <p class="mt-2 text-xs opacity-70">{$t('editor_channels_hint')}</p>
  {/if}
</section>
