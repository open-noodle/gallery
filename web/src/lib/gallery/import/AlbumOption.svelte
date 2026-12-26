<script lang="ts">
  import TakeoutCover from '#lib/gallery/import/TakeoutCover.svelte';
  import type { AlbumSummary } from '#lib/gallery/import/takeout-albums.ts';
  import type { AlbumResponseDto } from '@immich/sdk';
  import { Checkbox } from '@immich/ui';
  import { locale, t } from 'svelte-i18n';

  type Props = {
    album: AlbumSummary;
    checked: boolean;
    /** The album of this name the user already has. */
    existing?: AlbumResponseDto;
    onChange: (checked: boolean) => void;
  };

  let { album, checked, existing, onChange }: Props = $props();

  const id = $props.id();
  // Adding to it shows the photos to everyone it is shared with, so say so before it happens.
  const isShared = $derived(
    !!existing && (existing.shared || existing.hasSharedLink || (existing.sharedSpaceLinks?.length ?? 0) > 0),
  );
  const dates = $derived(
    album.earliest && album.latest
      ? new Intl.DateTimeFormat($locale ?? undefined, { year: 'numeric', month: 'short' }).formatRange(
          album.earliest,
          album.latest,
        )
      : undefined,
  );
</script>

<li>
  <label
    for={id}
    data-testid="album-{album.name}"
    class="flex cursor-pointer items-center gap-3 rounded-xl p-2 transition-colors hover:bg-primary/5"
  >
    <TakeoutCover item={album.cover} />
    <span class="min-w-0 flex-1">
      <span class="block truncate text-sm font-medium" title={album.name}>{album.name}</span>
      <span class="block truncate text-xs text-muted">
        {$t('items_count', { values: { count: album.itemCount } })}{#if dates}&nbsp;· {dates}{/if}
      </span>
      {#if existing}
        <span class="block truncate text-xs {isShared ? 'text-warning' : 'text-primary'}">
          {$t(isShared ? 'import_album_existing_shared' : 'import_album_existing')}
        </span>
      {/if}
    </span>
    <Checkbox {id} {checked} onCheckedChange={onChange} />
  </label>
</li>
