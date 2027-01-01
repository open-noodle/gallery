<script lang="ts">
  import LightButton from '#lib/gallery/edit/LightButton.svelte';
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { portraitTools } from '#lib/gallery/edit/portrait-tools.svelte.ts';
  import { aperture, preparePortrait } from '#lib/gallery/edit/portrait.ts';
  import { PortraitLight } from '@immich/sdk';
  import { Button, LoadingSpinner } from '@immich/ui';
  import { mdiCubeScan, mdiRefresh } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /** The blur behind someone and the light on them. */
  const sliders = [
    { key: 'blur', min: 0 },
    { key: 'backdrop', min: -100 },
    { key: 'focus', min: 0 },
  ] as const;

  const current = $derived(imageAdjustManager.current);
  const shown = $derived({
    blur: current.blur === 0 ? '0' : aperture(current.blur),
    backdrop: String(current.backdrop),
    focus: String(current.focus),
  });
  const { sample } = $derived(imageAdjustManager);
  const work = $derived(sample && portraitTools.depth ? preparePortrait(sample, portraitTools.depth) : null);
  const aim = $derived(imageAdjustManager.hasPortrait ? current : portraitTools.aim);
  /** Enter saves the edit and closes the editor (EditorPanel); on a button in here it only presses the button. */
  const keepEnter = (event: KeyboardEvent) => {
    if (event.key === 'Enter') {
      event.stopPropagation();
    }
  };

  onMount(() => {
    void portraitTools.open();
    return () => (imageAdjustManager.isShowingDepth = false);
  });
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="mt-5 flex flex-col gap-6" onkeydown={keepEnter}>
  <div aria-live="polite" class="text-sm">
    {#if portraitTools.status === 'ready'}
      <p class="opacity-70">{$t('editor_portrait_hint')}</p>
    {:else if portraitTools.status === 'failed'}
      <p class="mb-3">{$t('editor_depth_failed')}</p>
      <Button shape="round" size="small" leadingIcon={mdiRefresh} onclick={() => portraitTools.open()}>
        {$t('retry')}
      </Button>
    {:else}
      <p class="flex items-center gap-3"><LoadingSpinner /> {$t('editor_depth_loading')}</p>
    {/if}
    {#if imageAdjustManager.isPixelsBlocked && imageAdjustManager.hasPortrait}
      <p class="mt-3 text-xs opacity-70">{$t('editor_preview_unavailable')}</p>
    {/if}
  </div>

  {#if portraitTools.status === 'ready'}
    <section>
      {#each sliders as { key, min } (key)}
        <label class="mb-4 block text-sm">
          <span class="mb-2 flex items-center justify-between">
            <span>{$t(`editor_adjust_${key}`)}</span>
            <span class="tabular-nums opacity-70">{shown[key]}</span>
          </span>
          <input
            type="range"
            {min}
            max="100"
            value={key === 'focus' && aim ? aim.focus : current[key]}
            disabled={key === 'focus' && !imageAdjustManager.hasPortrait}
            oninput={({ currentTarget }) => portraitTools.change(key, Number(currentTarget.value))}
            onchange={() => imageAdjustManager.commit(key)}
            aria-label={$t(`editor_adjust_${key}`)}
            class="w-full"
          />
        </label>
      {/each}
      <Button
        shape="round"
        size="small"
        color="secondary"
        variant={imageAdjustManager.isShowingDepth ? 'filled' : 'outline'}
        leadingIcon={mdiCubeScan}
        disabled={!imageAdjustManager.hasPixels}
        aria-pressed={imageAdjustManager.isShowingDepth}
        onclick={() => (imageAdjustManager.isShowingDepth = !imageAdjustManager.isShowingDepth)}
      >
        {$t('editor_depth_show')}
      </Button>
    </section>

    {#if sample && work && aim}
      <section aria-labelledby="portrait-lights">
        <h3 id="portrait-lights" class="mb-3 text-sm">{$t('editor_light')}</h3>
        <div class="grid grid-cols-3 gap-3">
          {#each Object.values(PortraitLight) as light (light)}
            <LightButton
              {light}
              {sample}
              {work}
              {aim}
              isSelected={current.light === light}
              onclick={() => portraitTools.chooseLight(light)}
            />
          {/each}
        </div>
        {#if current.light !== PortraitLight.Natural}
          <label class="mt-4 block text-sm">
            <span class="mb-2 flex justify-between">
              <span>{$t('editor_strength')}</span>
              <span class="tabular-nums opacity-70">{current.lightStrength}%</span>
            </span>
            <input
              type="range"
              min="10"
              max="100"
              value={current.lightStrength}
              oninput={({ currentTarget }) => portraitTools.change('lightStrength', Number(currentTarget.value))}
              onchange={() => imageAdjustManager.commit('lightStrength')}
              class="w-full"
            />
          </label>
        {/if}
      </section>
    {/if}
  {/if}
</div>
