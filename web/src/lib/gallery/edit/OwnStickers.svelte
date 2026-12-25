<script lang="ts">
  import { loadStickerPictures, stickerUrl } from '#lib/gallery/edit/mark-pictures.ts';
  import { ownStickers } from '#lib/gallery/edit/own-stickers.svelte.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { Button, Icon, IconButton, LoadingSpinner } from '@immich/ui';
  import { mdiClose, mdiPencilOutline, mdiPlus } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /** The pictures someone uploaded to use as stickers. */
  let { onchoose }: { onchoose: (id: string) => void } = $props();

  let input = $state<HTMLInputElement>();
  let isUploading = $state(false);
  let isEditing = $state(false);
  const { ids } = $derived(ownStickers);

  onMount(() => {
    ownStickers.load().catch((error: unknown) => console.error('Failed to load the stickers', error));
  });

  const upload = async () => {
    const files = [...(input?.files ?? [])];
    isUploading = true;
    try {
      for (const file of files) {
        const id = await ownStickers.upload(file);
        if (files.length === 1) {
          onchoose(id);
        }
      }
    } catch (error) {
      handleError(error, $t('editor_sticker_upload_failed'));
    } finally {
      isUploading = false;
      if (input) {
        input.value = '';
      }
    }
  };
  const choose = async (id: string) => {
    try {
      await loadStickerPictures([id]);
      onchoose(id);
    } catch (error) {
      handleError(error, $t('errors.something_went_wrong'));
    }
  };
  const remove = async (id: string) => {
    try {
      await ownStickers.remove(id);
      isEditing &&= ownStickers.ids.length > 0;
    } catch (error) {
      handleError(error, $t('errors.something_went_wrong'));
    }
  };
</script>

<section class="flex flex-col gap-2" aria-labelledby="own-stickers" data-testid="own-stickers">
  <div class="flex min-h-9 items-center justify-between">
    <h3 id="own-stickers" class="text-sm">{$t('editor_sticker_yours')}</h3>
    {#if ids.length > 0}
      <Button
        size="small"
        shape="round"
        variant="ghost"
        color="secondary"
        leadingIcon={isEditing ? undefined : mdiPencilOutline}
        aria-pressed={isEditing}
        onclick={() => (isEditing = !isEditing)}
      >
        {isEditing ? $t('done') : $t('edit')}
      </Button>
    {/if}
  </div>
  <div class="grid max-h-40 immich-scrollbar grid-cols-5 gap-2 overflow-y-auto p-1">
    <button
      type="button"
      class="flex aspect-square items-center justify-center rounded-xl border-2 border-dashed border-gray-400 hover:bg-gray-200 dark:hover:bg-white/10"
      disabled={isUploading}
      aria-label={$t('editor_sticker_upload')}
      title={$t('editor_sticker_upload')}
      onclick={() => input?.click()}
    >
      {#if isUploading}
        <LoadingSpinner />
      {:else}
        <Icon icon={mdiPlus} size="24" />
      {/if}
    </button>
    {#each ids as id, index (id)}
      {const label = $derived($t('editor_sticker_own_number', { values: { number: index + 1 } }))}
      <div class="relative aspect-square">
        <button
          type="button"
          class="size-full rounded-xl p-1 enabled:hover:bg-gray-200 dark:enabled:hover:bg-white/10"
          disabled={isEditing}
          aria-label={label}
          onclick={() => choose(id)}
        >
          <img src={stickerUrl(id)} alt="" class="size-full object-contain" draggable="false" loading="lazy" />
        </button>
        {#if isEditing}
          <IconButton
            class="absolute -inset-e-1 -top-1"
            size="tiny"
            shape="round"
            color="danger"
            icon={mdiClose}
            aria-label="{$t('delete')}: {label}"
            onclick={() => remove(id)}
          />
        {/if}
      </div>
    {/each}
  </div>
  {#if ids.length === 0}
    <p class="text-xs opacity-70">{$t('editor_sticker_yours_hint')}</p>
  {/if}
  <input
    bind:this={input}
    type="file"
    accept="image/*"
    multiple
    class="hidden"
    onchange={upload}
    data-testid="sticker-file"
  />
</section>
