<script lang="ts">
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { navigate } from '#lib/utils/navigation.ts';
  import { AssetMediaSize } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiClose } from '@mdi/js';
  import { t } from 'svelte-i18n';

  interface Props {
    assetId: string;
    onRemove: () => void;
  }

  let { assetId, onRemove }: Props = $props();

  // No access to the photo, or no thumbnail for it: the label stands alone.
  let failedAssetId = $state<string>();
</script>

<!-- Same pill as the page's other chips. -->
<div
  class="inline-flex max-w-full items-center gap-1 rounded-full bg-primary/10 p-1 text-xs text-primary ring-1 ring-primary/15 transition-shadow hover:ring-primary/25 dark:bg-immich-dark-primary/15 dark:text-immich-dark-primary dark:ring-immich-dark-primary/20 dark:hover:ring-immich-dark-primary/30"
  data-testid="similar-photos-chip"
>
  <span
    class="shrink-0 rounded-full bg-primary px-3 py-1.5 font-medium text-light dark:bg-immich-dark-primary dark:text-immich-dark-gray"
  >
    {$t('similar_photos')}
  </span>

  {#if failedAssetId !== assetId}
    <button
      type="button"
      class="size-7 shrink-0 overflow-hidden rounded-full bg-subtle outline-offset-2 outline-immich-primary focus-visible:outline-2 dark:outline-immich-dark-primary"
      aria-label={$t('similar_photos_open_source')}
      title={$t('similar_photos_open_source')}
      onclick={() => void navigate({ targetRoute: 'current', assetId })}
    >
      <img
        src={getAssetMediaUrl({ id: assetId, size: AssetMediaSize.Thumbnail })}
        alt=""
        class="size-full object-cover"
        draggable="false"
        onerror={() => (failedAssetId = assetId)}
      />
    </button>
  {/if}

  <button
    type="button"
    class="flex size-7 shrink-0 items-center justify-center rounded-full text-primary outline-offset-2 outline-immich-primary transition-colors hover:bg-primary/15 focus-visible:outline-2 dark:text-immich-dark-primary dark:outline-immich-dark-primary dark:hover:bg-immich-dark-primary/20"
    aria-label={$t('search_mode_remove_similar')}
    title={$t('search_mode_remove_similar')}
    onclick={onRemove}
  >
    <Icon icon={mdiClose} size="14" />
  </button>
</div>
