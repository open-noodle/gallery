<script lang="ts">
  import { CROP_GUIDES, canTurnGuide, guidePath } from '#lib/gallery/edit/crop-guides.ts';
  import { cropTools } from '#lib/gallery/edit/crop-tools.svelte.ts';
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { MAX_STRAIGHTEN } from '#lib/gallery/edit/straighten.ts';
  import { editorCropGuide } from '#lib/gallery/stores/preferences.store.ts';
  import { Button, IconButton } from '@immich/ui';
  import { mdiAngleAcute, mdiFlipHorizontal, mdiSelectionDrag } from '@mdi/js';
  import { onDestroy } from 'svelte';
  import { t } from 'svelte-i18n';

  /** Straightening, a crop drawn by hand and the guide lines, above Immich's list of shapes. */
  const commit = () => {
    cropTools.isTurning = false;
    imageAdjustManager.commit('straighten');
  };
  /** Enter saves the edit and closes the editor (EditorPanel); on a button in here it only presses the button. */
  const keepEnter = (event: KeyboardEvent) => {
    if (event.key === 'Enter') {
      event.stopPropagation();
    }
  };

  onDestroy(() => cropTools.reset());
</script>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div class="mt-5 flex flex-col gap-6" onkeydown={keepEnter}>
  <section>
    <label class="block text-sm">
      <span class="mb-2 flex items-center justify-between">
        <span>{$t('editor_adjust_straighten')}</span>
        <span class="tabular-nums opacity-70">{cropTools.degrees.toFixed(1)}°</span>
      </span>
      <input
        type="range"
        min={-MAX_STRAIGHTEN}
        max={MAX_STRAIGHTEN}
        step="0.1"
        value={cropTools.degrees}
        oninput={({ currentTarget }) => {
          cropTools.isTurning = true;
          cropTools.straighten(Number(currentTarget.value));
        }}
        onchange={commit}
        ondblclick={() => {
          cropTools.straighten(0);
          commit();
        }}
        aria-label={$t('editor_adjust_straighten')}
        class="w-full"
      />
    </label>
    <div class="mt-3 flex flex-wrap gap-2">
      <Button
        shape="round"
        size="small"
        leadingIcon={mdiAngleAcute}
        disabled={!imageAdjustManager.levelSample}
        onclick={() => cropTools.straightenAutomatically()}
      >
        {$t('editor_straighten_auto')}
      </Button>
      <Button
        shape="round"
        size="small"
        color={cropTools.isDrawing ? 'primary' : 'secondary'}
        variant={cropTools.isDrawing ? 'filled' : 'outline'}
        leadingIcon={mdiSelectionDrag}
        aria-pressed={cropTools.isDrawing}
        onclick={() => (cropTools.isDrawing = !cropTools.isDrawing)}
      >
        {$t('editor_draw_box')}
      </Button>
    </div>
    <p class="mt-2 text-xs opacity-70" aria-live="polite">
      {#if cropTools.isDrawing}
        {$t('editor_draw_box_hint')}
      {:else if cropTools.autoResult}
        {cropTools.autoResult === 'straight' ? $t('editor_straighten_already') : $t('editor_straighten_unclear')}
      {/if}
    </p>
  </section>

  <section aria-labelledby="crop-guides">
    <div class="mb-3 flex h-8 items-center justify-between text-sm">
      <h3 id="crop-guides">{$t('editor_guides')}</h3>
      {#if canTurnGuide($editorCropGuide.guide)}
        <IconButton
          shape="round"
          variant="ghost"
          color="secondary"
          size="small"
          icon={mdiFlipHorizontal}
          aria-label={$t('editor_guide_turn')}
          title={$t('editor_guide_turn')}
          onclick={() => ($editorCropGuide.turn = ($editorCropGuide.turn + 1) % 4)}
        />
      {/if}
    </div>
    <div class="grid grid-cols-4 gap-2">
      {#each CROP_GUIDES as guide (guide)}
        {const isSelected = $derived($editorCropGuide.guide === guide)}
        <button
          type="button"
          class={[
            'flex flex-col items-center gap-1.5 rounded-xl p-1.5 text-center text-xs hover:bg-white/10',
            isSelected && 'bg-white/10 font-medium',
          ]}
          aria-pressed={isSelected}
          onclick={() => ($editorCropGuide.guide = guide)}
        >
          <svg
            viewBox="-1 -1 50 38"
            class={['w-full rounded-sm', isSelected ? 'text-primary' : 'opacity-70']}
            fill="none"
            stroke="currentColor"
            aria-hidden="true"
          >
            <rect width="48" height="36" rx="1" stroke-width="1.6" />
            <path d={guidePath(guide, 48, 36)} stroke-width="0.9" />
          </svg>
          {$t(`editor_guide_${guide}`)}
        </button>
      {/each}
    </div>
  </section>
</div>
