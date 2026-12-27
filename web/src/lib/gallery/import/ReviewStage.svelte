<script lang="ts">
  import AddedByOption from '#lib/gallery/import/AddedByOption.svelte';
  import AlbumOption from '#lib/gallery/import/AlbumOption.svelte';
  import ImportNotice from '#lib/gallery/import/ImportNotice.svelte';
  import { countVideos, filterAlbums, type AlbumSort, type AlbumSummary } from '#lib/gallery/import/takeout-albums.ts';
  import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { getByteUnitString } from '#lib/utils/byte-units.ts';
  import { Button, Input, Select, Switch } from '@immich/ui';
  import { mdiAlertOutline, mdiArrowLeft, mdiMagnify, mdiUpload } from '@mdi/js';
  import { locale, t } from 'svelte-i18n';

  const MAX_LISTED = 200;

  let query = $state('');
  let sort = $state<AlbumSort>('newest');

  const items = $derived(manager.result?.items ?? []);
  const stats = $derived(manager.result?.stats);
  const videos = $derived(countVideos(items));
  const undated = $derived(items.filter(({ metadata }) => !metadata?.dateTaken));

  const isReal = ({ isYearFolder }: AlbumSummary) => !isYearFolder;
  const realAlbums = $derived(manager.albums.filter((album) => isReal(album)));
  const shownAlbums = $derived(filterAlbums(realAlbums, query, sort));
  const yearFolders = $derived(
    filterAlbums(
      manager.albums.filter((album) => !isReal(album)),
      '',
      'newest',
    ),
  );
  const selectedCount = $derived(realAlbums.filter(({ name }) => manager.selectedAlbums.has(name)).length);

  const formatDate = $derived((date: Date) =>
    date.toLocaleDateString($locale ?? undefined, { year: 'numeric', month: 'short', day: 'numeric' }),
  );
  const figures = $derived([
    { label: $t('photos'), value: items.length - videos },
    { label: $t('videos'), value: videos },
    { label: $t('import_with_location'), value: stats?.withLocation ?? 0 },
    { label: $t('favorites'), value: stats?.favorites ?? 0 },
    { label: $t('archived'), value: stats?.archived ?? 0 },
  ]);
  const switches = [
    { key: 'importFavorites', label: 'import_option_favorites' },
    { key: 'importArchived', label: 'import_option_archived' },
    { key: 'importDescriptions', label: 'import_option_descriptions' },
  ] as const;
</script>

