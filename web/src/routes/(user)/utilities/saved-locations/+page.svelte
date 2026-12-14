<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import EmptyPlaceholder from '#lib/components/shared-components/EmptyPlaceholder.svelte';
  import LoadingSpinner from '#lib/components/shared-components/LoadingSpinner.svelte';
  import {
    createSavedLocation,
    deleteSavedLocation,
    getSavedLocations,
    updateSavedLocation,
    type SavedLocationDto,
  } from '#lib/gallery/api/saved-locations.ts';
  import { getSavedLocationIconSvg } from '#lib/gallery/utils/saved-location-icons.ts';
  import GeolocationPointPickerModal from '#lib/modals/GeolocationPointPickerModal.svelte';
  import SavedLocationEditModal from '#lib/modals/SavedLocationEditModal.svelte';
  import { reverseGeocode } from '@immich/sdk';
  import { Button, Icon, Text, modalManager, toastManager } from '@immich/ui';
  import {
    mdiAccount,
    mdiDeleteOutline,
    mdiMagnify,
    mdiMapMarkerOutline,
    mdiPencilOutline,
    mdiPlus,
    mdiRefresh,
    mdiStar,
    mdiStarOutline,
  } from '@mdi/js';
  import { flip } from 'svelte/animate';

  let locations = $state<SavedLocationDto[]>([]);
  let isLoading = $state(true);
  let showOnlyFavorites = $state(false);
  let searchQuery = $state('');
  let mapFocusPoint = $state<{ lat: number; lng: number } | null>(null);

  const loadLocations = async () => {
    try {
      locations = await getSavedLocations();
    } catch {
      toastManager.error('Не удалось загрузить список сохранённых мест');
    } finally {
      isLoading = false;
    }
  };

  $effect(() => {
    loadLocations();
  });

  const handleAddLocation = async () => {
    const point = await modalManager.show(GeolocationPointPickerModal, {
      point: mapFocusPoint ? { lat: mapFocusPoint.lat, lng: mapFocusPoint.lng } : undefined,
    });
    if (!point) {
      return;
    }

    isLoading = true;
    let defaultName = '';
    try {
      const res = await reverseGeocode({ lat: point.lat, lon: point.lng });
      if (res && res.length > 0) {
        const parts = [res[0].city, res[0].state, res[0].country].filter(Boolean);
        defaultName = parts.join(', ');
      }
    } catch {
      // ignore
    } finally {
      isLoading = false;
    }

    modalManager.show(SavedLocationEditModal, {
      latitude: point.lat,
      longitude: point.lng,
      defaultName,
      onSubmit: async (values) => {
        try {
          await createSavedLocation(values);
          toastManager.success('Место успешно сохранено');
          await loadLocations();
        } catch (err) {
          toastManager.error(err instanceof Error ? err.message : 'Не удалось сохранить место');
          throw err;
        }
      },
    });
  };

  const handleEditLocation = (loc: SavedLocationDto) => {
    modalManager.show(SavedLocationEditModal, {
      initialData: loc,
      onSubmit: async (values) => {
        try {
          await updateSavedLocation(loc.id, values);
          toastManager.success('Место успешно обновлено');
          await loadLocations();
        } catch (err) {
          toastManager.error(err instanceof Error ? err.message : 'Не удалось обновить место');
          throw err;
        }
      },
    });
  };

  const toggleFavorite = async (loc: SavedLocationDto) => {
    try {
      locations = locations.map((l) => (l.id === loc.id ? { ...l, isFavorite: !l.isFavorite } : l));
      await updateSavedLocation(loc.id, { isFavorite: !loc.isFavorite });
      toastManager.success(!loc.isFavorite ? 'Добавлено в избранное' : 'Удалено из избранного');
    } catch {
      toastManager.error('Не удалось изменить статус избранного');
      locations = locations.map((l) => (l.id === loc.id ? { ...l, isFavorite: loc.isFavorite } : l));
    }
  };

  const handleDeleteLocation = async (id: string) => {
    if (!confirm('Вы уверены, что хотите удалить это сохранённое место?')) {
      return;
    }
    try {
      await deleteSavedLocation(id);
      toastManager.success('Место успешно удалено');
      await loadLocations();
    } catch {
      toastManager.error('Не удалось удалить место');
    }
  };

  let filteredLocations = $derived(
    locations
      .filter((l) => {
        if (showOnlyFavorites && !l.isFavorite) {
          return false;
        }
        if (searchQuery.trim()) {
          const q = searchQuery.toLowerCase().trim();
          return (
            l.label.toLowerCase().includes(q) ||
            l.name.toLowerCase().includes(q) ||
            (l.description && l.description.toLowerCase().includes(q))
          );
        }
        return true;
      })
      .sort((a, b) => {
        if (a.isFavorite && !b.isFavorite) {
          return -1;
        }
        if (!a.isFavorite && b.isFavorite) {
          return 1;
        }
        return a.label.localeCompare(b.label, 'ru');
      }),
  );
