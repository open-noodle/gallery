<script lang="ts">
  import { SCROLL_PROPERTIES } from '#lib/components/shared-components/album-selection/album-selection-utils.ts';
  import { Icon } from '@immich/ui';
  import { mdiPlus } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import type { Attachment } from 'svelte/attachments';

  type Props = {
    spaceId: string;
    albumName: string;
    selected: boolean;
    onClick: () => void;
  };

  const { spaceId, albumName, selected, onClick }: Props = $props();

  const scrollIntoViewIfSelected: Attachment = (node) => {
    if (selected) {
      node.scrollIntoView(SCROLL_PROPERTIES);
    }
  };
</script>

<button
  type="button"
  onclick={onClick}
  {@attach scrollIntoViewIfSelected}
  class={[
    'flex w-full items-center gap-3 rounded-xl py-3 ps-11 pe-5 text-start transition-colors hover:bg-gray-200 dark:hover:bg-gray-700',
    { 'bg-gray-200 dark:bg-gray-700': selected },
  ]}
  data-testid={`new-space-album-${spaceId}`}
>
  <Icon icon={mdiPlus} size="1.25rem" />
  <span>{$t('folder_add_new_album_in_space', { values: { name: albumName } })}</span>
</button>
