<script lang="ts">
  import { localizeCountry } from '#lib/gallery/utils/country-names.ts';
  import {
    findSavedLocationsByProximity,
    type SavedLocationDto,
  } from '#lib/gallery/api/saved-locations.ts';
  import { getSavedLocationIconSvg } from '#lib/gallery/utils/saved-location-icons.ts';
  import GeolocationPointPickerModal from '#lib/modals/GeolocationPointPickerModal.svelte';
  import { updateAssetMutation } from '#lib/queries/asset.query.ts';
  import { executeMutation } from '#lib/queries/client.ts';
  import { applyContextualFilter, buildContextualMapUrl } from '#lib/utils/filter-target.ts';
  import type { AssetResponseDto } from '@immich/sdk';
  import { Icon, IconButton, modalManager } from '@immich/ui';
  import { mdiMapMarkerOutline, mdiMapOutline, mdiPencil } from '@mdi/js';
  import { locale, t } from 'svelte-i18n';
  import { page } from '$app/state';

  type Props = {
    isOwner: boolean;
    /**
    R4/E2 — false on a shared link, where there is no timeline to filter. Threaded from
    DetailPanel exactly like `isOwner`.
    */
    canFilter?: boolean;
    asset: AssetResponseDto;
  };

  let { isOwner, canFilter = false, asset = $bindable() }: Props = $props();

  let matchedLocations = $state<SavedLocationDto[]>([]);

  $effect(() => {
    const lat = asset.exifInfo?.latitude;
    const lng = asset.exifInfo?.longitude;
    if (lat && lng) {
      let cancelled = false;
      findSavedLocationsByProximity(lat, lng)
        .then((locations) => {
          if (!cancelled) {
            matchedLocations = locations;
          }
        })
        .catch(() => {
          if (!cancelled) {
            matchedLocations = [];
          }
        });
      return () => {
        cancelled = true;
      };
    }
    matchedLocations = [];
  });

  // R9/E7 — a value that trims to nothing produces a patch that trims to nothing: the click would
  // close the asset viewer and apply NO filter. Such a value is rendered as plain text.
  const city = $derived(asset.exifInfo?.city?.trim() ?? '');
  const state = $derived(asset.exifInfo?.state?.trim() ?? '');
  const country = $derived(asset.exifInfo?.country?.trim() ?? '');
  const countryLabel = $derived(localizeCountry(country, $locale));

  // E10 — the pin carries the current context (Space scope + active filters) to the full map, and
  // centers it on this asset. Null on an album, which has no map URL (see buildContextualMapUrl).
  const mapUrl = $derived(
    buildContextualMapUrl(
      new URL(page.url.href),
      asset.exifInfo?.latitude && asset.exifInfo.longitude
        ? { lat: asset.exifInfo.latitude, lng: asset.exifInfo.longitude, zoom: 12.5 }
        : undefined,
    ),
  );

  const onAction = async () => {
    const point = await modalManager.show(GeolocationPointPickerModal, { asset });
    if (!point) {
      return;
    }

    await executeMutation(
      () => updateAssetMutation({ error: { toast: 'errors.unable_to_change_location' } }),
      [{ id: asset.id, updateAssetDto: { latitude: point.lat, longitude: point.lng } }],
      { onSuccess: (response) => (asset = response) },
    );
  };
</script>

{#if asset.exifInfo?.country}
  <!--
    R3 — this row used to be ONE <button> wrapping the pin, all three value lines AND the pencil.
    The three value lines are filter affordances now, so the outer button had to go (a button inside
    a button is invalid HTML) and the pencil became a real IconButton.
  -->
  <div class="flex w-full place-items-start justify-between gap-4 py-4 text-start" data-testid="detail-panel-location">
    <div class="flex gap-4">
      <div><Icon icon={mdiMapMarkerOutline} size="24" /></div>

      <div>
        {#if asset.exifInfo?.city}
          <p>
            {#if canFilter && city}
              <button
                type="button"
                class="text-left hover:text-primary"
                aria-label="{$t('filter_by_location')}: {city}"
                onclick={() => applyContextualFilter({ city, state: undefined, country })}
              >
                {asset.exifInfo.city}
              </button>
            {:else}
              <span>{asset.exifInfo.city}</span>
            {/if}
          </p>
        {/if}
        {#if asset.exifInfo?.state}
          <div class="flex gap-2 text-sm">
            <p>
              {#if canFilter && state}
                <button
                  type="button"
                  class="text-left hover:text-primary"
                  aria-label="{$t('filter_by_location')}: {state}"
                  onclick={() => applyContextualFilter({ city: undefined, state, country })}
                >
                  {asset.exifInfo.state}
                </button>
              {:else}
                <span>{asset.exifInfo.state}</span>
              {/if}
            </p>
          </div>
        {/if}
        {#if asset.exifInfo?.country}
          <div class="flex gap-2 text-sm">
            <p>
              {#if canFilter && country}
                <button
                  type="button"
                  class="text-left hover:text-primary"
                  aria-label="{$t('filter_by_location')}: {countryLabel}"
                  onclick={() => applyContextualFilter({ city: undefined, state: undefined, country })}
                >
                  {countryLabel}
                </button>
              {:else}
                <span>{countryLabel}</span>
              {/if}
            </p>
          </div>
        {/if}
      </div>
    </div>

    <div class="flex items-center gap-1">
      {#if canFilter && mapUrl}
        <IconButton
          href={mapUrl}
          icon={mdiMapOutline}
          aria-label={$t('view_in_map')}
          size="small"
          shape="round"
          color="secondary"
          variant="ghost"
        />
      {/if}
      {#if isOwner}
        <IconButton
          icon={mdiPencil}
          aria-label={$t('edit_location')}
          size="small"
          shape="round"
          color="secondary"
          variant="ghost"
          onclick={onAction}
        />
      {/if}
    </div>
  </div>
{:else if !asset.exifInfo?.city && isOwner}
  <!--
    The ONLY entry point to the geo picker for an asset with no location at all. Untested before this
    slice; pinned by detail-panel-location.spec.ts now. Do not delete it "fixing" the branch above.
  -->
  <button
    type="button"
    class="flex w-full place-items-start justify-between gap-4 rounded-lg py-4 text-start hover:text-primary"
    onclick={onAction}
    title={$t('add_location')}
    data-testid="detail-panel-location"
  >
    <div class="flex gap-4">
      <div><Icon icon={mdiMapMarkerOutline} size="24" /></div>
      <p>{$t('add_a_location')}</p>
    </div>
    <div class="p-1 focus:outline-none">
      <Icon icon={mdiPencil} size="20" />
    </div>
  </button>
{/if}

{#if matchedLocations.length > 0}
  <div class="flex flex-col gap-1.5 py-2">
    {#each matchedLocations as loc (loc.id)}
      <div
        class="flex items-center gap-2.5 rounded-lg border border-primary/10 bg-primary/5 px-2 py-1.5 transition-colors dark:border-primary/20 dark:bg-primary/10"
        title="{loc.name} — радиус {loc.radius}м"
      >
        <div class="flex h-6 w-6 shrink-0 items-center justify-center rounded-full bg-primary/10 dark:bg-primary/20">
          <Icon icon={getSavedLocationIconSvg(loc.icon)} size="16" class="text-primary dark:text-primary" />
        </div>
        <span class="truncate text-sm font-medium text-primary dark:text-immich-dark-primary">
          {loc.label}
        </span>
        <span class="ml-auto shrink-0 text-[10px] text-gray-400 tabular-nums dark:text-zinc-500">
          {loc.radius}м
        </span>
      </div>
    {/each}
  </div>
{/if}
