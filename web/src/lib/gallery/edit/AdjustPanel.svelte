<script lang="ts">
  import AdjustSteps from '#lib/gallery/edit/AdjustSteps.svelte';
  import CropTools from '#lib/gallery/edit/CropTools.svelte';
  import LookButton from '#lib/gallery/edit/LookButton.svelte';
  import PortraitPanel from '#lib/gallery/edit/PortraitPanel.svelte';
  import ToneChart from '#lib/gallery/edit/ToneChart.svelte';
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { ADJUST_VALUES, type AdjustValue } from '#lib/gallery/edit/image-adjust.ts';
  import { LOOK_IDS } from '#lib/gallery/edit/looks.ts';
  import { editorShowsEverything } from '#lib/gallery/stores/preferences.store.ts';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import { Button, Field, HStack, IconButton, Switch, shortcuts } from '@immich/ui';
  import { mdiAutoFix, mdiCompare, mdiRedo, mdiTune, mdiUndo } from '@mdi/js';
  import { t } from 'svelte-i18n';

  const groups: { label: string; values: AdjustValue[] }[] = $derived([
    { label: $t('editor_light'), values: ['exposure', 'contrast', 'highlights', 'shadows'] },
    { label: $t('color'), values: ['saturation', 'vibrance', 'warmth', 'tint'] },
    { label: $t('editor_effects'), values: ['fade', 'vignette'] },
  ]);

  /** A saved portrait can still be changed when Spatial Scene, which finds the depth, is turned off. */
  const hasPortraitTab = $derived(
    !!featureFlagsManager.valueOrUndefined?.spatialScene || imageAdjustManager.hasPortrait,
  );
  const modes = $derived([
    { mode: 'edit', label: $t('edit') },
    ...(hasPortraitTab || imageAdjustManager.mode === 'portrait'
      ? [{ mode: 'portrait', label: $t('editor_portrait') } as const]
      : []),
    { mode: 'crop', label: $t('crop') },
  ] as const);

  const look = $derived(imageAdjustManager.step.look);
  const strength = $derived(imageAdjustManager.step.strength ?? 100);
  /** Enter saves the edit and closes the editor (EditorPanel); on a button in here it only presses the button. */
  const keepEnter = (event: KeyboardEvent) => {
    if (event.key === 'Enter') {
      event.stopPropagation();
    }
  };
  const compare = (isComparing: boolean) => (imageAdjustManager.isComparing = isComparing);
  const undo = () => imageAdjustManager.undo();
  const redo = () => imageAdjustManager.redo();
</script>

<svelte:window
  onpointerup={() => compare(false)}
  onblur={() => compare(false)}
  {@attach shortcuts([
    { shortcut: { key: 'z', ctrl: true }, onShortcut: undo },
    { shortcut: { key: 'z', meta: true }, onShortcut: undo },
    { shortcut: { key: 'z', ctrl: true, shift: true }, onShortcut: redo },
    { shortcut: { key: 'z', meta: true, shift: true }, onShortcut: redo },
  ])}
/>

