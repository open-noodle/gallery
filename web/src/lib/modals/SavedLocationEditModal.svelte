<script lang="ts">
  import type { SavedLocationDto } from '#lib/gallery/api/saved-locations.ts';
  import { SAVED_LOCATION_ICON_MAP } from '#lib/gallery/utils/saved-location-icons.ts';
  import GeolocationPointPickerModal from '#lib/modals/GeolocationPointPickerModal.svelte';
  import { reverseGeocode } from '@immich/sdk';
  import { Field, FormModal, Icon, Input, modalManager } from '@immich/ui';
  import { mdiMapMarker } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    onClose: () => void;
    onSubmit: (values: {
      name: string;
      label: string;
      description: string | null;
      latitude: number;
      longitude: number;
      radius: number;
      icon: string | null;
    }) => Promise<void>;
    initialData?: SavedLocationDto;
    latitude?: number;
    longitude?: number;
    defaultName?: string;
  };

  const { onClose, onSubmit, initialData, latitude, longitude, defaultName }: Props = $props();

  let label = $state(initialData?.label ?? '');
  let description = $state(initialData?.description ?? '');
  let name = $state(initialData?.name ?? defaultName ?? '');
  let lat = $state(initialData?.latitude ?? latitude ?? 0);
  let lng = $state(initialData?.longitude ?? longitude ?? 0);
  let icon = $state(initialData?.icon ?? 'star');
  let radius = $state(initialData?.radius ?? 50);

  let isSubmitting = $state(false);

  const getIconTitle = (key: string) => {
    switch (key) {
      case 'star':
        return $t('icon_star');
      case 'home':
        return $t('icon_home');
      case 'work':
        return $t('icon_work');
      case 'school':
        return $t('icon_school');
      case 'food':
        return $t('icon_food');
      case 'car':
        return $t('icon_car');
      case 'beach':
        return $t('icon_beach');
      case 'culture':
        return $t('icon_culture');
      case 'person':
        return $t('icon_person');
      default:
        return '';
    }
  };

  const handlePickCoordinates = async () => {
    const point = await modalManager.show(GeolocationPointPickerModal, {
      point: { lat, lng },
    });
    if (!point) {
      return;
    }
    lat = point.lat;
    lng = point.lng;

    try {
      const res = await reverseGeocode({ lat: point.lat, lon: point.lng });
      if (res && res.length > 0) {
        const parts = [res[0].city, res[0].state].filter(Boolean);
        name = parts.join(', ');
      }
    } catch {
      // ignore
    }
  };

  const handleFormSubmit = async () => {
    isSubmitting = true;
    try {
      await onSubmit({
        name,
        label,
        description: description.trim() || null,
        latitude: lat,
        longitude: lng,
        radius,
        icon,
      });
      onClose();
    } catch {
      // Errors are handled by caller / toasts
    } finally {
      isSubmitting = false;
    }
  };
</script>

<FormModal
  size="small"
  title={initialData ? $t('edit') : $t('create')}
  submitText={initialData ? $t('save') : $t('create')}
  icon={mdiMapMarker}
  {onClose}
  onSubmit={handleFormSubmit}
  disabled={isSubmitting}
>
  <Field label={$t('name')} required>
    <Input bind:value={name} placeholder={$t('name')} />
  </Field>

  <Field label={$t('saved_location_label')} required>
    <Input autofocus bind:value={label} placeholder={$t('saved_location_label_placeholder')} />
  </Field>

  <Field label={$t('saved_location_description')}>
    <Input bind:value={description} placeholder={$t('saved_location_description_placeholder')} />
  </Field>

  <Field label={$t('saved_location_icon')}>
    <div class="flex flex-wrap gap-2 pt-1 pb-2">
      {#each Object.keys(SAVED_LOCATION_ICON_MAP) as key (key)}
        <button
          type="button"
          onclick={() => (icon = key)}
          class="rounded-full border p-2 transition-all hover:scale-110 active:scale-95 {icon === key
            ? 'border-primary bg-primary/10 text-primary dark:border-primary-light dark:bg-primary-light/10 dark:text-primary-light'
            : 'border-gray-200 text-gray-500 hover:bg-gray-50 dark:border-zinc-700 dark:text-zinc-400 dark:hover:bg-zinc-800'}"
          title={getIconTitle(key)}
        >
          <Icon icon={SAVED_LOCATION_ICON_MAP[key]} size="20" />
        </button>
      {/each}
    </div>
  </Field>

  <Field label={$t('saved_location_radius')}>
    <div class="flex items-center gap-3 pt-1 pb-2">
      <input
        type="range"
        min="10"
        max="5000"
        step="10"
        bind:value={radius}
        class="h-2 flex-grow cursor-pointer rounded-full accent-primary"
      />
      <div class="flex min-w-[4.5rem] shrink-0 items-center gap-1">
        <input
          type="number"
          min="10"
          max="5000"
          bind:value={radius}
          class="w-16 rounded-lg border border-gray-200 bg-white px-2 py-1 text-center text-sm focus:ring-2 focus:ring-primary focus:outline-none dark:border-zinc-700 dark:bg-zinc-800"
        />
        <span class="text-xs text-gray-500 dark:text-zinc-400">м</span>
      </div>
    </div>
  </Field>

  <div
    role="button"
    tabindex="0"
    onclick={handlePickCoordinates}
    onkeydown={(e) => e.key === 'Enter' && handlePickCoordinates()}
    class="group grid cursor-pointer grid-cols-2 gap-4 focus:outline-none"
    title={$t('saved_location_click_to_change')}
  >
    <Field label={$t('latitude')}>
      <Input
        type="number"
        value={String(lat)}
        readonly
        class="cursor-pointer border-gray-200 bg-gray-100 text-gray-700 transition-colors group-hover:bg-gray-200/80 dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-300 dark:group-hover:bg-zinc-700/60"
      />
    </Field>
    <Field label={$t('longitude')}>
      <Input
        type="number"
        value={String(lng)}
        readonly
        class="cursor-pointer border-gray-200 bg-gray-100 text-gray-700 transition-colors group-hover:bg-gray-200/80 dark:border-zinc-700 dark:bg-zinc-800 dark:text-zinc-300 dark:group-hover:bg-zinc-700/60"
      />
    </Field>
  </div>
</FormModal>
