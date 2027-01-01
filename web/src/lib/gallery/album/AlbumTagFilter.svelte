<script lang="ts">
  import Dropdown from '#lib/elements/Dropdown.svelte';
  import type { AlbumTags } from '#lib/gallery/album/album-tags.svelte.ts';
  import { mdiTag, mdiTagOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = { albumTags: AlbumTags };

  const { albumTags }: Props = $props();

  type Option = { id?: string; value?: string };

  const all: Option = {};
  const options = $derived<Option[]>([all, ...albumTags.choices.map(({ id, value }) => ({ id, value }))]);
  const selected = $derived(options.find(({ id }) => id === albumTags.selected?.id) ?? all);
</script>

{#if albumTags.choices.length > 0}
  <div class="w-fit max-w-full pt-2">
    <Dropdown
      title={$t('filter_albums_by_tag')}
      {options}
      selectedOption={selected}
      hideTextOnSmallScreen={false}
      onSelect={({ id }: Option) => albumTags.select(id)}
      render={({ value }: Option) => ({ title: value ?? $t('all_tags'), icon: value ? mdiTag : mdiTagOutline })}
    />
  </div>
{/if}
