<script lang="ts">
  import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
  import { t } from 'svelte-i18n';

  const MAX_LISTED = 200;

  const groups = $derived(
    [
      {
        key: 'import_items_failed',
        rows: [...manager.failures].map(([{ name, albumName }, reason]) => ({ name, detail: albumName, reason })),
      } as const,
      {
        key: 'import_albums_failed',
        rows: [...manager.albumFailures].map(([name, reason]) => ({ name, detail: undefined, reason })),
      } as const,
    ].filter(({ rows }) => rows.length > 0),
  );
</script>

{#each groups as { key, rows } (key)}
  <details class="rounded-2xl bg-danger/10 p-4 text-sm" data-testid={key} open={manager.phase === 'done'}>
    <summary class="cursor-pointer font-medium">{$t(key, { values: { count: rows.length } })}</summary>
    <ul class="mt-3 max-h-72 immich-scrollbar overflow-y-auto">
      {#each rows.slice(0, MAX_LISTED) as { name, detail, reason }, index (index)}
        <li class="flex flex-col gap-x-4 py-1 sm:flex-row sm:justify-between">
          <span class="min-w-0 truncate" title={name}>
            {name}
            {#if detail}<span class="text-muted">· {detail}</span>{/if}
          </span>
          <span class="shrink-0 text-muted sm:max-w-1/2 sm:truncate" title={reason}>{reason}</span>
        </li>
      {/each}
    </ul>
    {#if rows.length > MAX_LISTED}
      <p class="mt-2 text-muted">{$t('import_more_items', { values: { count: rows.length - MAX_LISTED } })}</p>
    {/if}
  </details>
{/each}
