<script lang="ts">
  import { recapsQuery } from '#lib/gallery/recap/recap.query.ts';
  import { recapPhotoUrl } from '#lib/gallery/recap/recap.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { Route } from '#lib/route.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { AssetMediaSize } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  // Nothing while it loads or when it fails: the memories below are what the page is for.
  const recaps = createQuery(() => recapsQuery());
  const years = $derived(recaps.data?.years ?? []);
  const covers = $derived(years.flatMap(({ asset }) => (asset ? [asset] : [])).slice(0, 4));
</script>

{#if recaps.data && years.length > 0}
  <section class="mb-6" data-testid="recap-shelf">
    <h2 class="mb-3 text-lg font-medium">{$t('recaps')}</h2>
    <ul class="flex gap-3 overflow-x-auto pb-2">
      <li class="shrink-0">
        <a class="card w-56" href={Route.viewRecap({ year: null })}>
          <span class="absolute inset-0 flex">
            {#each covers as asset (asset.id)}
              <img
                class="h-full min-w-0 flex-1 object-cover"
                src={recapPhotoUrl(asset, AssetMediaSize.Thumbnail)}
                alt=""
                draggable="false"
              />
            {/each}
          </span>
          <span class="shade"></span>
          <span class="relative text-xl font-bold">{$t('recap_all_time')}</span>
          <span class="relative text-sm">
            {$t('memory_assets_count', { values: { count: recaps.data.allTimeCount } })}
          </span>
        </a>
      </li>
      {#each years as { year, count, asset } (year)}
        <li class="shrink-0">
          <a class="card w-32" href={Route.viewRecap({ year })}>
            {#if asset}
              <img
                class="absolute inset-0 size-full object-cover"
                src={recapPhotoUrl(asset, AssetMediaSize.Thumbnail)}
                alt=""
                draggable="false"
                loading="lazy"
              />
            {/if}
            <span class="shade"></span>
            <span class="relative text-xl font-bold">{year}</span>
            <span class="relative text-sm">{count.toLocaleString($locale)}</span>
          </a>
        </li>
      {/each}
    </ul>
  </section>
{/if}

<style>
  .card {
    position: relative;
    display: flex;
    flex-direction: column;
    justify-content: flex-end;
    height: 11rem;
    padding: 0.75rem;
    overflow: hidden;
    border-radius: 0.75rem;
    color: #fff;
    background: #333;
  }
  .shade {
    position: absolute;
    inset: 0;
    background: linear-gradient(transparent 40%, rgb(0 0 0 / 0.7));
  }
</style>
