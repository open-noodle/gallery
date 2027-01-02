<script lang="ts">
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { HStack, IconButton } from '@immich/ui';
  import { mdiCompare, mdiRedo, mdiUndo } from '@mdi/js';
  import { t } from 'svelte-i18n';

  /** Compare, undo and redo, which every kind of edit but the crop shares. */
  const compare = (isComparing: boolean) => (imageAdjustManager.isComparing = isComparing);
</script>

<svelte:window onpointerup={() => compare(false)} onblur={() => compare(false)} />

<HStack gap={1}>
  <IconButton
    shape="round"
    variant="ghost"
    color="secondary"
    size="small"
    icon={mdiCompare}
    aria-label={$t('editor_compare')}
    title={$t('editor_compare')}
    disabled={!imageAdjustManager.hasColors && !imageAdjustManager.hasPortrait && imageAdjustManager.marks.length === 0}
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
    onclick={() => imageAdjustManager.undo()}
  />
  <IconButton
    shape="round"
    variant="ghost"
    color="secondary"
    size="small"
    icon={mdiRedo}
    aria-label={$t('redo')}
    disabled={!imageAdjustManager.canRedo}
    onclick={() => imageAdjustManager.redo()}
  />
</HStack>
