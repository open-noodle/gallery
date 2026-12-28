<script lang="ts">
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import { setPrivate, type OnUndoPrivate } from '#lib/gallery/private-mode/mark-private.ts';
  import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { mdiLockOpenVariantOutline, mdiLockOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The selection menu's "Mark as private" and "Mark as not private". Only for a selection of the user's own photos
  and only while private mode is on; unmarking only while unlocked, the only time a private photo is in view (and the
  server refuses it otherwise). `onUndo` puts photos back after the Undo of a mark made while locked; without it
  the views reload. `onMarked` gets the ids the server changed, e.g. for the private photos page, which drops the
  photos unmarked there.
  */
  type Props = {
    onUndo?: OnUndoPrivate;
    onMarked?: (ids: string[], isPrivate: boolean) => void;
  };

  let { onUndo, onMarked }: Props = $props();

  // Pages without the top bar (an album, a person) have no lock ring to start it; once is enough, later calls do nothing.
  onMount(() => privateMode.load());

  const assets = $derived(assetMultiSelectManager.assets);
  const shown = $derived(privateMode.showControls && assets.length > 0 && assetMultiSelectManager.isAllUserOwned);
  const canMark = $derived(assets.some((asset) => !privateMode.isPrivate(asset)));
  const canUnmark = $derived(privateMode.unlocked && assets.some((asset) => privateMode.isPrivate(asset)));

  const mark = async (isPrivate: boolean) => {
    const selected = [...assets];
    assetMultiSelectManager.clear();
    const ids = await setPrivate(selected, isPrivate, { onUndo });
    if (ids.length > 0) {
      onMarked?.(ids, isPrivate);
    }
  };
</script>

{#if shown}
  {#if canMark}
    <MenuOption text={$t('mark_as_private')} icon={mdiLockOutline} onClick={() => mark(true)} />
  {/if}
  {#if canUnmark}
    <MenuOption text={$t('mark_as_not_private')} icon={mdiLockOpenVariantOutline} onClick={() => mark(false)} />
  {/if}
{/if}