<!-- Edit (looks and sliders), Portrait (blur and light) or Crop (Immich's aspect-ratio grid, which TransformTool hides while Edit shows). -->
<HStack class="mt-6">
  {#each modes as { mode, label } (mode)}
    <Button
      class="w-full"
      shape="round"
      size="small"
      onclick={() => (imageAdjustManager.mode = mode)}
      color={imageAdjustManager.mode === mode ? 'primary' : 'secondary'}
      variant={imageAdjustManager.mode === mode ? 'filled' : 'outline'}
    >
      {label}
    </Button>
  {/each}
</HStack>

{#if imageAdjustManager.mode === 'edit'}
  <!-- svelte-ignore a11y_no_static_element_interactions -->
  <div class="mt-5 flex flex-col gap-6" onkeydown={keepEnter}>
    <HStack class="justify-between">
      <Button
        shape="round"
        size="small"
        leadingIcon={mdiAutoFix}
        disabled={!imageAdjustManager.sample}
        onclick={() => imageAdjustManager.applyAuto()}
      >
        {$t('editor_auto')}
      </Button>
      <HStack gap={1}>
        <IconButton
          shape="round"
          variant="ghost"
          color="secondary"
          size="small"
          icon={mdiCompare}
          aria-label={$t('editor_compare')}
          title={$t('editor_compare')}
          disabled={!imageAdjustManager.hasColors && !imageAdjustManager.hasPortrait}
          onpointerdown={() => compare(true)}
          onkeydown={(event: KeyboardEvent) => event.key === ' ' && compare(true)}
          onkeyup={() => compare(false)}
        />
        <IconButton
          shape="round"
          variant="ghost"
          color="secondary"
          size="small"
          icon={mdiUndo}
          aria-label={$t('undo')}
          disabled={!imageAdjustManager.canUndo}
          onclick={undo}
        />
        <IconButton
          shape="round"
          variant="ghost"
          color="secondary"
          size="small"
          icon={mdiRedo}
          aria-label={$t('redo')}
          disabled={!imageAdjustManager.canRedo}
          onclick={redo}
        />
      </HStack>
    </HStack>

    <section aria-labelledby="adjust-looks">
      <h3 id="adjust-looks" class="mb-3 text-sm">{$t('editor_looks')}</h3>
      <div class="grid grid-cols-4 gap-3">
        <LookButton
          sample={imageAdjustManager.sample}
          invert={imageAdjustManager.current.invert}
          isSelected={!imageAdjustManager.hasColors}
          onclick={() => imageAdjustManager.removeLook()}
        />
        {#each LOOK_IDS as id (id)}
          <LookButton
            look={id}
            sample={imageAdjustManager.sample}
            invert={imageAdjustManager.current.invert}
            isSelected={look === id}
            onclick={() => imageAdjustManager.applyLook(id)}
          />
        {/each}
      </div>
      {#if look}
        <label class="mt-4 block text-sm">
          <span class="mb-2 flex justify-between">
            <span>{$t('editor_strength')}</span>
            <span class="tabular-nums opacity-70">{strength}%</span>
          </span>
          <input
            type="range"
            min="10"
            max="100"
            value={strength}
            oninput={({ currentTarget }) => imageAdjustManager.applyLook(look, Number(currentTarget.value))}
            class="w-full"
          />
        </label>
      {/if}
      {#if imageAdjustManager.isPixelsBlocked && imageAdjustManager.needsPixels}
        <p class="mt-3 text-xs opacity-70">{$t('editor_preview_unavailable')}</p>
      {/if}
    </section>

    <Button
      shape="round"
      size="small"
      color="secondary"
      variant={$editorShowsEverything ? 'filled' : 'outline'}
      leadingIcon={mdiTune}
      aria-pressed={$editorShowsEverything}
      onclick={() => ($editorShowsEverything = !$editorShowsEverything)}
    >
      {$t('editor_everything')}
    </Button>

    {#if $editorShowsEverything}
      <ToneChart />

      {#each groups as { label, values } (label)}
        <section aria-label={label}>
          <h3 class="mb-3 text-sm font-medium">{label}</h3>
          {#each values as key (key)}
            <label class="mb-4 block text-sm">
              <span class="mb-2 flex items-center justify-between">
                <span>{$t(`editor_adjust_${key}`)}</span>
                <span class="tabular-nums opacity-70">{imageAdjustManager.current[key]}</span>
              </span>
              <input
                type="range"
                min={ADJUST_VALUES[key].min}
                max={ADJUST_VALUES[key].max}
                step="1"
                bind:value={imageAdjustManager.current[key]}
                onchange={() => imageAdjustManager.commit(key)}
                ondblclick={() => {
                  imageAdjustManager.current[key] = 0;
                  imageAdjustManager.commit(key);
                }}
                aria-label={$t(`editor_adjust_${key}`)}
                class="w-full"
              />
            </label>
          {/each}
          {#if values.includes('fade')}
            <Field label={$t('editor_adjust_invert')}>
              <Switch
                checked={imageAdjustManager.current.invert}
                onCheckedChange={(invert) => {
                  imageAdjustManager.current.invert = invert;
                  imageAdjustManager.commit('invert');
                }}
              />
            </Field>
          {/if}
        </section>
      {/each}

      <AdjustSteps />
    {/if}
  </div>
{:else if imageAdjustManager.mode === 'portrait'}
  <PortraitPanel />
{:else}
  <CropTools />
{/if}