{#snippet albumList(albums: AlbumSummary[])}
  <ul class="grid gap-x-4 gap-y-1 md:grid-cols-2">
    {#each albums as album (album.name)}
      <AlbumOption
        {album}
        checked={manager.selectedAlbums.has(album.name)}
        existing={manager.existingAlbums.get(album.name)}
        onChange={(checked) => manager.setAlbumsSelected([album.name], checked)}
      />
    {/each}
  </ul>
{/snippet}

<div class="flex flex-col gap-6">
  <section class="flex flex-col gap-4 rounded-2xl bg-subtle p-5">
    <dl class="flex flex-wrap gap-x-10 gap-y-4">
      {#each figures as { label, value } (label)}
        <div class="flex flex-col-reverse">
          <dt class="text-xs text-muted">{label}</dt>
          <dd class="text-2xl font-semibold tabular-nums">{value.toLocaleString($locale ?? undefined)}</dd>
        </div>
      {/each}
    </dl>
    <p class="text-sm text-muted">
      {getByteUnitString(manager.totalSize, $locale ?? undefined)}
      {#if stats?.dateRange}
        · {formatDate(stats.dateRange.earliest)} – {formatDate(stats.dateRange.latest)}
      {/if}
    </p>
  </section>

  {#if undated.length > 0}
    <ImportNotice icon={mdiAlertOutline}>
      <details data-testid="undated-items">
        <summary class="cursor-pointer">
          {$t('import_missing_dates_warning', { values: { count: undated.length } })}
        </summary>
        <ul class="mt-3 max-h-60 immich-scrollbar overflow-y-auto">
          {#each undated.slice(0, MAX_LISTED) as item (item)}
            <li class="flex justify-between gap-4 py-1">
              <span class="min-w-0 truncate" title={item.path}>
                {item.name}
                {#if item.albumName}<span class="text-muted">· {item.albumName}</span>{/if}
              </span>
              <span class="shrink-0 text-muted">{formatDate(new Date(item.lastModified))}</span>
            </li>
          {/each}
        </ul>
        {#if undated.length > MAX_LISTED}
          <p class="mt-2 text-muted">{$t('import_more_items', { values: { count: undated.length - MAX_LISTED } })}</p>
        {/if}
      </details>
    </ImportNotice>
  {/if}

  {#if manager.albums.length > 0}
    <section data-testid="albums-section" class="flex flex-col gap-4" aria-labelledby="import-albums-title">
      <div>
        <h2 id="import-albums-title" class="text-lg font-semibold">
          {$t('albums')}
          <span class="text-sm font-normal text-muted">
            {$t('import_albums_selected', { values: { selected: selectedCount, total: realAlbums.length } })}
          </span>
        </h2>
        <p class="text-sm text-muted">{$t('import_albums_hint')}</p>
      </div>

      {#if manager.existingAlbumsStatus === 'failed'}
        <ImportNotice icon={mdiAlertOutline}>
          {$t('import_albums_unavailable')}
          {#snippet actions()}
            <Button size="small" variant="outline" onclick={() => manager.loadExistingAlbums()}>{$t('retry')}</Button>
          {/snippet}
        </ImportNotice>
      {/if}

      {#if realAlbums.length > 0}
        <div class="flex flex-wrap items-center gap-2">
          <div class="w-full sm:w-64">
            <Input
              bind:value={query}
              size="small"
              leadingIcon={mdiMagnify}
              placeholder={$t('search_albums')}
              aria-label={$t('search_albums')}
            />
          </div>
          <Select
            bind:value={sort}
            size="small"
            class="w-44"
            options={[
              { value: 'newest', label: $t('newest_first') },
              { value: 'name', label: $t('name') },
              { value: 'size', label: $t('sort_items') },
            ]}
          />
          <div class="ms-auto flex">
            <Button
              variant="ghost"
              size="small"
              onclick={() =>
                manager.setAlbumsSelected(
                  shownAlbums.map(({ name }) => name),
                  true,
                )}
            >
              {$t('import_select_all')}
            </Button>
            <Button
              variant="ghost"
              color="secondary"
              size="small"
              onclick={() =>
                manager.setAlbumsSelected(
                  shownAlbums.map(({ name }) => name),
                  false,
                )}
            >
              {$t('import_deselect_all')}
            </Button>
          </div>
        </div>
        {#if shownAlbums.length > 0}
          {@render albumList(shownAlbums)}
        {:else}
          <p class="py-4 text-center text-sm text-muted">{$t('no_results')}</p>
        {/if}
      {/if}

      {#if yearFolders.length > 0}
        <details data-testid="year-folders" class="rounded-2xl border p-4">
          <summary class="cursor-pointer text-sm font-medium">
            {$t('import_year_folders', { values: { count: yearFolders.length } })}
          </summary>
          <p class="my-2 text-sm text-muted">{$t('import_year_folders_hint')}</p>
          {@render albumList(yearFolders)}
        </details>
      {/if}
    </section>
  {/if}

  <section class="flex flex-col gap-3" aria-labelledby="import-options-title">
    <h2 id="import-options-title" class="text-lg font-semibold">{$t('import_options')}</h2>
    <AddedByOption />
    {#each switches as { key, label } (key)}
      <label class="flex items-center justify-between gap-4 text-sm">
        {$t(label)}
        <Switch bind:checked={manager.options[key]} aria-label={$t(label)} />
      </label>
    {/each}
  </section>

  <!-- The page scrolls inside a padded box, which would leave a gap under a footer at 0. -->
  <div class="sticky -bottom-2 flex justify-between border-t bg-light py-4">
    <Button variant="outline" color="secondary" leadingIcon={mdiArrowLeft} onclick={() => manager.backToFiles()}>
      {$t('back')}
    </Button>
    <Button
      data-testid="import-button"
      leadingIcon={mdiUpload}
      disabled={!manager.canStart}
      onclick={() => manager.start()}
    >
      {$t('import_start', { values: { count: items.length.toLocaleString($locale ?? undefined) } })}
    </Button>
  </div>
</div>
