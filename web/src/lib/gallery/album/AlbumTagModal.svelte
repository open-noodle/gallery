<script lang="ts">
  import Combobox, { type ComboBoxOption } from '#lib/components/shared-components/Combobox.svelte';
  import TagPill from '#lib/components/shared-components/TagPill.svelte';
  import { createAlbumTags } from '#lib/gallery/album/album-tags.svelte.ts';
  import { updateAlbumTagsMutation } from '#lib/gallery/queries/tag.query.ts';
  import { createMutation } from '#lib/queries/client.ts';
  import { upsertTagsMutation } from '#lib/queries/tag.query.ts';
  import { FormModal } from '@immich/ui';
  import { mdiTag } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { SvelteSet } from 'svelte/reactivity';

  // AssetTagModal.svelte for one album.
  type Props = {
    onClose: () => void;
    albumId: string;
    assigned: string[];
  };

  const { onClose, albumId, assigned }: Props = $props();

  const albumTags = createAlbumTags();
  const updateTags = createMutation(updateAlbumTagsMutation);
  const upsertTags = createMutation(upsertTagsMutation);

  // svelte-ignore state_referenced_locally
  const chosen = new SvelteSet(assigned);
  const isBusy = $derived(updateTags.isPending || upsertTags.isPending);

  const handleSelect = (option?: ComboBoxOption) => {
    if (!option || isBusy) {
      return;
    }

    if (option.id) {
      chosen.add(option.value);
      return;
    }

    upsertTags.mutate([{ tagUpsertDto: { tags: [option.label] } }], { onSuccess: ([tag]) => chosen.add(tag.id) });
  };

  const onSubmit = () => {
    const tagIds = [...chosen].filter((id) => !assigned.includes(id));
    const untagIds = assigned.filter((id) => !chosen.has(id));
    if (tagIds.length === 0 && untagIds.length === 0) {
      onClose();
      return;
    }

    updateTags.mutate([{ albumIds: [albumId], tagIds, untagIds }], { onSuccess: () => onClose() });
  };
</script>

<FormModal
  size="small"
  title={$t('tag_add_edit')}
  icon={mdiTag}
  {onClose}
  {onSubmit}
  submitText={$t('save_tags')}
  onOpenAutoFocus={(event) => event.preventDefault()}
  disabled={!albumTags.isReady || isBusy || (chosen.size === 0 && assigned.length === 0)}
>
  <div class="my-4 flex flex-col gap-2">
    <Combobox
      onSelect={handleSelect}
      label={$t('tag')}
      allowCreate
      disabled={isBusy}
      defaultFirstOption
      options={albumTags.all
        .filter(({ id }) => !chosen.has(id))
        .map(({ id, value }) => ({ id, label: value, value: id }))}
      placeholder={$t('search_tags')}
      forceFocus={albumTags.isReady && assigned.length === 0}
    />
  </div>
  <section class="flex flex-wrap gap-1 pt-2">
    {#each albumTags.all.filter(({ id }) => chosen.has(id)) as { id, value } (id)}
      <TagPill label={value} onRemove={() => !isBusy && chosen.delete(id)} />
    {/each}
  </section>
</FormModal>