</script>

<UserPageLayout title="Сохранённые места">
  {#snippet rightWindowButtons()}
    <Button leadingIcon={mdiPlus} size="small" onclick={handleAddLocation}>Добавить место</Button>
  {/snippet}

  <div class="mx-auto flex max-w-4xl flex-col gap-4 p-4 dark:text-white">
    <div
      class="flex flex-col gap-3 rounded-2xl border border-gray-100 bg-gray-50 p-4 shadow-sm dark:border-none dark:bg-immich-dark-gray"
    >
      <div class="flex w-full flex-row items-center justify-between gap-3">
        <Button leadingIcon={mdiPlus} size="small" onclick={handleAddLocation} class="shrink-0">Добавить</Button>

        <div class="flex max-w-sm flex-grow items-center gap-2">
          <Icon icon={mdiMagnify} class="shrink-0 text-gray-400" size="18" />
          <input
            type="text"
            bind:value={searchQuery}
            placeholder="Фильтр..."
            class="w-full rounded-xl border border-gray-200 bg-white px-3 py-1.5 text-sm transition-all focus:ring-2 focus:ring-primary focus:outline-none dark:border-zinc-700 dark:bg-zinc-800 dark:focus:ring-primary"
          />
        </div>

        <button
          type="button"
          onclick={() => (showOnlyFavorites = !showOnlyFavorites)}
          class="flex shrink-0 items-center gap-1.5 rounded-xl px-3 py-1.5 text-sm font-medium transition-colors {showOnlyFavorites
            ? 'border border-amber-200 bg-amber-100 text-amber-600 dark:border-amber-900/50 dark:bg-amber-950/40 dark:text-amber-400'
            : 'border border-gray-200 bg-white hover:bg-gray-100 dark:border-zinc-700 dark:bg-zinc-800 dark:hover:bg-zinc-700'}"
        >
          <Icon
            icon={showOnlyFavorites ? mdiStar : mdiStarOutline}
            class={showOnlyFavorites ? 'text-amber-500' : 'text-gray-400'}
            size="16"
          />
          Избранные
        </button>
      </div>

      <div
        class="flex cursor-help items-center gap-2 border-t border-gray-200/60 pt-2 text-xs dark:border-zinc-700/50"
        title="Стартовый фокус карты при открытии"
      >
        <span class="font-medium text-gray-500 dark:text-zinc-400">Фокус:</span>
        <div class="flex items-center gap-1.5">
          <div
            class="rounded-md border border-gray-200 bg-white px-2 py-0.5 font-mono text-gray-700 dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-300"
          >
            Широта: <span class="font-bold text-primary dark:text-primary-light"
              >{mapFocusPoint ? mapFocusPoint.lat.toFixed(6) : '—'}</span
            >
          </div>
          <div
            class="rounded-md border border-gray-200 bg-white px-2 py-0.5 font-mono text-gray-700 dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-300"
          >
            Долгота: <span class="font-bold text-primary dark:text-primary-light"
              >{mapFocusPoint ? mapFocusPoint.lng.toFixed(6) : '—'}</span
            >
          </div>
          {#if mapFocusPoint}
            <button
              type="button"
              onclick={() => {
                mapFocusPoint = null;
                toastManager.success('Фокус карты сброшен к исходному');
              }}
              class="rounded-md p-0.5 text-red-500 transition-colors hover:bg-red-50 hover:text-red-600 dark:text-red-400 dark:hover:bg-red-950/20 dark:hover:text-red-300"
              title="Сбросить фокус"
            >
              <Icon icon={mdiRefresh} size="16" />
            </button>
          {/if}
        </div>
      </div>
    </div>

    {#if isLoading}
      <div class="flex items-center justify-center py-20">
        <LoadingSpinner size="giant" />
      </div>
    {:else if filteredLocations.length === 0}
      <div class="rounded-3xl border border-gray-100 bg-white p-8 text-center dark:border-zinc-800 dark:bg-zinc-900">
        <EmptyPlaceholder
          text={searchQuery || showOnlyFavorites
            ? 'Ничего не найдено по выбранным фильтрам'
            : 'Вы пока не добавили ни одного сохранённого места'}
          onClick={handleAddLocation}
          actionText={searchQuery || showOnlyFavorites ? undefined : 'Добавить первое место'}
        />
      </div>
    {:else}
      <div class="grid gap-3">
        {#each filteredLocations as loc (loc.id)}
          <div
            animate:flip={{ duration: 300 }}
            class="group relative flex items-center justify-between rounded-2xl border border-gray-100 bg-white p-4 shadow-sm transition-all duration-300 hover:bg-gray-50/50 hover:shadow dark:border-zinc-800/50 dark:bg-zinc-900 dark:hover:bg-zinc-800/40"
          >
            <div class="flex w-full items-start gap-3">
              <button
                type="button"
                onclick={() => toggleFavorite(loc)}
                class="mt-1 shrink-0 transition-transform hover:scale-110 active:scale-95"
                title={loc.isFavorite ? 'Убрать из избранного' : 'Добавить в избранное'}
              >
                <Icon
                  icon={loc.isFavorite ? mdiStar : mdiStarOutline}
                  class={loc.isFavorite
                    ? 'text-amber-500'
                    : 'text-gray-300 hover:text-amber-400 dark:text-zinc-600 dark:hover:text-amber-400'}
                  size="20"
                />
              </button>

              <div class="flex w-full flex-col gap-0.5">
                <div class="flex w-full items-center justify-between gap-2">
                  <div class="flex min-w-0 items-center gap-1.5">
                    <Icon
                      icon={getSavedLocationIconSvg(loc.icon, mdiAccount)}
                      class="shrink-0 text-gray-400"
                      size="18"
                    />
                    <Text fontWeight="bold" size="medium" class="truncate text-gray-800 dark:text-zinc-100">
                      {loc.label}
                    </Text>
                  </div>

                  <button
                    type="button"
                    onclick={() => {
                      mapFocusPoint = { lat: loc.latitude, lng: loc.longitude };
                      toastManager.success('Координаты установлены как стартовый фокус карты');
                    }}
                    class="flex shrink-0 items-center gap-1 rounded-full border border-primary/10 bg-primary/5 px-2 py-0.5 text-left font-mono text-[11px] text-primary transition-colors hover:bg-primary/10 dark:bg-primary-dark/20 dark:text-primary-light dark:hover:bg-primary-dark/30"
                    title="Использовать как фокус для следующего открытия карты"
                  >
                    <Icon icon={mdiMapMarkerOutline} size="12" />
                    <span>{loc.latitude.toFixed(6)}, {loc.longitude.toFixed(6)}</span>
                  </button>
                </div>

                <Text size="small" color="muted" class="max-w-xl truncate text-gray-500 dark:text-zinc-400">
                  {loc.name}
                </Text>

                <span
                  class="inline-flex max-w-max items-center gap-1 rounded-full bg-gray-100 px-2 py-0.5 text-[11px] text-gray-500 dark:bg-zinc-800 dark:text-zinc-400"
                >
                  📍 {loc.radius}м
                </span>

                {#if loc.description}
                  <Text
                    size="tiny"
                    class="mt-0.5 inline-block max-w-max rounded-md bg-gray-50 px-2 py-0.5 text-gray-400 italic dark:bg-zinc-800 dark:text-zinc-500"
                  >
                    {loc.description}
                  </Text>
                {/if}
              </div>
            </div>

            <div
              class="ml-3 flex shrink-0 items-center gap-1 opacity-100 transition-opacity duration-200 group-hover:opacity-100 md:opacity-0"
            >
              <button
                type="button"
                onclick={() => handleEditLocation(loc)}
                class="rounded-lg p-1.5 text-gray-500 transition-colors hover:bg-gray-100 hover:text-primary dark:hover:bg-zinc-800"
                title="Редактировать"
              >
                <Icon icon={mdiPencilOutline} size="18" />
              </button>
              <button
                type="button"
                onclick={() => handleDeleteLocation(loc.id)}
                class="rounded-lg p-1.5 text-gray-500 transition-colors hover:bg-red-50 hover:text-red-500 dark:hover:bg-red-950/20"
                title="Удалить"
              >
                <Icon icon={mdiDeleteOutline} size="18" />
              </button>
            </div>
          </div>
        {/each}
      </div>
    {/if}
  </div>
</UserPageLayout>
