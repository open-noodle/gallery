<script lang="ts">
  import { privateShareCount } from '#lib/gallery/private-mode/private-share-count.ts';
  import { t } from 'svelte-i18n';

  /**
  The private photos a share leaves out (specs/2026-12-27-private-mode-design.md, "Web"). Rendered with one line by
  `SharedLinkCreateModal.svelte` (an album or a selection) and `AddUsersModal.svelte` (sharing an album with users).
  Shows nothing when nothing private is in what is shared.
  */
  type Props = {
    albumId?: string;
    assetIds?: string[];
    /** `link`: a shared link; `users`: the album is shared with users. */
    kind: 'link' | 'users';
  };

  let { albumId, assetIds, kind }: Props = $props();

  let count = $state(0);

  $effect(() => {
    const request = { albumId, assetIds };
    void privateShareCount(request).then((value) => {
      count = value;
    });
  });

  const text = $derived.by(() => {
    if (kind === 'users') {
      return $t('album_share_excludes_private', { values: { count } });
    }
    return albumId
      ? $t('shared_link_excludes_private', { values: { count } })
      : $t('shared_link_excludes_private_selected', { values: { count } });
  });
</script>

{#if count > 0}
  <div class="text-sm text-gray-500 dark:text-gray-400" data-testid="private-share-notice">{text}</div>
{/if}
