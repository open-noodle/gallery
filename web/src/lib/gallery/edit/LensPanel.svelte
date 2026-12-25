<script lang="ts">
  import AdjustHistory from '#lib/gallery/edit/AdjustHistory.svelte';
  import AdjustSteps from '#lib/gallery/edit/AdjustSteps.svelte';
  import LensButton from '#lib/gallery/edit/LensButton.svelte';
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { lensTools } from '#lib/gallery/edit/lens-tools.svelte.ts';
  import { LENS_IDS, hasLensText, isBending } from '#lib/gallery/edit/lens.ts';
  import { editorShowsEverything } from '#lib/gallery/stores/preferences.store.ts';
  import { editManager } from '#lib/managers/edit/edit-manager.svelte.ts';
  import { HStack, LoadingSpinner } from '@immich/ui';
  import { DateTime } from 'luxon';
  import { onDestroy, onMount } from 'svelte';
  import { locale, t } from 'svelte-i18n';

  const { current, status, faces, strength, marks, waiting } = $derived(lensTools);
  const isBlocked = $derived(imageAdjustManager.isPixelsBlocked);
  const eyes = $derived(marks[0]?.points ?? faces[0]);
  /** When the photo was taken, on the clock where it was. */
  const time = $derived.by(() => {
    const taken = editManager.currentAsset?.localDateTime;
    const format = { hour: '2-digit', minute: '2-digit' } as const;
    return taken ? DateTime.fromISO(taken, { zone: 'utc' }).toLocaleString(format, { locale: $locale ?? 'en' }) : '';
  });
  const text = $derived(marks[0]?.text ?? time);

  onMount(() => {
    lensTools.text = time;
    imageAdjustManager.selectedMark = -1;
    void lensTools.open();
  });
  onDestroy(() => {
    imageAdjustManager.selectedMark = -1;
    if (!imageAdjustManager.assetId) {
      lensTools.close();
    }
  });

  const hint = $derived.by(() => {
    if (status === 'looking') {
      return $t('editor_lens_looking');
    }
    if (current) {
      return $t('editor_lens_move');
    }
    return faces.length === 0 ? $t('editor_lens_no_face') : undefined;
  });
  /** Enter saves the edit and closes the editor (EditorPanel); in here it only presses a button. */
  const keepEnter = (event: KeyboardEvent) => {
    if (event.key === 'Enter') {
      event.stopPropagation();
    }
  };
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="mt-5 flex flex-col gap-5" onkeydown={keepEnter}>
  <!-- Beside the buttons, so that the lenses do not move away under a finger when it changes. -->
  <div class="flex min-h-12 items-center justify-between gap-3">
    <p class="flex items-center gap-2 text-xs opacity-70" role="status">
      {#if status === 'looking'}<LoadingSpinner size="small" />{/if}
      {hint}
    </p>
    <HStack class="shrink-0">
      <AdjustHistory />
    </HStack>
  </div>

  {#if current && hasLensText(current)}
    <label class="block text-sm">
      <span class="mb-2 block">{$t('editor_markup_text')}</span>
      <input
        class="w-full rounded-xl bg-gray-200 px-3 py-2 text-base dark:bg-white/10"
        maxlength="40"
        value={text}
        oninput={({ currentTarget }) => lensTools.setText(currentTarget.value, false)}
        onchange={({ currentTarget }) => lensTools.setText(currentTarget.value)}
      />
    </label>
  {/if}
  <label class={['block text-sm', !current && 'opacity-40']}>
    <span class="mb-2 flex justify-between">
      <span>{$t('editor_strength')}</span>
      <span class="tabular-nums opacity-70">{strength}%</span>
    </span>
    <input
      type="range"
      min="10"
      max="100"
      value={strength}
      disabled={!current}
      oninput={({ currentTarget }) => lensTools.setStrength(Number(currentTarget.value), false)}
      onchange={({ currentTarget }) => lensTools.setStrength(Number(currentTarget.value))}
      aria-label={$t('editor_strength')}
      class="w-full"
    />
  </label>

  <div class="grid grid-cols-3 gap-3" role="group" aria-label={$t('editor_lenses')} data-testid="lenses">
    <LensButton
      sample={imageAdjustManager.levelSample}
      {eyes}
      isSelected={!current && !waiting}
      onclick={() => void lensTools.choose()}
    />
    {#each LENS_IDS as id (id)}
      <LensButton
        lens={id}
        sample={imageAdjustManager.levelSample}
        {eyes}
        {text}
        isSelected={current === id}
        isWaiting={waiting === id}
        disabled={isBlocked && isBending(id)}
        onclick={() => void lensTools.choose(id)}
      />
    {/each}
  </div>
  {#if isBlocked}
    <p class="text-xs opacity-70">{$t('editor_lens_unavailable')}</p>
  {/if}

  {#if $editorShowsEverything}
    <AdjustSteps />
  {/if}
</div>
